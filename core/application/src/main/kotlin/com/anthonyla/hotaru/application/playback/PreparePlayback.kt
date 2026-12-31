package com.anthonyla.hotaru.application.playback

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.failure
import com.anthonyla.hotaru.application.flatMap
import com.anthonyla.hotaru.application.ports.AudioMode
import com.anthonyla.hotaru.application.ports.DeviceCapabilitiesProvider
import com.anthonyla.hotaru.application.ports.PlaybackInfoRequest
import com.anthonyla.hotaru.application.ports.PlaybackInfoResult
import com.anthonyla.hotaru.application.ports.SettingsStore
import com.anthonyla.hotaru.application.session.ActiveSession
import com.anthonyla.hotaru.application.success
import com.anthonyla.hotaru.domain.ExternalSubtitle
import com.anthonyla.hotaru.domain.MediaItem
import com.anthonyla.hotaru.domain.MediaSource
import com.anthonyla.hotaru.domain.PlayMethod
import com.anthonyla.hotaru.domain.PlaybackPlan
import com.anthonyla.hotaru.domain.ResumePolicy
import com.anthonyla.hotaru.domain.StereoRules
import com.anthonyla.hotaru.domain.SubtitleChoice
import com.anthonyla.hotaru.domain.SubtitleDelivery
import com.anthonyla.hotaru.domain.Ticks
import com.anthonyla.hotaru.domain.TrackRules
import jakarta.inject.Inject

data class PlaybackRequest(
    val item: MediaItem,
    val startAt: Ticks? = null,
    val audioStreamIndex: Int? = null,
    val subtitles: SubtitleChoice = SubtitleChoice.Default,
    val choice: ViewingChoice = ViewingChoice(),
)

data class PlayedTracks(val source: MediaSource, val selection: TrackSelection)

data class ViewingChoice(val tracks: PlayedTracks? = null, val isFlat: Boolean = false)

class PreparePlayback
@Inject
constructor(
    private val capabilitiesProvider: DeviceCapabilitiesProvider,
    private val settings: SettingsStore,
) {
    suspend operator fun invoke(session: ActiveSession, request: PlaybackRequest): Outcome<PlaybackPlan> {
        val played = request.choice.tracks
        val asked =
            if (played != null && played.selection.subtitle == null) request.copy(subtitles = SubtitleChoice.Off)
            else request
        return prepare(session, asked).flatMap { plan ->
            val wanted = played?.let { plan.selectionLike(it) } ?: plan.selection
            when {
                wanted == plan.selection -> plan.success()
                !plan.isServerStream &&
                    wanted.audio == plan.audioStreamIndex &&
                    plan.externalSubtitles.any { it.stream.index == wanted.subtitle } ->
                    plan.copy(subtitleStreamIndex = wanted.subtitle).success()
                else ->
                    prepare(
                        session,
                        request.copy(
                            audioStreamIndex = wanted.audio,
                            subtitles = wanted.subtitle?.let(SubtitleChoice::Stream) ?: SubtitleChoice.Off,
                        ),
                    )
            }
        }
    }

    private fun PlaybackPlan.selectionLike(played: PlayedTracks): TrackSelection {
        val was = played.source
        val audio =
            played.selection.audio?.let { TrackRules.follow(it, was.audioStreams, source.audioStreams) }
                ?: audioStreamIndex
        val subtitle =
            played.selection.subtitle?.let {
                TrackRules.follow(it, was.subtitleStreams, source.subtitleStreams) ?: subtitleStreamIndex
            }
        return TrackSelection(audio, subtitle)
    }

    private suspend fun prepare(session: ActiveSession, request: PlaybackRequest): Outcome<PlaybackPlan> {
        val item = request.item
        if (!item.isPlayable) return AppError.PlaybackUnsupported.NotPlayable(item.name).failure()

        val prefs = settings.settings.value
        val caps =
            capabilitiesProvider
                .capabilities()
                .let { if (prefs.isSdrForced) it.withoutHdr() else it }
                .let { if (prefs.audioMode == AudioMode.ServerStereoAac) it.copy(maxAudioChannels = 2) else it }
        val startAt = request.startAt ?: ResumePolicy.resumePoint(item) ?: Ticks.ZERO
        val playbackRequest =
            PlaybackInfoRequest(
                itemId = item.id,
                startAt = startAt,
                audioStreamIndex = request.audioStreamIndex,
                subtitles = request.subtitles,
                maxStreamingBitrate = prefs.maxStreamingBitrate,
                capabilities = caps,
            )
        val gateway = session.connection.playback
        return gateway.playbackInfo(playbackRequest).flatMap { result ->
            val info =
                when (result) {
                    is PlaybackInfoResult.Refused ->
                        return@flatMap AppError.PlaybackUnsupported.Refused(result.reason).failure()
                    is PlaybackInfoResult.Playable -> result
                }
            val source =
                info.sources.firstOrNull { it.isLocalFile }
                    ?: info.sources.firstOrNull()
                    ?: return@flatMap AppError.PlaybackUnsupported.NoSource.failure()

            val transcodingUrl = source.transcodingUrl
            val method: PlayMethod
            val url =
                when {
                    source.supportsDirectPlay -> {
                        method = PlayMethod.DirectPlay
                        gateway.directPlayUrl(item.id, source)
                    }
                    source.supportsDirectStream && transcodingUrl != null -> {
                        method = PlayMethod.DirectStream
                        gateway.resolveServerUrl(transcodingUrl)
                    }
                    source.supportsTranscoding && transcodingUrl != null -> {
                        method = PlayMethod.Transcode
                        gateway.resolveServerUrl(transcodingUrl)
                    }
                    else -> return@flatMap AppError.PlaybackUnsupported.NoWayToPlay.failure()
                }
            val subtitleIndex =
                when (val subtitles = request.subtitles) {
                    SubtitleChoice.Default -> source.defaultSubtitleStreamIndex
                    SubtitleChoice.Off -> null
                    is SubtitleChoice.Stream -> subtitles.index
                }
            val external =
                source.subtitleStreams.mapNotNull { stream ->
                    if (
                        stream.delivery != SubtitleDelivery.External ||
                            method != PlayMethod.DirectPlay && stream.index != subtitleIndex
                    )
                        return@mapNotNull null
                    ExternalSubtitle(
                        stream,
                        gateway.resolveServerUrl(stream.deliveryUrl ?: return@mapNotNull null),
                        stream.deliveryFormat ?: return@mapNotNull null,
                    )
                }
            PlaybackPlan(
                    item = item,
                    source = source,
                    method = method,
                    streamUrl = url,
                    audioStreamIndex = request.audioStreamIndex ?: source.defaultAudioStreamIndex,
                    subtitleStreamIndex = subtitleIndex,
                    startAt = startAt,
                    playSessionId = info.playSessionId,
                    externalSubtitles = external,
                    detectedProjection =
                        StereoRules.projectionFor(
                            source.name ?: item.name,
                            source.videoStream?.width,
                            source.videoStream?.height,
                        ),
                    isFlatChosen = request.choice.isFlat,
                )
                .success()
        }
    }
}
