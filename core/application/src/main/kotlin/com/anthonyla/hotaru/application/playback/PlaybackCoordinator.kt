package com.anthonyla.hotaru.application.playback

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.failure
import com.anthonyla.hotaru.application.flatMap
import com.anthonyla.hotaru.application.logFailure
import com.anthonyla.hotaru.application.map
import com.anthonyla.hotaru.application.onFailure
import com.anthonyla.hotaru.application.onSuccess
import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.ports.Logger
import com.anthonyla.hotaru.application.ports.MediaPlayer
import com.anthonyla.hotaru.application.ports.PlayerFactory
import com.anthonyla.hotaru.application.ports.PlayerState
import com.anthonyla.hotaru.application.ports.SettingsStore
import com.anthonyla.hotaru.application.session.ActiveSession
import com.anthonyla.hotaru.application.session.SessionManager
import com.anthonyla.hotaru.application.stage.Stage
import com.anthonyla.hotaru.application.success
import com.anthonyla.hotaru.domain.Episode
import com.anthonyla.hotaru.domain.itemAfter
import com.anthonyla.hotaru.domain.MediaItem
import com.anthonyla.hotaru.domain.PlaybackPlan
import com.anthonyla.hotaru.domain.SubtitleChoice
import com.anthonyla.hotaru.domain.Ticks
import jakarta.inject.Inject
import jakarta.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration

/** What the viewer changed for one playback: it lasts through the next item and every restart, and a new playback starts without it. */
data class PlaybackTuning(
    /** 1 is normal. */
    val speed: Float = 1f,
    /** How much later than their own times subtitles show. */
    val subtitleDelay: Duration = Duration.ZERO,
    /** App-level 0..1; 0 is muted. */
    val volume: Float = 1f,
)

/** A playback's requests go through the session that owns it, never whichever is active, so an account switch can't redirect them. */
@Singleton
class PlaybackCoordinator @Inject constructor(
    private val sessions: SessionManager,
    private val prepare: PreparePlayback,
    private val players: PlayerFactory,
    private val stage: Stage,
    private val settings: SettingsStore,
    private val scope: CoroutineScope,
    private val logger: Logger,
) {
    private val mutex = Mutex()
    private val _current = MutableStateFlow<PlaySession?>(null)
    val current: StateFlow<PlaySession?> = _current.asStateFlow()

    private val _isStartingNext = MutableStateFlow(false)
    /** True while the next item is looked up and prepared; [current] is null from when the item before it stops until the next one starts. */
    val isStartingNext: StateFlow<Boolean> = _isStartingNext.asStateFlow()

    private val _nextFailed = MutableSharedFlow<AppError>(extraBufferCapacity = 1)
    /** Why the next item couldn't start; playback has closed. */
    val nextFailed: SharedFlow<AppError> = _nextFailed.asSharedFlow()

    private val _tuning = MutableStateFlow(PlaybackTuning())
    val tuning: StateFlow<PlaybackTuning> = _tuning.asStateFlow()

    // Follows the window's controls, not the playback.
    private var subtitleLift = 0f

    private var queue: List<MediaItem> = emptyList()
    private var endWatch: Job? = null
    // Every pending move to the next item, so a stop cancels them all.
    private val advances = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))

    private var isStarting = false
    // Only set while starting: the headset came off, or a pause arrived, before the item could start.
    private var startHold: StartHold? = null
    // The headset paused the current item, so putting it back on resumes it.
    private var isHeadsetHeld = false

    private enum class StartHold { Headset, Pause }

    init {
        scope.launch {
            sessions.active.collect {
                // A next item starting or queued for the old session would only fail.
                val advancing = _isStartingNext.value
                advances.coroutineContext.cancelChildren()
                mutex.withLock {
                    val current = _current.value
                    if (advancing || (current != null && current.owner !== sessions.active.value)) {
                        close()
                    }
                }
            }
        }
    }

    suspend fun play(request: PlaybackRequest, queue: List<MediaItem> = emptyList()): Outcome<PlaySession> = mutex.withLock {
        whileStarting {
            sessions.withSession { active ->
                prepare(active, request).flatMap { plan ->
                    this.queue = queue
                    // The stopped item's last report still carries its volume.
                    stopCurrent()
                    _tuning.value = PlaybackTuning()
                    startPlan(plan, active)
                }
            }
        }
    }

    private suspend fun <T> whileStarting(block: suspend () -> T): T {
        isStarting = true
        return try { block() } finally { isStarting = false; startHold = null }
    }

    /** [play] is false for a start that stays paused whatever the headset does. */
    private suspend fun startPlan(plan: PlaybackPlan, active: ActiveSession, play: Boolean = true): Outcome<PlaySession> {
        val held = play && (isHeadsetHeld || startHold == StartHold.Headset)
        val paused = !play || held || startHold == StartHold.Pause
        stopCurrent()
        // Preparing suspends, so the session may have changed since the request.
        if (sessions.active.value !== active) {
            close()
            return AppError.Unauthorized.failure()
        }
        val player = players.create(plan, active.connection.playback.mediaRequestHeaders(), settings.settings.value.subtitleSize.scale)
        player.tuneTo(_tuning.value)
        player.setSubtitleLift(subtitleLift)
        val session = PlaySession(
            plan = plan,
            player = player,
            owner = active,
            tuning = tuning,
            settings = settings,
            scope = scope,
            logger = logger,
        )
        if (!paused) player.play()
        stage.show(plan, player)
        _current.value = session
        isHeadsetHeld = held
        endWatch = scope.launch {
            player.state.first { it is PlayerState.Ended }
            // Not a child of the watch: advancing stops this session, and stopping cancels the watch.
            advance { if (_current.value === session) playNext() }
        }
        return session.success()
    }

    /** Taking the headset off pauses what plays or is starting; putting it on resumes only that. */
    fun setWorn(worn: Boolean) {
        val player = _current.value?.player
        if (!worn) {
            if (player != null && player.state.value.let { it is PlayerState.Playing || it is PlayerState.Buffering || it is PlayerState.Loading }) {
                player.pause()
                isHeadsetHeld = true
            }
            if (isStarting && startHold == null) startHold = StartHold.Headset
        } else {
            if (isHeadsetHeld) player?.play()
            isHeadsetHeld = false
            if (startHold == StartHold.Headset) startHold = null
        }
    }

    /** The viewer's or a remote client's pause; an item that is starting starts paused. */
    fun pause() {
        _current.value?.player?.pause()
        isHeadsetHeld = false
        if (isStarting) startHold = StartHold.Pause
    }

    /** The viewer's or a remote client's resume, which also ends the headset's hold. */
    fun resume() {
        _current.value?.player?.play()
        isHeadsetHeld = false
        if (isStarting) startHold = null
    }

    fun togglePlayPause() = if (_current.value?.player?.state?.value is PlayerState.Paused) resume() else pause()

    fun setSpeed(speed: Float) = tune { it.copy(speed = speed) }

    /** Later by this much, or earlier when negative. */
    fun shiftSubtitles(by: Duration) = tune { it.copy(subtitleDelay = it.subtitleDelay + by) }

    fun setVolume(volume: Float) = tune { it.copy(volume = volume) }

    /** Raises subtitles by this fraction of the picture's height. */
    fun setSubtitleLift(fraction: Float) {
        subtitleLift = fraction
        _current.value?.player?.setSubtitleLift(fraction)
    }

    /** A change while the next item loads reaches it when it starts. */
    private fun tune(change: (PlaybackTuning) -> PlaybackTuning) {
        val tuning = _tuning.updateAndGet(change)
        _current.value?.player?.tuneTo(tuning)
    }

    private fun MediaPlayer.tuneTo(tuning: PlaybackTuning) {
        setSpeed(tuning.speed)
        setSubtitleDelay(tuning.subtitleDelay)
        setVolume(tuning.volume)
    }

    suspend fun selectAudio(serverStreamIndex: Int): Outcome<Unit> =
        changeTracks { it.copy(audio = serverStreamIndex) }

    /** A null index turns subtitles off. */
    suspend fun selectSubtitle(serverStreamIndex: Int?): Outcome<Unit> =
        changeTracks { it.copy(subtitle = serverStreamIndex) }

    /** [change] reads the other selection under the lock, so a change waiting on it keeps the one before it. */
    private suspend fun changeTracks(change: (TrackSelection) -> TrackSelection): Outcome<Unit> = mutex.withLock {
        val session = _current.value ?: return@withLock Unit.success()
        val selection = session.selection.value ?: return@withLock Unit.success()
        val wanted = change(selection)
        when {
            wanted == selection || !session.canPick(wanted) -> Unit.success()
            session.plan.isServerStream -> restart(session, wanted)
            else -> { session.select(wanted); Unit.success() }
        }
    }

    /** Starts the current item over where it stopped with the same tracks, on a fresh plan: a dead transcode needs a new one. */
    suspend fun retry(): Outcome<Unit> = mutex.withLock {
        val session = _current.value ?: return@withLock Unit.success()
        // The viewer asked for it, so the headset no longer holds it.
        isHeadsetHeld = false
        restart(session, session.selection.value ?: session.plan.selection)
    }

    /** Prepares the current item again at its position with these tracks; a paused video stays paused, and a held one held. */
    private suspend fun restart(session: PlaySession, selection: TrackSelection): Outcome<Unit> = whileStarting {
        val plan = session.plan
        val request = PlaybackRequest(
            item = plan.item,
            startAt = session.player.position.value,
            audioStreamIndex = selection.audio,
            subtitles = selection.subtitle?.let(SubtitleChoice::Stream) ?: SubtitleChoice.Off,
        )
        prepare(session.owner, request).flatMap { startPlan(it, session.owner, play = session.player.state.value !is PlayerState.Paused || isHeadsetHeld) }.map { }
    }

    /** A remote client's NextTrack: what the end of playback does, whatever the autoplay setting. */
    fun next() = advance { playNext(requested = true) }

    private fun advance(block: suspend () -> Unit) {
        advances.launch { mutex.withLock { block() } }
    }

    private suspend fun playNext(requested: Boolean = false) {
        val current = _current.value ?: return
        val owner = current.owner
        if (!requested && !settings.settings.value.isAutoplayEnabled) {
            close()
            return
        }
        _isStartingNext.value = true
        try {
            whileStarting {
                val following = itemAfter(owner, current.plan.item)
                // A remote Next with nothing to follow, or that can't tell, leaves playback as it is.
                if (requested && (following !is Outcome.Success || following.value == null)) {
                    following.logFailure(logger, TAG, "next item lookup")
                    return@whileStarting
                }
                stopCurrent()
                following
                    .flatMap { next -> if (next == null) null.success() else prepare(owner, PlaybackRequest(next, startAt = Ticks.ZERO)).flatMap { startPlan(it, owner) } }
                    .onSuccess { if (it == null) close() }
                    // Not emit, which could suspend under the lock.
                    .onFailure { close(); _nextFailed.tryEmit(it) }
            }
        } finally {
            _isStartingNext.value = false
        }
    }

    /** The queue's next item, else the series' next episode; null when nothing follows. */
    private suspend fun itemAfter(owner: ActiveSession, item: MediaItem): Outcome<MediaItem?> {
        queue.itemAfter(item.id)?.let { return it.success() }
        val seriesId = (item as? Episode)?.seriesId ?: return null.success()
        return owner.connection.library.episodes(seriesId).map { it.itemAfter(item.id) }
    }

    /** Same player either way, so playback continues; content that needs immersive can't play in the window, so leaving immersive stops it. */
    suspend fun setImmersive(immersive: Boolean) = mutex.withLock {
        val plan = _current.value?.plan ?: return@withLock
        if (!immersive && plan.needsImmersive) close() else stage.setImmersive(immersive)
    }

    /** Doesn't wait for a next item that is starting. */
    suspend fun stop() {
        advances.coroutineContext.cancelChildren()
        mutex.withLock { close() }
    }

    private fun close() {
        stopCurrent()
        stage.close()
        isHeadsetHeld = false
    }

    private fun stopCurrent() {
        endWatch?.cancel()
        stage.detachPlayer()
        _current.value?.stop()
        _current.value = null
    }

    companion object { private const val TAG = "Playback" }
}
