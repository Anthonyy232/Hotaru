package com.anthonyla.hotaru.application.playback

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.failure
import com.anthonyla.hotaru.application.flatMap
import com.anthonyla.hotaru.application.logFailure
import com.anthonyla.hotaru.application.map
import com.anthonyla.hotaru.application.onFailure
import com.anthonyla.hotaru.application.onSuccess
import com.anthonyla.hotaru.application.ports.LibraryGateway
import com.anthonyla.hotaru.application.ports.Logger
import com.anthonyla.hotaru.application.ports.MediaPlayer
import com.anthonyla.hotaru.application.ports.PlayerFactory
import com.anthonyla.hotaru.application.ports.PlayerState
import com.anthonyla.hotaru.application.ports.SettingsStore
import com.anthonyla.hotaru.application.session.ActiveSession
import com.anthonyla.hotaru.application.session.SessionManager
import com.anthonyla.hotaru.application.stage.Stage
import com.anthonyla.hotaru.application.stage.ViewerPresence
import com.anthonyla.hotaru.application.success
import com.anthonyla.hotaru.application.userdata.UserDataEvents
import com.anthonyla.hotaru.domain.Episode
import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.MediaItem
import com.anthonyla.hotaru.domain.PlaybackPlan
import com.anthonyla.hotaru.domain.SubtitleChoice
import com.anthonyla.hotaru.domain.Ticks
import jakarta.inject.Inject
import jakarta.inject.Singleton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

private val UP_NEXT_COUNTDOWN = 10.seconds
private val COUNTDOWN_STEP = 1.seconds
private const val UNATTENDED_AUTOPLAYS_BEFORE_ASKING = 3
private const val CAST_PAGE_SIZE = 20

sealed interface UpNext {
    val item: MediaItem

    data class Countdown(override val item: MediaItem, val startsIn: Duration) : UpNext

    data class StillWatching(override val item: MediaItem) : UpNext
}

enum class StartCause {
    Viewer,
    Remote,
    Next,
}

data class Starting(val item: MediaItem, val cause: StartCause)

data class PlayFailure(val cause: StartCause, val error: AppError)

data class PlaybackTuning(
    val speedMultiplier: Float = 1f,
    val subtitleDelay: Duration = Duration.ZERO,
    val volumeFraction: Float = 1f,
)

@Singleton
class PlaybackCoordinator
@Inject
constructor(
    private val sessions: SessionManager,
    private val prepare: PreparePlayback,
    private val players: PlayerFactory,
    private val stage: Stage,
    private val presence: ViewerPresence,
    private val settings: SettingsStore,
    private val userDataEvents: UserDataEvents,
    private val scope: CoroutineScope,
    private val logger: Logger,
) {
    private val mutex = Mutex()
    private val _current = MutableStateFlow<PlaySession?>(null)
    val current: StateFlow<PlaySession?> = _current.asStateFlow()

    private val _starting = MutableStateFlow<Starting?>(null)
    val starting: StateFlow<Starting?> = _starting.asStateFlow()
    private var startJob: Job? = null

    private val _failures = MutableSharedFlow<PlayFailure>(extraBufferCapacity = 8)
    val failures: SharedFlow<PlayFailure> = _failures.asSharedFlow()

    private val _upNext = MutableStateFlow<UpNext?>(null)
    val upNext: StateFlow<UpNext?> = _upNext.asStateFlow()
    private var upNextAnswer: CompletableDeferred<Boolean>? = null
    private var unattendedAutoplays = 0

    private val _tuning = MutableStateFlow(PlaybackTuning())
    val tuning: StateFlow<PlaybackTuning> = _tuning.asStateFlow()

    private var subtitleLift = 0f

    private var queue = PlaybackQueue()
    private var endWatch: Job? = null
    private val jobs = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))

    private var isStarting = false
    private var startPause: PauseReason? = null
    private var isHeldAway = false

    private enum class PauseReason {
        Viewer,
        Away,
    }

    init {
        scope.launch { presence.isWatching.collect(::viewerWatching) }
        scope.launch {
            sessions.active.collect { active ->
                jobs.coroutineContext.cancelChildren()
                mutex.withLock {
                    val current = _current.value
                    if (current != null && current.owner !== active) close()
                }
            }
        }
    }

    fun play(request: PlaybackRequest, queue: List<MediaItem> = emptyList()) =
        launchNew(StartCause.Viewer) { active ->
            playNew(active, request, PlaybackQueue(queue, request.item.id))
        }

    fun play(itemIds: List<ItemId>, startIndex: Int, request: (MediaItem) -> PlaybackRequest) {
        if (itemIds.isEmpty()) return
        val ids = itemIds.drop(startIndex.coerceIn(0, itemIds.lastIndex))
        launchNew(StartCause.Remote) { active ->
            val candidate = PlaybackQueue(pending = ids)
            candidate.startCast(active.connection.library).flatMap { first ->
                playNew(active, request(first), candidate)
            }
        }
    }

    fun cancelStart() {
        startJob?.cancel()
    }

    private fun launchNew(cause: StartCause, start: suspend StartScope.(ActiveSession) -> Outcome<PlaySession>) =
        launchStart(cause) {
            sessions.withSession { start(it) }.onFailure { _failures.tryEmit(PlayFailure(cause, it)) }
        }

    private suspend fun StartScope.playNew(
        active: ActiveSession,
        request: PlaybackRequest,
        candidate: PlaybackQueue,
    ): Outcome<PlaySession> {
        show(request.item)
        return prepare(active, request).flatMap { plan ->
            unattendedAutoplays = 0
            queue = candidate
            stopCurrent()
            _tuning.value = PlaybackTuning()
            startPlan(plan, active)
        }
    }

    private inner class StartScope(val cause: StartCause) {
        fun show(item: MediaItem) {
            _starting.value = Starting(item, cause)
        }
    }

    private fun launchStart(cause: StartCause, block: suspend StartScope.() -> Unit) {
        jobs.launch(start = CoroutineStart.UNDISPATCHED) { runStart(cause, block) }
    }

    private suspend fun runStart(cause: StartCause, block: suspend StartScope.() -> Unit) = mutex.withLock {
        startJob = currentCoroutineContext().job
        try {
            whileStarting { StartScope(cause).block() }
        } catch (e: CancellationException) {
            if (_current.value == null) close()
            throw e
        } finally {
            startJob = null
            _starting.value = null
        }
    }

    private suspend fun <T> whileStarting(block: suspend () -> T): T {
        isStarting = true
        startPause = PauseReason.Away.takeIf { isHeldAway }
        return try {
            block()
        } finally {
            isStarting = false
            startPause = null
        }
    }

    private suspend fun startPlan(
        plan: PlaybackPlan,
        active: ActiveSession,
        play: Boolean = true,
    ): Outcome<PlaySession> {
        if (sessions.active.value !== active) {
            close()
            return AppError.Unauthorized.failure()
        }
        val player =
            players.create(
                plan,
                active.connection.playback.mediaRequestHeaders(),
                settings.settings.value.subtitleSize.scale,
            )
        player.tuneTo(_tuning.value)
        player.setSubtitleLift(subtitleLift)
        val session =
            PlaySession(
                plan = plan,
                player = player,
                owner = active,
                tuning = tuning,
                settings = settings,
                userDataEvents = userDataEvents,
                scope = scope,
                logger = logger,
            )
        if (play && startPause == null) player.play()
        stage.show(plan, player)
        _current.value = session
        isHeldAway = play && startPause == PauseReason.Away
        endWatch = scope.launch {
            while (true) {
                player.state.first { it is PlayerState.Ended }
                val autoplay = jobs.launch { autoplayAfter(session) }
                player.state.first { it !is PlayerState.Ended }
                autoplay.cancelAndJoin()
            }
        }
        return session.success()
    }

    private fun viewerWatching(isWatching: Boolean) {
        val player = _current.value?.player
        if (!isWatching) {
            if (player?.shouldPauseWhenAway == true) {
                player.pause()
                isHeldAway = true
            }
            if (isStarting && startPause == null) startPause = PauseReason.Away
        } else {
            if (isHeldAway) player?.play()
            isHeldAway = false
            if (startPause == PauseReason.Away) startPause = null
        }
    }

    private val MediaPlayer.shouldPauseWhenAway
        get() =
            state.value.let { it is PlayerState.Playing || it is PlayerState.Buffering || it is PlayerState.Loading }

    fun pause() {
        _current.value?.player?.pause()
        isHeldAway = false
        if (isStarting) startPause = PauseReason.Viewer
    }

    fun resume() {
        _current.value?.player?.play()
        isHeldAway = false
        if (isStarting) startPause = null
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

    suspend fun selectAudio(serverStreamIndex: Int): Outcome<Unit> = changeTracks { it.copy(audio = serverStreamIndex) }

    suspend fun selectSubtitle(serverStreamIndex: Int?): Outcome<Unit> = changeTracks {
        it.copy(subtitle = serverStreamIndex)
    }

    private suspend fun changeTracks(change: (TrackSelection) -> TrackSelection): Outcome<Unit> = mutex.withLock {
        val session = _current.value ?: return@withLock Unit.success()
        val selection = session.selection.value ?: return@withLock Unit.success()
        val wanted = change(selection)
        if (wanted == selection) return@withLock Unit.success()
        session.select(wanted) { restart(session, wanted) }
    }

    suspend fun replay(): Outcome<Unit> = mutex.withLock {
        val session = _current.value ?: return@withLock Unit.success()
        restart(session, startAt = Ticks.ZERO)
    }

    suspend fun retry(): Outcome<Unit> = mutex.withLock {
        val session = _current.value ?: return@withLock Unit.success()
        isHeldAway = false
        restart(session)
    }

    private suspend fun restart(
        session: PlaySession,
        selection: TrackSelection = session.selection.value ?: session.plan.selection,
        startAt: Ticks? = null,
        isFlat: Boolean = session.plan.isFlat,
    ): Outcome<Unit> = whileStarting {
        val plan = session.plan
        val request =
            PlaybackRequest(
                item = plan.item,
                startAt = startAt ?: session.player.currentPosition,
                audioStreamIndex = selection.audio,
                subtitles = selection.subtitle?.let(SubtitleChoice::Stream) ?: SubtitleChoice.Off,
                choice = ViewingChoice(isFlat = isFlat),
            )
        prepare(session.owner, request)
            .flatMap { prepared ->
                val position = startAt ?: session.player.currentPosition
                val play = session.player.state.value !is PlayerState.Paused || isHeldAway
                stopCurrent()
                startPlan(prepared.copy(startAt = position), session.owner, play)
            }
            .map {}
    }

    fun next() =
        launchStart(StartCause.Next) {
            val current = _current.value ?: return@launchStart
            val next =
                when (val following = queue.peek(current)) {
                    is Outcome.Success -> following.value
                    is Outcome.Failure -> {
                        following.logFailure(logger, TAG, "next item lookup")
                        null
                    }
                }
            if (next != null) playNext(current, next)
        }

    private suspend fun autoplayAfter(ended: PlaySession) {
        fun stillEnded() = _current.value === ended && ended.player.state.value is PlayerState.Ended

        val next = mutex.withLock {
            if (!stillEnded()) return
            if (!settings.settings.value.isAutoplayEnabled) return closeUnlessImmersive()
            val following = whileStarting { queue.peek(ended) }
            if (!stillEnded()) return
            when (following) {
                is Outcome.Failure -> {
                    close()
                    _failures.tryEmit(PlayFailure(StartCause.Next, following.error))
                    return
                }
                is Outcome.Success -> following.value ?: return closeUnlessImmersive()
            }
        }
        val isWanted = upNextChosen(next)
        if (!isWanted) return mutex.withLock { if (stillEnded()) closeUnlessImmersive() }
        runStart(StartCause.Next) { if (stillEnded()) playNext(ended, next) }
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
                withTimeoutOrNull(COUNTDOWN_STEP) { answer.await() }
                    ?.let {
                        return it
                    }
                if (presence.isWatching.value) left -= COUNTDOWN_STEP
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

    private suspend fun StartScope.playNext(current: PlaySession, next: MediaItem) {
        show(next)
        val choice =
            ViewingChoice(
                current.selection.value?.let { PlayedTracks(current.plan.source, it) },
                isFlat = stage.state.value.isInWindow,
            )
        val ended = current.player.state.value is PlayerState.Ended
        if (ended) stopCurrent()
        prepare(current.owner, PlaybackRequest(next, startAt = Ticks.ZERO, choice = choice))
            .flatMap { plan ->
                if (!ended) stopCurrent()
                queue.advance()
                startPlan(plan, current.owner)
            }
            .onFailure {
                if (ended) close()
                _failures.tryEmit(PlayFailure(cause, it))
            }
    }

    private fun closeUnlessImmersive() {
        if (!stage.state.value.isImmersive) close()
    }

    suspend fun setImmersive(immersive: Boolean): Outcome<Unit> = mutex.withLock {
        val session = _current.value ?: return@withLock Unit.success()
        val plan = session.plan
        when {
            immersive && plan.isFlatForced -> restart(session, isFlat = false).onSuccess { stage.setImmersive(true) }
            immersive || !plan.needsImmersive -> stage.setImmersive(immersive).success()
            plan.canPlayInWindow ->
                restart(session, isFlat = true).onSuccess { stage.setImmersive(false) }.onFailure { close() }
            else -> close().success()
        }
    }

    suspend fun stop() {
        jobs.coroutineContext.cancelChildren()
        mutex.withLock { close() }
    }

    private fun close() {
        stopCurrent()
        queue = PlaybackQueue()
        stage.close()
        isHeldAway = false
    }

    private fun stopCurrent() {
        upNextAnswer?.complete(false)
        endWatch?.cancel()
        stage.detachPlayer()
        _current.value?.stop()
        _current.value = null
    }

    companion object {
        private const val TAG = "Playback"
    }
}

private class PlaybackQueue(private var pending: List<ItemId> = emptyList()) {
    private val remaining = ArrayDeque<MediaItem>()

    constructor(items: List<MediaItem>, current: ItemId) : this() {
        remaining.addAll(items.asSequence().dropWhile { it.id != current }.drop(1))
    }

    suspend fun startCast(library: LibraryGateway): Outcome<MediaItem> {
        val requested = pending.first()
        return loadPage(library).flatMap {
            remaining.removeFirstOrNull()?.takeIf { it.id == requested }?.success() ?: AppError.NotFound.failure()
        }
    }

    suspend fun peek(session: PlaySession): Outcome<MediaItem?> {
        val library = session.owner.connection.library
        while (remaining.isEmpty() && pending.isNotEmpty()) {
            val page = loadPage(library)
            if (page is Outcome.Failure) return page
        }
        remaining.firstOrNull()?.let {
            return it.success()
        }
        val item = session.plan.item
        val seriesId = (item as? Episode)?.seriesId ?: return null.success()
        return library.nextEpisode(seriesId, item.id)
    }

    fun advance() {
        remaining.removeFirstOrNull()
    }

    private suspend fun loadPage(library: LibraryGateway): Outcome<Unit> {
        val page = pending.take(CAST_PAGE_SIZE)
        return library.itemsInOrder(page).map {
            remaining.addAll(it)
            pending = if (page.size == pending.size) emptyList() else pending.subList(page.size, pending.size)
        }
    }
}
