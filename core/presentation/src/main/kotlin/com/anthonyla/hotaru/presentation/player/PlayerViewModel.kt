package com.anthonyla.hotaru.presentation.player

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.onFailure
import com.anthonyla.hotaru.application.playback.PlaySession
import com.anthonyla.hotaru.application.playback.PlaybackCoordinator
import com.anthonyla.hotaru.application.playback.SessionTracks
import com.anthonyla.hotaru.application.playback.TrackSelection
import com.anthonyla.hotaru.application.playback.UpNext
import com.anthonyla.hotaru.application.playback.seekBy
import com.anthonyla.hotaru.application.ports.ItemTimeline
import com.anthonyla.hotaru.application.ports.PlaybackFailure
import com.anthonyla.hotaru.application.ports.PlayerState
import com.anthonyla.hotaru.application.ports.ScreenPlacement
import com.anthonyla.hotaru.application.ports.Settings
import com.anthonyla.hotaru.application.ports.SettingsStore
import com.anthonyla.hotaru.application.stage.Stage
import com.anthonyla.hotaru.domain.DisplayTitles
import com.anthonyla.hotaru.domain.Environment
import com.anthonyla.hotaru.domain.Episode
import com.anthonyla.hotaru.domain.MediaSegment
import com.anthonyla.hotaru.domain.MediaSegmentKind
import com.anthonyla.hotaru.domain.PlayMethod
import com.anthonyla.hotaru.domain.PlaybackPlan
import com.anthonyla.hotaru.domain.ScreenGeometry
import com.anthonyla.hotaru.domain.StageState
import com.anthonyla.hotaru.domain.Ticks
import com.anthonyla.hotaru.domain.TrackStream
import com.anthonyla.hotaru.domain.TrickplayThumbnail
import com.anthonyla.hotaru.presentation.ViewModel
import com.anthonyla.hotaru.presentation.userMessage
import jakarta.inject.Inject
import jakarta.inject.Singleton
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class PlayAction(val label: String) {
    Retry("Retry"),
    Pause("Pause"),
    Play("Play"),
}

data class TrackOption(val label: String, val isSelected: Boolean, val intent: PlayerIntent)

data class PlayerUiState(
    val plan: PlaybackPlan? = null,
    val playerState: PlayerState = PlayerState.Idle,
    val position: Ticks = Ticks.ZERO,
    val duration: Ticks? = null,
    val buffered: Ticks = Ticks.ZERO,
    val tracks: SessionTracks = SessionTracks(),
    val selectedTracks: TrackSelection? = null,
    val showControls: Boolean = true,
    val timeline: ItemTimeline = ItemTimeline(),
    val activeSegment: MediaSegment? = null,
    val stage: StageState,
    val showTrackPicker: Boolean = false,
    val showCinemaSettings: Boolean = false,
    val scrubPosition: Ticks? = null,
    val hoverPosition: Ticks? = null,
    val isControlsHovered: Boolean = false,
    val restartError: String? = null,
    val isScreenHeld: Boolean = false,
    val speed: Float = 1f,
    val subtitleDelay: Duration = Duration.ZERO,
    val upNext: UpNext? = null,
) {
    val error: String?
        get() = restartError ?: (playerState as? PlayerState.Error)?.failure?.let(::failureMessage)

    val title: String
        get() = plan?.item?.let(DisplayTitles::headline).orEmpty()

    val subtitle: String?
        get() =
            plan?.item?.let { item ->
                (item as? Episode)?.let(DisplayTitles::episodeTitle) ?: item.productionYear?.toString()
            }

    val isPlaying: Boolean
        get() = playerState is PlayerState.Playing

    val playAction: PlayAction
        get() =
            when {
                playerState is PlayerState.Error -> PlayAction.Retry
                isPlaying || isBuffering -> PlayAction.Pause
                else -> PlayAction.Play
            }

    val isBuffering: Boolean
        get() = playerState is PlayerState.Buffering || playerState is PlayerState.Loading

    private val shownPosition: Ticks
        get() = scrubPosition ?: position

    val positionText: String
        get() = DisplayTitles.clock(shownPosition)

    val remainingText: String
        get() = duration?.let { "-" + DisplayTitles.clock(it - shownPosition) } ?: ""

    val progress: Float
        get() = fraction(shownPosition)

    val bufferedFraction: Float
        get() = fraction(buffered)

    val chapterFractions: List<Float>
        get() = if (duration == null) emptyList() else timeline.chapters.map { fraction(it.start) }

    private val previewPosition: Ticks?
        get() = scrubPosition ?: hoverPosition

    val previewFraction: Float?
        get() = previewPosition?.let(::fraction)

    val previewLabel: String?
        get() = previewPosition?.let { pos ->
            listOfNotNull(timeline.chapters.lastOrNull { it.start <= pos }?.name, DisplayTitles.clock(pos))
                .joinToString(" · ")
        }

    val previewThumbnail: TrickplayThumbnail?
        get() = previewPosition?.let { timeline.trickplay?.thumbnailAt(it) }

    val skipSegmentLabel: String?
        get() = activeSegment?.let { "Skip " + segmentName(it.kind) }

    val upNextTitle: String?
        get() = upNext?.item?.let { item -> (item as? Episode)?.let(DisplayTitles::episodeTitle) ?: item.name }

    val upNextPrompt: String?
        get() =
            when (upNext) {
                is UpNext.Countdown -> "Up next in ${upNext.startsIn.inWholeSeconds} s"
                is UpNext.StillWatching -> "Are you still watching?"
                null -> null
            }

    val upNextPlayLabel: String
        get() = if (upNext is UpNext.Countdown) "Play now" else "Keep watching"

    val upNextCancelLabel: String
        get() = if (upNext is UpNext.Countdown) "Cancel" else "Stop"

    val audioOptions: List<TrackOption>
        get() {
            val selected = selectedTracks ?: return emptyList()
            return trackOptions(tracks.pickable.audio, "Audio", selected.audio, PlayerIntent::SelectAudio)
        }

    val subtitleOptions: List<TrackOption>
        get() {
            val selected = selectedTracks ?: return emptyList()
            return listOf(TrackOption("Off", selected.subtitle == null, PlayerIntent.SelectSubtitle(null))) +
                trackOptions(tracks.pickable.subtitles, "Subtitle", selected.subtitle, PlayerIntent::SelectSubtitle)
        }

    val canWatchInImmersive: Boolean
        get() = stage.isInWindow

    val canWatchInWindow: Boolean
        get() = stage.isImmersive && plan?.canPlayInWindow == true

    val canAdjustCinema: Boolean
        get() = stage.isImmersive

    val canAdjustScreen: Boolean
        get() = canAdjustCinema && plan?.isFlat == true

    val isTranscoding: Boolean
        get() = plan?.method == PlayMethod.Transcode

    val canDelaySubtitles: Boolean
        get() = tracks.subtitles.any { it.stream.index == selectedTracks?.subtitle }

    val subtitleDelayText: String
        get() = "%+.2f s".format(Locale.ROOT, subtitleDelay.toDouble(DurationUnit.SECONDS))

    val screenSizeFraction: Float
        get() = (stage.screen.widthMeters - ScreenGeometry.MIN_WIDTH_METERS) / SCREEN_WIDTH_SPAN

    val screenWidthText: String
        get() = "%.1f m".format(Locale.ROOT, stage.screen.widthMeters)

    private fun fraction(ticks: Ticks): Float = duration?.let { ticks.fractionOf(it).toFloat() } ?: 0f
}

private const val SCREEN_WIDTH_SPAN = ScreenGeometry.MAX_WIDTH_METERS - ScreenGeometry.MIN_WIDTH_METERS
private val CONTROLS_HIDE_DELAY = 5.seconds

private fun trackOptions(streams: List<TrackStream>, kind: String, selected: Int?, intent: (Int) -> PlayerIntent) =
    streams.mapIndexed { i, stream ->
        TrackOption(stream.displayTitle ?: "$kind ${i + 1}", stream.index == selected, intent(stream.index))
    }

private fun failureMessage(failure: PlaybackFailure): String =
    when (failure) {
        PlaybackFailure.Network -> "Lost the connection to the server."
        PlaybackFailure.Unplayable -> "This video can't be played."
        PlaybackFailure.Other -> "Playback stopped unexpectedly."
    }

private fun segmentName(kind: MediaSegmentKind): String =
    when (kind) {
        MediaSegmentKind.Intro -> "intro"
        MediaSegmentKind.Outro -> "outro"
        MediaSegmentKind.Recap -> "recap"
        MediaSegmentKind.Preview -> "preview"
        MediaSegmentKind.Commercial -> "ad"
        MediaSegmentKind.Unknown -> "segment"
    }

object PlayerOptions {
    val speed = listOf(0.5f to "0.5×", 0.75f to "0.75×", 1f to "1×", 1.25f to "1.25×", 1.5f to "1.5×", 2f to "2×")
    val subtitleDelayStep = 250.milliseconds
}

sealed interface PlayerIntent {
    data object Back : PlayerIntent

    data object TogglePlayPause : PlayerIntent

    data object ToggleControls : PlayerIntent

    data class SeekTo(val durationFraction: Float) : PlayerIntent

    data class Scrub(val durationFraction: Float) : PlayerIntent

    data object ScrubEnded : PlayerIntent

    data class HoverSeekBar(val durationFraction: Float?) : PlayerIntent

    data class HoverControls(val isHovered: Boolean) : PlayerIntent

    data class SeekBy(val delta: Duration) : PlayerIntent

    data object ToggleTrackPicker : PlayerIntent

    data object ToggleCinemaSettings : PlayerIntent

    data class SelectAudio(val serverStreamIndex: Int) : PlayerIntent

    data class SelectSubtitle(val serverStreamIndex: Int?) : PlayerIntent

    data class SetSpeed(val speed: Float) : PlayerIntent

    data class ShiftSubtitles(val by: Duration) : PlayerIntent

    data class LiftSubtitles(val fraction: Float) : PlayerIntent

    data object SkipSegment : PlayerIntent

    data object PlayUpNext : PlayerIntent

    data object CancelUpNext : PlayerIntent

    data class ResizeScreen(val fraction: Float) : PlayerIntent

    data class ScreenHeld(val isHeld: Boolean) : PlayerIntent

    data class ScreenResized(val widthMeters: Float) : PlayerIntent

    data class ScreenMoved(val placement: ScreenPlacement) : PlayerIntent

    data object Recentered : PlayerIntent

    data class SetEnvironment(val environment: Environment) : PlayerIntent

    data object Stop : PlayerIntent

    data object WatchInImmersive : PlayerIntent

    data object ExitImmersive : PlayerIntent
}

@Singleton
class PlayerViewModel
@Inject
constructor(
    scope: CoroutineScope,
    private val playback: PlaybackCoordinator,
    stage: Stage,
    private val settings: SettingsStore,
) : ViewModel<PlayerUiState, PlayerIntent>(PlayerUiState(stage = stage.state.value), scope) {

    private val inputs = MutableStateFlow(0)

    init {
        launch {
            stage.state.collect { s ->
                val immersive = s.isImmersive
                update {
                    it.copy(
                        stage = s,
                        showCinemaSettings = it.showCinemaSettings && immersive,
                        isScreenHeld = it.isScreenHeld && immersive,
                    )
                }
            }
        }
        launch {
            combine(playback.current, playback.starting) { session, starting ->
                    session to (session == null && starting != null)
                }
                .distinctUntilChanged()
                .collectLatest { (session, isStarting) ->
                    when {
                        session != null -> bind(session)
                        isStarting -> update { it.copy(playerState = PlayerState.Loading) }
                        else ->
                            update {
                                PlayerUiState(stage = it.stage, speed = it.speed, subtitleDelay = it.subtitleDelay)
                            }
                    }
                }
        }
        launch {
            playback.tuning.collect { t ->
                update { it.copy(speed = t.speedMultiplier, subtitleDelay = t.subtitleDelay) }
            }
        }
        launch { playback.upNext.collect { u -> update { it.copy(upNext = u) } } }
        launch {
            combine(state.map { it.autoHides }.distinctUntilChanged(), inputs) { autoHides, _ -> autoHides }
                .collectLatest { autoHides ->
                    if (autoHides) {
                        delay(CONTROLS_HIDE_DELAY)
                        update { it.copy(showControls = false) }
                    }
                }
        }
    }

    private suspend fun bind(session: PlaySession) = coroutineScope {
        update {
            it.copy(
                plan = session.plan,
                showControls = true,
                showTrackPicker = false,
                showCinemaSettings = false,
                scrubPosition = null,
                hoverPosition = null,
                restartError = null,
            )
        }
        restartHideWait()
        val p = session.player
        launch {
            state
                .map { it.showControls }
                .distinctUntilChanged()
                .collectLatest { shown ->
                    if (shown)
                        p.progress.collect { progress ->
                            update { it.copy(position = progress.position, buffered = progress.buffered) }
                        }
                }
        }
        val snapshots = combine(p.state, p.duration, session.tracks, ::Snapshot)
        combine(snapshots, session.timeline, session.activeSegment, session.selection) { snap, timeline, seg, selection
                ->
                update {
                    val isNewlyStopped =
                        (snap.state is PlayerState.Error || snap.state is PlayerState.Ended) &&
                            snap.state != it.playerState
                    it.copy(
                        playerState = snap.state,
                        duration = snap.duration,
                        tracks = snap.tracks,
                        selectedTracks = selection,
                        timeline = timeline,
                        activeSegment = seg,
                        showControls = it.showControls || isNewlyStopped,
                    )
                }
            }
            .collect()
    }

    private data class Snapshot(val state: PlayerState, val duration: Ticks?, val tracks: SessionTracks)

    override fun onIntent(intent: PlayerIntent) {
        val session = playback.current.value
        val player = session?.player
        if (intent.isFromViewer) playback.viewerActed()
        when (intent) {
            PlayerIntent.Back ->
                when {
                    current.showTrackPicker || current.showCinemaSettings ->
                        update { it.copy(showTrackPicker = false, showCinemaSettings = false) }
                    !current.showControls -> showControls()
                    else -> onIntent(PlayerIntent.Stop)
                }
            PlayerIntent.TogglePlayPause -> {
                when {
                    current.playAction == PlayAction.Retry -> launch { playback.retry().onFailure(::showRestartError) }
                    current.playerState is PlayerState.Ended ->
                        launch { playback.replay().onFailure(::showRestartError) }
                    else -> playback.togglePlayPause()
                }
                showControls()
            }
            PlayerIntent.ToggleControls -> if (current.showControls) hideControls() else showControls()
            is PlayerIntent.SeekTo -> {
                current.duration?.let { player?.seekTo(it * intent.durationFraction) }
                showControls()
            }
            is PlayerIntent.Scrub -> {
                update { st -> st.copy(scrubPosition = st.duration?.let { it * intent.durationFraction }) }
                showControls()
            }
            PlayerIntent.ScrubEnded -> update { it.copy(scrubPosition = null) }
            is PlayerIntent.HoverSeekBar ->
                update { st ->
                    st.copy(hoverPosition = intent.durationFraction?.let { f -> st.duration?.let { it * f } })
                }
            is PlayerIntent.HoverControls -> update { it.copy(isControlsHovered = intent.isHovered) }
            is PlayerIntent.SeekBy -> {
                player?.seekBy(intent.delta)
                showControls()
            }
            PlayerIntent.ToggleTrackPicker -> {
                update { it.copy(showTrackPicker = !it.showTrackPicker, showCinemaSettings = false) }
                showControls()
            }
            PlayerIntent.ToggleCinemaSettings -> {
                update { it.copy(showCinemaSettings = !it.showCinemaSettings, showTrackPicker = false) }
                showControls()
            }
            is PlayerIntent.SelectAudio ->
                launch { playback.selectAudio(intent.serverStreamIndex).onFailure(::showRestartError) }
            is PlayerIntent.SelectSubtitle ->
                launch { playback.selectSubtitle(intent.serverStreamIndex).onFailure(::showRestartError) }
            is PlayerIntent.SetSpeed -> playback.setSpeed(intent.speed)
            is PlayerIntent.ShiftSubtitles -> playback.shiftSubtitles(intent.by)
            is PlayerIntent.LiftSubtitles -> playback.setSubtitleLift(intent.fraction)
            PlayerIntent.SkipSegment -> session?.skipActiveSegment()
            PlayerIntent.PlayUpNext -> playback.answerUpNext(play = true)
            PlayerIntent.CancelUpNext -> playback.answerUpNext(play = false)
            is PlayerIntent.ResizeScreen ->
                setCinema {
                    it.copy(
                        cinemaScreenWidthMeters = ScreenGeometry.MIN_WIDTH_METERS + intent.fraction * SCREEN_WIDTH_SPAN
                    )
                }
            is PlayerIntent.ScreenHeld -> update { it.copy(isScreenHeld = intent.isHeld) }
            is PlayerIntent.ScreenResized -> setCinema { it.copy(cinemaScreenWidthMeters = intent.widthMeters) }
            is PlayerIntent.ScreenMoved -> setCinema { it.copy(cinemaScreenPlacement = intent.placement) }
            PlayerIntent.Recentered -> setCinema { it.copy(cinemaScreenPlacement = null) }
            is PlayerIntent.SetEnvironment -> setCinema { it.copy(cinemaEnvironment = intent.environment) }
            PlayerIntent.Stop -> launch { playback.stop() }
            PlayerIntent.WatchInImmersive -> launch { playback.setImmersive(true) }
            PlayerIntent.ExitImmersive -> launch { playback.setImmersive(false).onFailure(::showRestartError) }
        }
    }

    private fun showRestartError(error: AppError) = update { it.copy(restartError = error.userMessage()) }

    private fun setCinema(transform: (Settings) -> Settings) = launch { settings.update(transform) }

    private fun hideControls() = update {
        it.copy(showControls = false, showTrackPicker = false, showCinemaSettings = false)
    }

    private fun showControls() {
        update { it.copy(showControls = true) }
        restartHideWait()
    }

    private fun restartHideWait() = inputs.update { it + 1 }
}

private val PlayerIntent.isFromViewer: Boolean
    get() =
        this !is PlayerIntent.LiftSubtitles && this !is PlayerIntent.HoverControls && this !is PlayerIntent.HoverSeekBar

private val PlayerUiState.autoHides: Boolean
    get() =
        showControls &&
            isPlaying &&
            !showTrackPicker &&
            !showCinemaSettings &&
            scrubPosition == null &&
            !isScreenHeld &&
            !isControlsHovered
