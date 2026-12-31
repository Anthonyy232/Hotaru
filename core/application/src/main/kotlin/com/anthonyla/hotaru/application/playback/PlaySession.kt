package com.anthonyla.hotaru.application.playback

import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.logFailure
import com.anthonyla.hotaru.application.onSuccess
import com.anthonyla.hotaru.application.ports.ItemTimeline
import com.anthonyla.hotaru.application.ports.Logger
import com.anthonyla.hotaru.application.ports.MediaPlayer
import com.anthonyla.hotaru.application.ports.PlaybackReport
import com.anthonyla.hotaru.application.ports.PlayerState
import com.anthonyla.hotaru.application.ports.PlayerTrack
import com.anthonyla.hotaru.application.ports.PlayerTracks
import com.anthonyla.hotaru.application.ports.SegmentAction
import com.anthonyla.hotaru.application.ports.SettingsStore
import com.anthonyla.hotaru.application.session.ActiveSession
import com.anthonyla.hotaru.application.success
import com.anthonyla.hotaru.application.userdata.UserDataEvents
import com.anthonyla.hotaru.domain.AudioStream
import com.anthonyla.hotaru.domain.MediaSegment
import com.anthonyla.hotaru.domain.MediaSegmentKind
import com.anthonyla.hotaru.domain.MediaStream
import com.anthonyla.hotaru.domain.PlaybackPlan
import com.anthonyla.hotaru.domain.SubtitleStream
import com.anthonyla.hotaru.domain.Ticks
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private val PLAYING_INTERVAL = 3.seconds
private val PAUSED_INTERVAL = 15.seconds

data class TrackSelection(val audio: Int?, val subtitle: Int?)

internal val PlaybackPlan.selection
    get() = TrackSelection(audioStreamIndex, subtitleStreamIndex)

data class PlayableTrack<S : MediaStream>(val id: String, val stream: S)

data class SessionTracks(
    val audio: List<PlayableTrack<AudioStream>> = emptyList(),
    val subtitles: List<PlayableTrack<SubtitleStream>> = emptyList(),
    val pickable: PickableStreams = PickableStreams(audio.map { it.stream }, subtitles.map { it.stream }),
)

data class PickableStreams(
    val audio: List<AudioStream> = emptyList(),
    val subtitles: List<SubtitleStream> = emptyList(),
)

private fun PlaybackPlan.pair(tracks: PlayerTracks): SessionTracks {
    val audio = pair(tracks.audio, deliveredAudio)
    val subtitles = pair(tracks.subtitles, playerSubtitles)
    return if (isServerStream)
        SessionTracks(audio, subtitles, PickableStreams(source.audioStreams, source.subtitleStreams))
    else SessionTracks(audio, subtitles)
}

private fun <S : MediaStream> pair(tracks: List<PlayerTrack>, streams: List<S>) =
    tracks.mapIndexedNotNull { index, track ->
        if (track.isSupported) streams.getOrNull(index)?.let { PlayableTrack(track.id, it) } else null
    }

class PlaySession(
    val plan: PlaybackPlan,
    val player: MediaPlayer,
    internal val owner: ActiveSession,
    private val tuning: StateFlow<PlaybackTuning>,
    private val settings: SettingsStore,
    private val userDataEvents: UserDataEvents,
    private val scope: CoroutineScope,
    private val logger: Logger,
) {
    private val gateway = owner.connection.playback

    private val _timeline = MutableStateFlow(ItemTimeline())
    val timeline: StateFlow<ItemTimeline> = _timeline.asStateFlow()

    private val _activeSegment = MutableStateFlow<MediaSegment?>(null)
    val activeSegment: StateFlow<MediaSegment?> = _activeSegment.asStateFlow()

    private val _selection = MutableStateFlow(plan.selection.takeIf { plan.isServerStream })
    val selection: StateFlow<TrackSelection?> = _selection.asStateFlow()

    val tracks: Flow<SessionTracks> = player.tracks.map(plan::pair)

    private val skippedSegments = mutableSetOf<MediaSegment>()
    private var hasStarted = false
    private val job = scope.launch {
        launch { reportingLoop() }
        launch { gateway.timeline(plan.item.id, plan.source.id).onSuccess { _timeline.value = it } }
        launch { selectPlanTracks() }
        if (plan.source.hasSegments) segmentLoop()
    }

    private suspend fun selectPlanTracks() {
        val listed = tracks.first { it.audio.isNotEmpty() || it.subtitles.isNotEmpty() }
        val audio = listed.audio.firstOrNull { it.stream.index == plan.audioStreamIndex } ?: listed.audio.firstOrNull()
        val subtitle = listed.subtitles.firstOrNull { it.stream.index == plan.subtitleStreamIndex }
        show(audio, subtitle)
        if (!plan.isServerStream) _selection.value = TrackSelection(audio?.stream?.index, subtitle?.stream?.index)
    }

    internal suspend fun select(selection: TrackSelection, restart: suspend () -> Outcome<Unit>): Outcome<Unit> {
        val tracks = plan.pair(player.tracks.value)
        val options = tracks.pickable
        if (selection.audio != null && options.audio.none { it.index == selection.audio }) return Unit.success()
        if (selection.subtitle != null && options.subtitles.none { it.index == selection.subtitle })
            return Unit.success()
        if (plan.isServerStream) return restart()
        show(
            selection.audio?.let { a -> tracks.audio.first { it.stream.index == a } },
            selection.subtitle?.let { s -> tracks.subtitles.first { it.stream.index == s } },
        )
        _selection.value = selection
        return Unit.success()
    }

    private fun show(audio: PlayableTrack<*>?, subtitle: PlayableTrack<*>?) {
        audio?.let { player.selectAudio(it.id) }
        player.selectSubtitle(subtitle?.id)
    }

    fun skipActiveSegment() {
        skip(_activeSegment.value ?: return)
    }

    private fun skip(segment: MediaSegment) {
        skippedSegments += segment
        _activeSegment.value = null
        player.seekTo(segment.end)
    }

    fun stop() {
        job.cancel()
        val last = report(player.currentPosition, paused = true)
        player.release()
        if (hasStarted)
            scope.launch {
                gateway.reportStopped(last).logFailure(logger, TAG, "report stopped")
                owner.connection.userData
                    .get(plan.item.id)
                    .onSuccess { userDataEvents.publish(owner, mapOf(plan.item.id to it)) }
                    .logFailure(logger, TAG, "user data after stop")
            }
    }

    private suspend fun reportingLoop() {
        val ready = player.state.first { it is PlayerState.Playing || it is PlayerState.Paused }
        hasStarted = true
        gateway
            .reportStart(report(player.currentPosition, paused = ready is PlayerState.Paused))
            .logFailure(logger, TAG, "report start")
        while (true) {
            val running = player.state.value.isPlayingForReports
            withTimeoutOrNull(if (running) PLAYING_INTERVAL else PAUSED_INTERVAL) {
                player.state.first { it.isPlayingForReports != running }
            }
            val state = player.state.first { it !is PlayerState.Ended }
            val pausedNow = !state.isPlayingForReports
            gateway
                .reportProgress(report(player.currentPosition, paused = pausedNow))
                .logFailure(logger, TAG, "report progress")
            if (pausedNow && plan.isHls) {
                gateway.ping(plan.playSessionId).logFailure(logger, TAG, "ping")
            }
        }
    }

    private val PlayerState.isPlayingForReports
        get() = this is PlayerState.Playing || this is PlayerState.Buffering

    private suspend fun segmentLoop() {
        val segments =
            gateway
                .segments(plan.item.id)
                .getOrNull()
                .orEmpty()
                .filter { it.kind != MediaSegmentKind.Unknown && it.start < it.end }
                .distinct()
        if (segments.isEmpty()) return
        val boundaries = buildSet {
            for (segment in segments) {
                add(segment.start)
                add(segment.end)
            }
        }
        player
            .positionsAt(boundaries)
            .takeWhile { skippedSegments.size < segments.size }
            .collect { position ->
                for (segment in segments) {
                    if (position !in segment || segment in skippedSegments) continue
                    when (actionFor(segment.kind)) {
                        SegmentAction.Ignore -> continue
                        SegmentAction.Skip -> skip(segment)
                        SegmentAction.Prompt -> _activeSegment.value = segment
                    }
                    return@collect
                }
                _activeSegment.value = null
            }
    }

    private fun actionFor(kind: MediaSegmentKind): SegmentAction {
        val s = settings.settings.value
        return when (kind) {
            MediaSegmentKind.Intro -> s.introAction
            MediaSegmentKind.Outro -> s.outroAction
            MediaSegmentKind.Recap,
            MediaSegmentKind.Preview -> s.recapAction
            MediaSegmentKind.Commercial -> SegmentAction.Skip
            MediaSegmentKind.Unknown -> SegmentAction.Ignore
        }
    }

    private fun report(position: Ticks, paused: Boolean) =
        PlaybackReport(
            itemId = plan.item.id,
            mediaSourceId = plan.source.id,
            playSessionId = plan.playSessionId,
            position = position,
            isPaused = paused,
            isMuted = tuning.value.volumeFraction <= 0f,
            volume = (tuning.value.volumeFraction * 100).toInt(),
            audioStreamIndex = _selection.value?.audio,
            subtitleStreamIndex = _selection.value?.subtitle,
            method = plan.method,
        )

    companion object {
        private const val TAG = "PlaySession"
    }
}

fun MediaPlayer.seekBy(delta: Duration) = seekTo((currentPosition + delta).coerceAtLeast(Ticks.ZERO))
