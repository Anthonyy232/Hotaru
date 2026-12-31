package com.anthonyla.hotaru.domain

enum class Video3DFormat {
    HalfSideBySide,
    FullSideBySide,
    FullTopAndBottom,
    HalfTopAndBottom,
    MVC,
}

enum class StereoLayout {
    Mono,
    SideBySide,
    TopBottom,
}

enum class Projection {
    Rectilinear,
    Equirect180,
    Equirect360,
}

enum class HdrFormat {
    HDR10,
    HDR10Plus,
    DolbyVision,
}

enum class SubtitleDelivery {
    Encode,
    Embed,
    External,
    Hls,
    Drop,
}

enum class TranscodingProtocol {
    Http,
    Hls,
}

sealed interface MediaStream {
    val index: Int
}

sealed interface TrackStream : MediaStream {
    val language: String?
    val displayTitle: String?
}

data class VideoStream(
    override val index: Int,
    val width: Int?,
    val height: Int?,
) : MediaStream

data class AudioStream(
    override val index: Int,
    override val displayTitle: String?,
    override val language: String? = null,
) : TrackStream

data class SubtitleStream(
    override val index: Int,
    override val language: String?,
    override val displayTitle: String?,
    val delivery: SubtitleDelivery?,
    val deliveryUrl: OpaqueUrl? = null,
    val deliveryFormat: TextSubtitleFormat? = null,
) : TrackStream

data class ExternalSubtitle(val stream: SubtitleStream, val url: OpaqueUrl, val format: TextSubtitleFormat)

sealed interface SubtitleChoice {
    data object Default : SubtitleChoice

    data object Off : SubtitleChoice

    data class Stream(val index: Int) : SubtitleChoice
}

data class MediaSource(
    val id: MediaSourceId,
    val name: String?,
    val runtime: Ticks?,
    val isLocalFile: Boolean,
    val eTag: String?,
    val supportsDirectPlay: Boolean,
    val supportsDirectStream: Boolean,
    val supportsTranscoding: Boolean,
    val transcodingUrl: OpaqueUrl?,
    val transcodingProtocol: TranscodingProtocol,
    val streams: List<MediaStream>,
    val defaultAudioStreamIndex: Int?,
    val defaultSubtitleStreamIndex: Int?,
    val video3DFormat: Video3DFormat?,
    val hasSegments: Boolean,
    val bitrate: Int? = null,
) {
    val videoStream: VideoStream? = streams.firstNotNullOfOrNull { it as? VideoStream }
    val audioStreams: List<AudioStream> = streams.filterIsInstance<AudioStream>()
    val subtitleStreams: List<SubtitleStream> = streams.filterIsInstance<SubtitleStream>()
}

enum class PlayMethod {
    DirectPlay,
    DirectStream,
    Transcode,
}

data class PlaybackPlan(
    val item: MediaItem,
    val source: MediaSource,
    val method: PlayMethod,
    val streamUrl: OpaqueUrl,
    val audioStreamIndex: Int?,
    val subtitleStreamIndex: Int?,
    val startAt: Ticks,
    val playSessionId: PlaySessionId,
    val externalSubtitles: List<ExternalSubtitle>,
    val detectedProjection: Projection,
    val isFlatChosen: Boolean = false,
) {
    private val video = source.videoStream
    val stereo: StereoLayout = StereoRules.layoutFor(source.video3DFormat)
    val canPlayInWindow: Boolean
        get() = stereo == StereoLayout.Mono

    val projection: Projection
        get() = if (isFlatChosen && canPlayInWindow) Projection.Rectilinear else detectedProjection

    val isFlatForced: Boolean
        get() = projection != detectedProjection

    val perEyeAspect: Float = StereoRules.perEyeAspect(source.video3DFormat, video?.width, video?.height)

    val runtime: Ticks?
        get() = source.runtime ?: item.runtime

    /**
     * Remux and transcode both run a server-side stream: track changes need a new PlaybackInfo and HLS jobs need pings.
     */
    val isServerStream: Boolean
        get() = method != PlayMethod.DirectPlay

    val isHls: Boolean
        get() = isServerStream && source.transcodingProtocol == TranscodingProtocol.Hls

    val deliveredAudio: List<AudioStream> =
        if (isServerStream) source.audioStreams.filter { it.index == audioStreamIndex } else source.audioStreams
    val playerSubtitles: List<SubtitleStream> =
        source.subtitleStreams.filter { it.delivery == SubtitleDelivery.Embed || it.delivery == SubtitleDelivery.Hls } +
            externalSubtitles.map { it.stream }
    val isFlat: Boolean
        get() = projection == Projection.Rectilinear

    val needsImmersive: Boolean
        get() = !canPlayInWindow || !isFlat
}

data class Chapter(val name: String?, val start: Ticks)

class Trickplay(
    private val sheetUrl: (Int) -> OpaqueUrl,
    val headers: Map<String, String>,
    val columns: Int,
    val perSheet: Int,
    val count: Int,
    val interval: Ticks,
    val thumbnailWidth: Int,
    val thumbnailHeight: Int,
) {
    private var lastSheet: Pair<Int, OpaqueUrl>? = null

    fun thumbnailAt(position: Ticks): TrickplayThumbnail {
        val index = (position.value / interval.value).coerceIn(0, count - 1L).toInt()
        val sheet = index / perSheet
        val url = lastSheet?.takeIf { it.first == sheet }?.second ?: sheetUrl(sheet).also { lastSheet = sheet to it }
        val cell = index % perSheet
        return TrickplayThumbnail(
            url,
            headers,
            cell % columns * thumbnailWidth,
            cell / columns * thumbnailHeight,
            thumbnailWidth,
            thumbnailHeight,
        )
    }
}

data class TrickplayThumbnail(
    val sheet: OpaqueUrl,
    val headers: Map<String, String>,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
)

enum class MediaSegmentKind {
    Intro,
    Outro,
    Recap,
    Preview,
    Commercial,
    Unknown,
}

data class MediaSegment(val kind: MediaSegmentKind, val start: Ticks, val end: Ticks) {
    operator fun contains(position: Ticks): Boolean = position >= start && position < end
}
