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
import com.anthonyla.hotaru.application.userdata.UserDataEvents
import com.anthonyla.hotaru.domain.Episode
import com.anthonyla.hotaru.domain.itemAfter
import com.anthonyla.hotaru.domain.MediaItem
import com.anthonyla.hotaru.domain.PlaybackPlan
import com.anthonyla.hotaru.domain.Projection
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

data class PlaybackTuning(
    val speedMultiplier: Float = 1f,
    val subtitleDelay: Duration = Duration.ZERO,
    val volumeFraction: Float = 1f,
)

@Singleton
class PlaybackCoordinator @Inject constructor(
    private val sessions: SessionManager,
    private val prepare: PreparePlayback,
    private val players: PlayerFactory,
    private val stage: Stage,
    private val settings: SettingsStore,
    private val userDataEvents: UserDataEvents,
    private val scope: CoroutineScope,
    private val logger: Logger,
) {
    private val mutex = Mutex()
    private val _current = MutableStateFlow<PlaySession?>(null)
    val current: StateFlow<PlaySession?> = _current.asStateFlow()

    private val _isStartingNext = MutableStateFlow(false)
    val isStartingNext: StateFlow<Boolean> = _isStartingNext.asStateFlow()

    private val _nextFailed = MutableSharedFlow<AppError>(extraBufferCapacity = 1)
    val nextFailed: SharedFlow<AppError> = _nextFailed.asSharedFlow()

    private val _tuning = MutableStateFlow(PlaybackTuning())
    val tuning: StateFlow<PlaybackTuning> = _tuning.asStateFlow()

    private var subtitleLift = 0f

    private var queue: List<MediaItem> = emptyList()
    private var endWatch: Job? = null
    private val advances = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))

    private var isStarting = false
    private var pendingStartPause: StartPauseCause? = null
    private var isPausedByHeadsetRemoval = false

    private enum class StartPauseCause { HeadsetRemoved, ViewerPaused }

    init {
        scope.launch {
            sessions.active.collect {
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
                    stopCurrent()
                    _tuning.value = PlaybackTuning()
                    startPlan(plan, active)
                }
            }
        }
    }

    private suspend fun <T> whileStarting(block: suspend () -> T): T {
        isStarting = true
        return try { block() } finally { isStarting = false; pendingStartPause = null }
    }

    private suspend fun startPlan(plan: PlaybackPlan, active: ActiveSession, play: Boolean = true): Outcome<PlaySession> {
        val held = play && (isPausedByHeadsetRemoval || pendingStartPause == StartPauseCause.HeadsetRemoved)
        val paused = !play || held || pendingStartPause == StartPauseCause.ViewerPaused
        stopCurrent()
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
            userDataEvents = userDataEvents,
            scope = scope,
            logger = logger,
        )
        if (!paused) player.play()
        stage.show(plan, player)
        _current.value = session
        isPausedByHeadsetRemoval = held
        endWatch = scope.launch {
            player.state.first { it is PlayerState.Ended }
            advance { if (_current.value === session) playNext() }
        }
        return session.success()
    }

    fun setWorn(worn: Boolean) {
        val player = _current.value?.player
        if (!worn) {
            if (player != null && player.state.value.let { it is PlayerState.Playing || it is PlayerState.Buffering || it is PlayerState.Loading }) {
                player.pause()
                isPausedByHeadsetRemoval = true
            }
            if (isStarting && pendingStartPause == null) pendingStartPause = StartPauseCause.HeadsetRemoved
        } else {
            if (isPausedByHeadsetRemoval) player?.play()
            isPausedByHeadsetRemoval = false
            if (pendingStartPause == StartPauseCause.HeadsetRemoved) pendingStartPause = null
        }
    }

    fun pause() {
        _current.value?.player?.pause()
        isPausedByHeadsetRemoval = false
        if (isStarting) pendingStartPause = StartPauseCause.ViewerPaused
    }

    fun resume() {
        _current.value?.player?.play()
        isPausedByHeadsetRemoval = false
        if (isStarting) pendingStartPause = null
    }

    fun togglePlayPause() = if (_current.value?.player?.state?.value is PlayerState.Paused) resume() else pause()

    fun setSpeed(multiplier: Float) = tune { it.copy(speedMultiplier = multiplier) }

    fun shiftSubtitles(by: Duration) = tune { it.copy(subtitleDelay = it.subtitleDelay + by) }

    fun setVolume(fraction: Float) = tune { it.copy(volumeFraction = fraction) }

    fun setSubtitleLift(pictureHeightFraction: Float) {
        subtitleLift = pictureHeightFraction
        _current.value?.player?.setSubtitleLift(pictureHeightFraction)
    }

    private fun tune(change: (PlaybackTuning) -> PlaybackTuning) {
        val tuning = _tuning.updateAndGet(change)
        _current.value?.player?.tuneTo(tuning)
    }

    private fun MediaPlayer.tuneTo(tuning: PlaybackTuning) {
        setSpeed(tuning.speedMultiplier)
        setSubtitleDelay(tuning.subtitleDelay)
        setVolume(tuning.volumeFraction)
    }

    suspend fun selectAudio(serverStreamIndex: Int): Outcome<Unit> =
        changeTracks { it.copy(audio = serverStreamIndex) }

    suspend fun selectSubtitle(serverStreamIndex: Int?): Outcome<Unit> =
        changeTracks { it.copy(subtitle = serverStreamIndex) }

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

    suspend fun retry(): Outcome<Unit> = mutex.withLock {
        val session = _current.value ?: return@withLock Unit.success()
        isPausedByHeadsetRemoval = false
        restart(session, session.selection.value ?: session.plan.selection)
    }

    private suspend fun restart(session: PlaySession, selection: TrackSelection, projection: Projection = session.plan.projection): Outcome<Unit> = whileStarting {
        val plan = session.plan
        val request = PlaybackRequest(
            item = plan.item,
            startAt = session.player.position.value,
            audioStreamIndex = selection.audio,
            subtitles = selection.subtitle?.let(SubtitleChoice::Stream) ?: SubtitleChoice.Off,
            projection = projection,
        )
        prepare(session.owner, request).flatMap { startPlan(it, session.owner, play = session.player.state.value !is PlayerState.Paused || isPausedByHeadsetRemoval) }.map { }
    }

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
                if (requested && (following !is Outcome.Success || following.value == null)) {
                    following.logFailure(logger, TAG, "next item lookup")
                    return@whileStarting
                }
                val played = current.selection.value?.let { PlayedTracks(current.plan.source, it) }
                stopCurrent()
                following
                    .flatMap { next -> if (next == null) null.success() else prepare(owner, PlaybackRequest(next, startAt = Ticks.ZERO, tracksLike = played)).flatMap { startPlan(it, owner) } }
                    .onSuccess { if (it == null) close() }
                    .onFailure { close(); _nextFailed.tryEmit(it) }
            }
        } finally {
            _isStartingNext.value = false
        }
    }

    private suspend fun itemAfter(owner: ActiveSession, item: MediaItem): Outcome<MediaItem?> {
        queue.itemAfter(item.id)?.let { return it.success() }
        val seriesId = (item as? Episode)?.seriesId ?: return null.success()
        return owner.connection.library.episodes(seriesId).map { it.itemAfter(item.id) }
    }

    suspend fun setImmersive(immersive: Boolean): Outcome<Unit> = mutex.withLock {
        val session = _current.value ?: return@withLock Unit.success()
        val plan = session.plan
        when {
            immersive || !plan.needsImmersive -> stage.setImmersive(immersive).success()
            plan.canShowFlat -> restart(session, session.selection.value ?: plan.selection, Projection.Rectilinear).onSuccess { stage.setImmersive(false) }
            else -> close().success()
        }
    }

    suspend fun stop() {
        advances.coroutineContext.cancelChildren()
        mutex.withLock { close() }
    }

    private fun close() {
        stopCurrent()
        stage.close()
        isPausedByHeadsetRemoval = false
    }

    private fun stopCurrent() {
        endWatch?.cancel()
        stage.detachPlayer()
        _current.value?.stop()
        _current.value = null
    }

    companion object { private const val TAG = "Playback" }
}
