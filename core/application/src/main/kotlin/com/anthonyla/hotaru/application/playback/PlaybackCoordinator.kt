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
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private val UP_NEXT_COUNTDOWN = 10.seconds
private val COUNTDOWN_STEP = 1.seconds
private const val UNATTENDED_AUTOPLAYS_BEFORE_ASKING = 3

sealed interface UpNext {
    val item: MediaItem

    data class Countdown(override val item: MediaItem, val startsIn: Duration) : UpNext
    data class StillWatching(override val item: MediaItem) : UpNext
}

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

    private val _upNext = MutableStateFlow<UpNext?>(null)
    val upNext: StateFlow<UpNext?> = _upNext.asStateFlow()
    private var upNextAnswer: CompletableDeferred<Boolean>? = null
    private var unattendedAutoplays = 0
    private var isViewerAway = false

    private val _tuning = MutableStateFlow(PlaybackTuning())
    val tuning: StateFlow<PlaybackTuning> = _tuning.asStateFlow()

    private var subtitleLift = 0f

    private var queue: List<MediaItem> = emptyList()
    private var endWatch: Job? = null
    private val advances = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))

    private var isStarting = false
    private var pendingStartPause: StartPauseCause? = null
    private var isPausedByViewerLeaving = false
    private var isFlatForced = false

    private enum class StartPauseCause { ViewerLeft, ViewerPaused }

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
        unattendedAutoplays = 0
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

    private suspend fun startPlan(
        plan: PlaybackPlan,
        active: ActiveSession,
        play: Boolean = true,
        isFlatForced: Boolean = false,
    ): Outcome<PlaySession> {
        val held = play && (isPausedByViewerLeaving || pendingStartPause == StartPauseCause.ViewerLeft)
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
            activeSession = sessions.active,
            tuning = tuning,
            settings = settings,
            userDataEvents = userDataEvents,
            scope = scope,
            logger = logger,
        )
        if (!paused) player.play()
        stage.show(plan, player)
        _current.value = session
        this.isFlatForced = isFlatForced
        isPausedByViewerLeaving = held
        endWatch = scope.launch {
            player.state.first { it is PlayerState.Ended }
            advances.launch { autoplayAfter(session) }
        }
        return session.success()
    }

    fun setViewerPresent(isPresent: Boolean) {
        isViewerAway = !isPresent
        val player = _current.value?.player
        if (!isPresent) {
            if (player != null && player.state.value.let { it is PlayerState.Playing || it is PlayerState.Buffering || it is PlayerState.Loading }) {
                player.pause()
                isPausedByViewerLeaving = true
            }
            if (isStarting && pendingStartPause == null) pendingStartPause = StartPauseCause.ViewerLeft
        } else {
            if (isPausedByViewerLeaving) player?.play()
            isPausedByViewerLeaving = false
            if (pendingStartPause == StartPauseCause.ViewerLeft) pendingStartPause = null
        }
    }

    fun pause() {
        _current.value?.player?.pause()
        isPausedByViewerLeaving = false
        if (isStarting) pendingStartPause = StartPauseCause.ViewerPaused
    }

    fun resume() {
        isViewerAway = false
        _current.value?.player?.play()
        isPausedByViewerLeaving = false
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

    suspend fun replay(): Outcome<Unit> = mutex.withLock {
        val session = _current.value ?: return@withLock Unit.success()
        restart(session, session.selection.value ?: session.plan.selection, startAt = Ticks.ZERO)
    }

    suspend fun retry(): Outcome<Unit> = mutex.withLock {
        val session = _current.value ?: return@withLock Unit.success()
        isPausedByViewerLeaving = false
        restart(session, session.selection.value ?: session.plan.selection)
    }

    private suspend fun restart(
        session: PlaySession,
        selection: TrackSelection,
        startAt: Ticks = session.player.position.value,
        isFlatForced: Boolean = this.isFlatForced,
    ): Outcome<Unit> = whileStarting {
        val plan = session.plan
        val request = PlaybackRequest(
            item = plan.item,
            startAt = startAt,
            audioStreamIndex = selection.audio,
            subtitles = selection.subtitle?.let(SubtitleChoice::Stream) ?: SubtitleChoice.Off,
            projection = Projection.Rectilinear.takeIf { isFlatForced },
        )
        prepare(session.owner, request).flatMap {
            startPlan(it, session.owner, play = session.player.state.value !is PlayerState.Paused || isPausedByViewerLeaving, isFlatForced)
        }.map { }
    }

    fun next() = advance {
        val current = _current.value ?: return@advance
        startingNext {
            val next = when (val following = itemAfter(current.owner, current.plan.item)) {
                is Outcome.Success -> following.value
                is Outcome.Failure -> { following.logFailure(logger, TAG, "next item lookup"); null }
            }
            if (next != null) start(current, next)
        }
    }

    private fun advance(block: suspend () -> Unit) {
        advances.launch { mutex.withLock { block() } }
    }

    private suspend fun autoplayAfter(ended: PlaySession) {
        val next = mutex.withLock {
            if (_current.value !== ended) return
            if (!settings.settings.value.isAutoplayEnabled) return closeUnlessImmersive()
            when (val following = startingNext { itemAfter(ended.owner, ended.plan.item) }) {
                is Outcome.Failure -> { close(); _nextFailed.tryEmit(following.error); return }
                is Outcome.Success -> following.value ?: return closeUnlessImmersive()
            }
        }
        val isWanted = upNextChosen(next)
        mutex.withLock {
            if (_current.value !== ended) return
            if (isWanted) startingNext { start(ended, next) } else closeUnlessImmersive()
        }
    }

    private suspend fun upNextChosen(next: MediaItem): Boolean {
        val answer = CompletableDeferred<Boolean>().also { upNextAnswer = it }
        try {
            if (unattendedAutoplays >= UNATTENDED_AUTOPLAYS_BEFORE_ASKING) {
                _upNext.value = UpNext.StillWatching(next)
                return answer.await()
            }
            var left = UP_NEXT_COUNTDOWN
            while (left > Duration.ZERO) {
                _upNext.value = UpNext.Countdown(next, left)
                withTimeoutOrNull(COUNTDOWN_STEP) { answer.await() }?.let { return it }
                if (!isViewerAway) left -= COUNTDOWN_STEP
            }
            unattendedAutoplays++
            return true
        } finally {
            _upNext.value = null
            upNextAnswer = null
        }
    }

    fun answerUpNext(play: Boolean) {
        viewerActed()
        upNextAnswer?.complete(play)
    }

    fun viewerActed() {
        unattendedAutoplays = 0
    }

    private suspend fun <T> startingNext(block: suspend () -> T): T {
        _isStartingNext.value = true
        return try { whileStarting(block) } finally { _isStartingNext.value = false }
    }

    private suspend fun start(current: PlaySession, next: MediaItem) {
        val played = current.selection.value?.let { PlayedTracks(current.plan.source, it) }
        stopCurrent()
        prepare(current.owner, PlaybackRequest(next, startAt = Ticks.ZERO, tracksLike = played))
            .flatMap { startPlan(it, current.owner) }
            .onFailure { close(); _nextFailed.tryEmit(it) }
    }

    private fun closeUnlessImmersive() {
        if (!stage.state.value.isImmersive) close()
    }

    private suspend fun itemAfter(owner: ActiveSession, item: MediaItem): Outcome<MediaItem?> {
        queue.itemAfter(item.id)?.let { return it.success() }
        val seriesId = (item as? Episode)?.seriesId ?: return null.success()
        return owner.connection.library.episodes(seriesId).map { it.itemAfter(item.id) }
    }

    suspend fun setImmersive(immersive: Boolean): Outcome<Unit> = mutex.withLock {
        val session = _current.value ?: return@withLock Unit.success()
        val plan = session.plan
        val selection = session.selection.value ?: plan.selection
        when {
            immersive && isFlatForced -> restart(session, selection, isFlatForced = false).onSuccess { stage.setImmersive(true) }
            immersive || !plan.needsImmersive -> stage.setImmersive(immersive).success()
            plan.canShowFlat -> restart(session, selection, isFlatForced = true).onSuccess { stage.setImmersive(false) }.onFailure { close() }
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
        isPausedByViewerLeaving = false
    }

    private fun stopCurrent() {
        upNextAnswer?.complete(false)
        endWatch?.cancel()
        stage.detachPlayer()
        _current.value?.stop()
        _current.value = null
    }

    companion object { private const val TAG = "Playback" }
}
