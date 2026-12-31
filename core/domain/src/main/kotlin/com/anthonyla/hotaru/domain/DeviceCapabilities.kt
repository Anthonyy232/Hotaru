package com.anthonyla.hotaru.domain

enum class VideoCodec {
    H264,
    HEVC,
    AV1,
    VP9,
    MPEG2,
}

enum class AudioCodec {
    AAC,
    MP3,
    FLAC,
    Opus,
    Vorbis,
    AC3,
    EAC3,
    AC4,
    DTS,
    TrueHD,
    PcmS16LE,
    PcmS24LE,
}

data class VideoCodecCapability(
    val codec: VideoCodec,
    val profiles: Set<String>,
    /**
     * Highest level in Jellyfin's integer notation (AVC 5.1 = 51, HEVC 5.1 = 153, AV1 seq_level_idx). Null = unknown.
     */
    val maxLevel: Int?,
    val maxWidth: Int,
    val maxHeight: Int,
    val maxBitDepth: Int,
    val hdr: Set<HdrFormat>,
)

data class DeviceCapabilities(
    val videoCodecs: List<VideoCodecCapability>,
    val audioCodecs: Set<AudioCodec>,
    val containers: Set<String>,
    val maxAudioChannels: Int,
) {
    fun withoutHdr(): DeviceCapabilities = copy(videoCodecs = videoCodecs.map { it.copy(hdr = emptySet()) })
}
