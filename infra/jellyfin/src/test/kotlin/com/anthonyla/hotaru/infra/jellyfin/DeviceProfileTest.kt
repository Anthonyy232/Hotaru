package com.anthonyla.hotaru.infra.jellyfin

import com.anthonyla.hotaru.domain.AudioCodec
import com.anthonyla.hotaru.domain.VideoCodec
import com.anthonyla.hotaru.testing.FakeCapabilitiesProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.jellyfin.sdk.model.api.CodecType
import org.jellyfin.sdk.model.api.ProfileConditionValue

class DeviceProfileTest {
    private val caps = FakeCapabilitiesProvider.quest3Like()

    @Test
    fun `video codec conditions follow the probed capabilities`() {
        val profile = JellyfinDeviceProfile.build(caps, "Hotaru")
        val hevc = profile.codecProfiles.single { it.type == CodecType.VIDEO && it.codec == "hevc" }
        assertEquals("183", hevc.conditions.single { it.property == ProfileConditionValue.VIDEO_LEVEL }.value)
        assertEquals("10", hevc.conditions.single { it.property == ProfileConditionValue.VIDEO_BIT_DEPTH }.value)
        assertEquals(
            "SDR|HDR10",
            hevc.conditions.single { it.property == ProfileConditionValue.VIDEO_RANGE_TYPE }.value,
        )
        val vp9 = profile.codecProfiles.single { it.type == CodecType.VIDEO && it.codec == "vp9" }
        assertTrue(
            vp9.conditions.none { it.property == ProfileConditionValue.VIDEO_LEVEL },
            "unknown level adds no condition",
        )
    }

    @Test
    fun `codec lists keep their order and only name what the device decodes`() {
        val profile = JellyfinDeviceProfile.build(caps, "Hotaru")
        val direct = profile.directPlayProfiles.single()
        assertEquals("h264,hevc,av1,vp9,mpeg2video", direct.videoCodec)
        assertEquals("aac,ac3,eac3,ac4,opus,flac,mp3,vorbis,dts,truehd,pcm_s16le,pcm_s24le", direct.audioCodec)
        val transcode = profile.transcodingProfiles.single { it.container == "mp4" }
        assertEquals("hevc,h264", transcode.videoCodec)
        assertEquals("aac,mp3,ac3,eac3,opus,flac", transcode.audioCodec)
        assertEquals(
            listOf("h264", "hevc", "av1", "vp9", "mpeg2video"),
            profile.codecProfiles.filter { it.type == CodecType.VIDEO }.map { it.codec },
        )

        val lean =
            JellyfinDeviceProfile.build(
                caps.copy(
                    videoCodecs = caps.videoCodecs.filter { it.codec != VideoCodec.H264 },
                    audioCodecs = caps.audioCodecs - AudioCodec.FLAC,
                ),
                "Hotaru",
            )
        assertEquals("hevc", lean.transcodingProfiles.single { it.container == "mp4" }.videoCodec)
        assertEquals("aac,mp3,ac3,eac3,opus", lean.transcodingProfiles.single { it.container == "mp4" }.audioCodec)
    }

    @Test
    fun `the channel limit caps both direct play and the video transcode`() {
        val stereo = JellyfinDeviceProfile.build(caps.copy(maxAudioChannels = 2), "Hotaru")
        assertEquals(
            "2",
            stereo.codecProfiles
                .single { it.type == CodecType.VIDEO_AUDIO }
                .conditions
                .single { it.property == ProfileConditionValue.AUDIO_CHANNELS }
                .value,
        )
        assertEquals("2", stereo.transcodingProfiles.single { it.container == "mp4" }.maxAudioChannels)
    }
}
