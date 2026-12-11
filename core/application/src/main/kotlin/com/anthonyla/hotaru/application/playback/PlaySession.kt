package com.anthonyla.hotaru.application.playback

import com.anthonyla.hotaru.application.logFailure
import com.anthonyla.hotaru.application.ports.Logger
import com.anthonyla.hotaru.application.ports.MediaPlayer
import com.anthonyla.hotaru.application.ports.PlaybackReport
import com.anthonyla.hotaru.application.ports.PlayerState
import com.anthonyla.hotaru.application.ports.PlayerTrack
import com.anthonyla.hotaru.application.ports.PlayerTracks
import com.anthonyla.hotaru.application.ports.SegmentAction
import com.anthonyla.hotaru.application.ports.SettingsStore
import com.anthonyla.hotaru.application.session.ActiveSession
import com.anthonyla.hotaru.application.userdata.UserDataEvents
import com.anthonyla.hotaru.domain.AudioStream
import com.anthonyla.hotaru.domain.Chapter
import com.anthonyla.hotaru.domain.MediaStream
import com.anthonyla.hotaru.domain.MediaSegment
import com.anthonyla.hotaru.domain.MediaSegmentKind
import com.anthonyla.hotaru.domain.PlaybackPlan
import com.anthonyla.hotaru.domain.SubtitleStream
import com.anthonyla.hotaru.domain.Ticks
import com.anthonyla.hotaru.domain.Trickplay
import com.anthonyla.hotaru.domain.UserData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private val PLAYING_INTERVAL = 3.seconds
private val PAUSED_INTERVAL = 15.seconds

data class TrackSelection(val audio: Int?, val subtitle: Int?)

internal val PlaybackPlan.selection get() = TrackSelection(audioStreamIndex, subtitleStreamIndex)

data class PlayableTrack<S : MediaStream>(val id: String, val stream: S)

data class PlayableTracks(
    val audio: List<PlayableTrack<AudioStream>> = emptyList(),
    val subtitles: List<PlayableTrack<SubtitleStream>> = emptyList(),
)

data class PickableStreams(
    val audio: List<AudioStream> = emptyList(),
    val subtitles: List<SubtitleStream> = emptyList(),
)

internal fun PlaybackPlan.pair(tracks: PlayerTracks) = PlayableTracks(pair(tracks.audio, deliveredAudio), pair(tracks.subtitles, playerSubtitles))

private fun <S : MediaStream> pair(tracks: List<PlayerTrack>, streams: List<S>) =
    tracks.zip(streams).filter { (track, _) -> track.isSupported }.map { (track, stream) -> PlayableTrack(track.id, stream) }

data class PlaybackExtras(
    val chapters: List<Chapter> = emptyList(),
    val trickplay: Trickplay? = null,
    val segments: List<MediaSegment> = emptyList(),
)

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

    private val _extras = MutableStateFlow(PlaybackExtras())
    val extras: StateFlow<PlaybackExtras> = _extras.asStateFlow()

    private val _activeSegment = MutableStateFlow<MediaSegment?>(null)
    val activeSegment: StateFlow<MediaSegment?> = _activeSegment.asStateFlow()

    private val _selection = MutableStateFlow(plan.selection.takeIf { plan.isServerStream })
    val selection: StateFlow<TrackSelection?> = _selection.asStateFlow()

    val tracks: Flow<PlayableTracks> = player.tracks.map(plan::pair)

    val pickable: Flow<PickableStreams> = player.tracks.map(::pickable)

    private fun pickable(tracks: PlayerTracks) =
        if (plan.isServerStream) PickableStreams(plan.source.audioStreams, plan.source.subtitleStreams)
        else plan.pair(tracks).let { paired -> PickableStreams(paired.audio.map { it.stream }, paired.subtitles.map { it.stream }) }

    internal fun canPick(selection: TrackSelection) = pickable(player.tracks.value).let { p ->
        (selection.audio == null || p.audio.any { it.index == selection.audio }) &&
            (selection.subtitle == null || p.subtitles.any { it.index == selection.subtitle })
    }

    private val skippedSegments = mutableSetOf<MediaSegment>()
    private var hasStarted = false
    private val job = scope.launch {
        launch { reportingLoop() }
        launch { loadExtras() }
        launch { selectPlanTracks() }
        segmentLoop()
    }

    private suspend fun selectPlanTracks() {
        val listed = tracks.first { it.audio.isNotEmpty() || it.subtitles.isNotEmpty() }
        val audio = listed.audio.firstOrNull { it.stream.index == plan.audioStreamIndex } ?: listed.audio.firstOrNull()
        val subtitle = listed.subtitles.firstOrNull { it.stream.index == plan.subtitleStreamIndex }
        show(audio, subtitle)
        if (!plan.isServerStream) _selection.value = TrackSelection(audio?.stream?.index, subtitle?.stream?.index)
    }

    internal fun select(selection: TrackSelection) {
        val tracks = plan.pair(player.tracks.value)
        show(selection.audio?.let { a -> tracks.audio.first { it.stream.index == a } }, selection.subtitle?.let { s -> tracks.subtitles.first { it.stream.index == s } })
        _selection.value = selection
    }

    private fun show(audio: PlayableTrack<*>?, subtitle: PlayableTrack<*>?) {
        audio?.let { player.selectAudio(it.id) }
        player.selectSubtitle(subtitle?.id)
    }

    fun skipActiveSegment() {
        skip(_activeSegment.value ?: return)
        _activeSegment.value = null
    }

    private fun skip(segment: MediaSegment) {
        skippedSegments += segment
        player.seekTo(segment.end)
    }

    /** Screens learn the new position here too: the server's own change event needs a live socket. */
    fun stop() {
        job.cancel()
        val last = report(player.position.value, paused = true)
        val stopped = stoppedUserData(isEnded = player.state.value is PlayerState.Ended, last.position)
        player.release()
        if (hasStarted) scope.launch {
            gateway.reportStopped(last).logFailure(logger, TAG, "report stopped")
            userDataEvents.publish(owner.server.id, mapOf(plan.item.id to stopped))
        }
    }

    private fun stoppedUserData(isEnded: Boolean, position: Ticks): UserData {
        val data = plan.item.userData ?: UserData()
        return if (isEnded) data.copy(isPlayed = true, resumePosition = null) else data.copy(resumePosition = position)
    }

    private suspend fun reportingLoop() {
        val ready = player.state.first { it is PlayerState.Playing || it is PlayerState.Paused }
        hasStarted = true
        gateway.reportStart(report(player.position.value, paused = ready is PlayerState.Paused)).logFailure(logger, TAG, "report start")
        while (true) {
            val running = player.state.value.isRunning
            withTimeoutOrNull(if (running) PLAYING_INTERVAL else PAUSED_INTERVAL) { player.state.first { it.isRunning != running } }
            val state = player.state.value
            if (state is PlayerState.Ended) break
            val pausedNow = !state.isRunning
            gateway.reportProgress(report(player.position.value, paused = pausedNow)).logFailure(logger, TAG, "report progress")
            if (pausedNow && plan.isHls) {
                gateway.ping(plan.playSessionId).logFailure(logger, TAG, "ping")
            }
        }
    }

    private val PlayerState.isRunning get() = this is PlayerState.Playing || this is PlayerState.Buffering

    private suspend fun segmentLoop() {
        combine(player.position, _extras.map { it.segments }.distinctUntilChanged()) { pos, segs ->
            segs.firstOrNull { pos in it && it !in skippedSegments }
        }.collect { hit ->
            when {
                hit == null -> _activeSegment.value = null
                hit != _activeSegment.value -> when (actionFor(hit.kind)) {
                    SegmentAction.Ignore -> _activeSegment.value = null
                    SegmentAction.Skip -> skip(hit)
                    SegmentAction.Prompt -> _activeSegment.value = hit
                }
            }
        }
    }

    private fun actionFor(kind: MediaSegmentKind): SegmentAction {
        val s = settings.settings.value
        return when (kind) {
            MediaSegmentKind.Intro -> s.introAction
            MediaSegmentKind.Outro -> s.outroAction
            MediaSegmentKind.Recap, MediaSegmentKind.Preview -> s.recapAction
            MediaSegmentKind.Commercial -> SegmentAction.Skip
            MediaSegmentKind.Unknown -> SegmentAction.Ignore
        }
    }

    private suspend fun loadExtras() = coroutineScope {
        val tl = async { gateway.timeline(plan.item.id, plan.source.id).getOrNull() }
        val sg = async { if (plan.source.hasSegments) gateway.segments(plan.item.id).getOrNull().orEmpty() else emptyList() }
        val timeline = tl.await()
        _extras.value = PlaybackExtras(chapters = timeline?.chapters.orEmpty(), trickplay = timeline?.trickplay, segments = sg.await())
    }

    private fun report(position: Ticks, paused: Boolean) = PlaybackReport(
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

    companion object { private const val TAG = "PlaySession" }
}

fun MediaPlayer.seekBy(delta: Duration) = seekTo((position.value + delta).coerceAtLeast(Ticks.ZERO))
