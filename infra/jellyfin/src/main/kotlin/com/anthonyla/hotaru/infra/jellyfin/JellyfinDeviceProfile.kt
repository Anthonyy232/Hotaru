package com.anthonyla.hotaru.infra.jellyfin

import com.anthonyla.hotaru.domain.AudioCodec
import com.anthonyla.hotaru.domain.DeviceCapabilities
import com.anthonyla.hotaru.domain.HdrFormat
import com.anthonyla.hotaru.domain.TextSubtitleFormat
import com.anthonyla.hotaru.domain.VideoCodec
import org.jellyfin.sdk.model.api.CodecType
import org.jellyfin.sdk.model.api.DeviceProfile
import org.jellyfin.sdk.model.api.DlnaProfileType
import org.jellyfin.sdk.model.api.MediaStreamProtocol
import org.jellyfin.sdk.model.api.ProfileConditionValue
import org.jellyfin.sdk.model.api.SubtitleDeliveryMethod
import org.jellyfin.sdk.model.api.VideoRangeType
import org.jellyfin.sdk.model.deviceprofile.buildDeviceProfile

internal object JellyfinDeviceProfile {

    fun build(caps: DeviceCapabilities, clientName: String): DeviceProfile = buildDeviceProfile {
        name = clientName

        val videoCodecs = caps.videoCodecs.map { it.codec }
        val transcodeAudio =
            listOf(AudioCodec.AAC, AudioCodec.MP3, AudioCodec.AC3, AudioCodec.EAC3, AudioCodec.Opus, AudioCodec.FLAC)
                .filter { it in caps.audioCodecs }
        val transcodeVideo = listOf(VideoCodec.HEVC, VideoCodec.H264).filter { it in videoCodecs }

        directPlayProfile {
            type = DlnaProfileType.VIDEO
            container(*caps.containers.toTypedArray())
            videoCodec(*videoCodecs.map { it.jellyfinName }.toTypedArray())
            audioCodec(*caps.audioCodecs.map { it.jellyfinName }.toTypedArray())
        }

        // fMP4 HLS only: Media3 plays it natively, and the server takes the first matching video profile anyway.
        transcodingProfile {
            type = DlnaProfileType.VIDEO
            protocol = MediaStreamProtocol.HLS
            container = "mp4"
            videoCodec(*transcodeVideo.map { it.jellyfinName }.toTypedArray())
            audioCodec(*transcodeAudio.map { it.jellyfinName }.toTypedArray())
            enableSubtitlesInManifest = true
            maxAudioChannels = caps.maxAudioChannels.toString()
            minSegments = 2
            segmentLength = 6
        }

        for (codec in caps.videoCodecs) {
            codecProfile {
                type = CodecType.VIDEO
                this.codec = codec.codec.jellyfinName
                conditions {
                    lowerThanOrEquals(ProfileConditionValue.WIDTH, codec.maxWidth)
                    lowerThanOrEquals(ProfileConditionValue.HEIGHT, codec.maxHeight)
                    lowerThanOrEquals(ProfileConditionValue.VIDEO_BIT_DEPTH, codec.maxBitDepth)
                    if (codec.profiles.isNotEmpty())
                        inCollection(ProfileConditionValue.VIDEO_PROFILE, codec.profiles.toList())
                    codec.maxLevel?.let { lowerThanOrEquals(ProfileConditionValue.VIDEO_LEVEL, it) }
                    val ranges = buildList {
                        add(VideoRangeType.SDR)
                        if (HdrFormat.HDR10 in codec.hdr) add(VideoRangeType.HDR10)
                        if (HdrFormat.HDR10Plus in codec.hdr) add(VideoRangeType.HDR10_PLUS)
                        if (HdrFormat.DolbyVision in codec.hdr)
                            addAll(
                                listOf(
                                    VideoRangeType.DOVI,
                                    VideoRangeType.DOVI_WITH_HDR10,
                                    VideoRangeType.DOVI_WITH_SDR,
                                )
                            )
                    }
                    inCollection(ProfileConditionValue.VIDEO_RANGE_TYPE, ranges.map { it.serialName })
                }
            }
        }
        codecProfile {
            type = CodecType.VIDEO_AUDIO
            conditions { lowerThanOrEquals(ProfileConditionValue.AUDIO_CHANNELS, caps.maxAudioChannels) }
        }

        for (fmt in TextSubtitleFormat.entries.flatMap { it.aliases.toList() }) {
            subtitleProfile(fmt, SubtitleDeliveryMethod.EXTERNAL)
            subtitleProfile(fmt, SubtitleDeliveryMethod.EMBED)
        }
        subtitleProfile("vtt", SubtitleDeliveryMethod.HLS)
        subtitleProfile("pgssub", SubtitleDeliveryMethod.EMBED)
        subtitleProfile("pgssub", SubtitleDeliveryMethod.ENCODE)
        subtitleProfile("dvdsub", SubtitleDeliveryMethod.EMBED)
        subtitleProfile("dvdsub", SubtitleDeliveryMethod.ENCODE)
        subtitleProfile("dvbsub", SubtitleDeliveryMethod.ENCODE)
    }

    private val VideoCodec.jellyfinName
        get() =
            when (this) {
                VideoCodec.H264 -> "h264"
                VideoCodec.HEVC -> "hevc"
                VideoCodec.AV1 -> "av1"
                VideoCodec.VP9 -> "vp9"
                VideoCodec.MPEG2 -> "mpeg2video"
            }

    private val AudioCodec.jellyfinName
        get() =
            when (this) {
                AudioCodec.AAC -> "aac"
                AudioCodec.MP3 -> "mp3"
                AudioCodec.FLAC -> "flac"
                AudioCodec.Opus -> "opus"
                AudioCodec.Vorbis -> "vorbis"
                AudioCodec.AC3 -> "ac3"
                AudioCodec.EAC3 -> "eac3"
                AudioCodec.AC4 -> "ac4"
                AudioCodec.DTS -> "dts"
                AudioCodec.TrueHD -> "truehd"
                AudioCodec.PcmS16LE -> "pcm_s16le"
                AudioCodec.PcmS24LE -> "pcm_s24le"
            }
}
