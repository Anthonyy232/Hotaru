package com.anthonyla.hotaru.application

import com.anthonyla.hotaru.application.playback.PlaybackRequest
import com.anthonyla.hotaru.application.playback.PlayedTracks
import com.anthonyla.hotaru.application.playback.TrackSelection
import com.anthonyla.hotaru.application.playback.ViewingChoice
import com.anthonyla.hotaru.application.ports.AudioMode
import com.anthonyla.hotaru.application.ports.PlaybackInfoResult
import com.anthonyla.hotaru.application.ports.PlaybackRefusal
import com.anthonyla.hotaru.domain.AudioStream
import com.anthonyla.hotaru.domain.MediaSource
import com.anthonyla.hotaru.domain.MediaSourceId
import com.anthonyla.hotaru.domain.PlayMethod
import com.anthonyla.hotaru.domain.PlaySessionId
import com.anthonyla.hotaru.domain.PlaybackPlan
import com.anthonyla.hotaru.domain.StereoLayout
import com.anthonyla.hotaru.domain.SubtitleChoice
import com.anthonyla.hotaru.domain.SubtitleDelivery
import com.anthonyla.hotaru.domain.SubtitleStream
import com.anthonyla.hotaru.domain.Ticks
import com.anthonyla.hotaru.domain.VideoStream
import com.anthonyla.hotaru.domain.ticks
import com.anthonyla.hotaru.testing.ApplicationHarness
import com.anthonyla.hotaru.testing.Fixtures
import com.anthonyla.hotaru.testing.getOrThrow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.test.runTest

class PreparePlaybackTest {
    private val streamed = Fixtures.source(Fixtures.auroraDrift, directPlay = false)

    private suspend fun ApplicationHarness.prepareWith(vararg sources: MediaSource): Outcome<PlaybackPlan> {
        fake.playbackInfo = { PlaybackInfoResult.Playable(sources.toList(), PlaySessionId("ps")) }
        return prepare(active, PlaybackRequest(Fixtures.auroraDrift))
    }

    private fun Outcome<*>.error(): AppError = assertIs<Outcome.Failure>(this).error

    @Test
    fun `tracks played last are followed by language then title, an unmatched one falls back to the default, and off stays off`() =
        runTest {
            val h = ApplicationHarness(backgroundScope)
            h.signedIn()
            val was = Fixtures.source(Fixtures.auroraDrift, directPlay = true)
            val next =
                was.copy(
                    streams =
                        listOf(
                            VideoStream(0, 1920, 1080),
                            AudioStream(1, "Japanese - AAC", "jpn"),
                            AudioStream(2, "English - AAC", "eng"),
                            AudioStream(3, "French - AAC", "fre"),
                            SubtitleStream(4, "eng", "English (PGS)", SubtitleDelivery.Embed),
                            SubtitleStream(5, "eng", "English", SubtitleDelivery.Embed),
                        ),
                    defaultAudioStreamIndex = 1,
                    defaultSubtitleStreamIndex = 4,
                )
            suspend fun after(played: TrackSelection, offered: MediaSource = next): TrackSelection {
                h.fake.playbackInfo = { PlaybackInfoResult.Playable(listOf(offered), PlaySessionId("ps")) }
                val plan =
                    h.prepare(
                            h.active,
                            PlaybackRequest(Fixtures.neonTide, choice = ViewingChoice(PlayedTracks(was, played))),
                        )
                        .getOrThrow()
                return TrackSelection(plan.audioStreamIndex, plan.subtitleStreamIndex)
            }

            assertEquals(TrackSelection(3, 5), after(TrackSelection(2, 3)))
            assertEquals(3, h.fake.lastPlaybackInfo?.audioStreamIndex, "the server streams the followed track")
            assertEquals(TrackSelection(2, 4), after(TrackSelection(1, 4)))
            assertEquals(TrackSelection(2, null), after(TrackSelection(1, null)))
            assertEquals(
                TrackSelection(1, 5),
                after(TrackSelection(2, 3), next.copy(streams = next.streams.filterNot { it.index == 3 })),
            )
        }

    @Test
    fun `subtitles that were off are asked off at once, so a followed default audio track needs no second ask`() =
        runTest {
            val h = ApplicationHarness(backgroundScope)
            h.signedIn()
            val was = Fixtures.source(Fixtures.auroraDrift, directPlay = true)
            val next = Fixtures.source(Fixtures.neonTide, directPlay = true).copy(defaultSubtitleStreamIndex = 4)
            h.fake.playbackInfo = { PlaybackInfoResult.Playable(listOf(next), PlaySessionId("ps")) }

            val plan =
                h.prepare(
                        h.active,
                        PlaybackRequest(
                            Fixtures.neonTide,
                            choice = ViewingChoice(PlayedTracks(was, TrackSelection(1, null))),
                        ),
                    )
                    .getOrThrow()

            assertEquals(TrackSelection(1, null), TrackSelection(plan.audioStreamIndex, plan.subtitleStreamIndex))
            assertEquals(listOf<SubtitleChoice>(SubtitleChoice.Off), h.fake.playbackInfoRequests.map { it.subtitles })
        }

    @Test
    fun `following an available external subtitle reuses the direct play response`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val was = Fixtures.source(Fixtures.auroraDrift, directPlay = true)
        val choice = ViewingChoice(PlayedTracks(was, TrackSelection(1, 3)))
        val plan = h.prepare(h.active, PlaybackRequest(Fixtures.neonTide, choice = choice)).getOrThrow()
        assertEquals(3, plan.subtitleStreamIndex)
        assertEquals(1, h.fake.playbackInfoRequests.size)
        assertEquals(3, plan.externalSubtitles.single().stream.index)
    }

    @Test
    fun `a server stream only attaches its selected external subtitle and keeps every option for later`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.fake.supportsDirectPlay = false
        val off = h.prepare(h.active, PlaybackRequest(Fixtures.neonTide, subtitles = SubtitleChoice.Off)).getOrThrow()
        assertTrue(off.externalSubtitles.isEmpty())
        assertEquals(listOf(3, 4), off.source.subtitleStreams.map { it.index })
        val was = Fixtures.source(Fixtures.auroraDrift, directPlay = true)
        val choice = ViewingChoice(PlayedTracks(was, TrackSelection(1, 3)))
        val on = h.prepare(h.active, PlaybackRequest(Fixtures.neonTide, choice = choice)).getOrThrow()
        assertEquals(SubtitleChoice.Stream(3), h.fake.lastPlaybackInfo?.subtitles)
        assertEquals(3, on.externalSubtitles.single().stream.index)
    }

    @Test
    fun `direct play plan resumes, maps 3d and side-loads external subtitles`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val plan = h.prepare(h.active, PlaybackRequest(Fixtures.auroraDrift)).getOrThrow()
        assertEquals(PlayMethod.DirectPlay, plan.method)
        assertEquals(40.minutes.ticks, plan.startAt)
        assertEquals(1, plan.audioStreamIndex)
        assertNull(plan.subtitleStreamIndex)
        assertEquals(1, plan.externalSubtitles.size)
        assertTrue(plan.externalSubtitles.single().url.value.startsWith("http://fake/"))

        val plan3d = h.prepare(h.active, PlaybackRequest(Fixtures.glassOrbit3D)).getOrThrow()
        assertEquals(StereoLayout.SideBySide, plan3d.stereo)
        assertEquals(Ticks.ZERO, plan3d.startAt)
    }

    @Test
    fun `audio mode decides channels and only server stereo asks for a downmix`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.prepare(h.active, PlaybackRequest(Fixtures.auroraDrift)).getOrThrow()
        var seen = assertNotNull(h.fake.lastPlaybackInfo)
        assertEquals(8, seen.capabilities.maxAudioChannels)

        h.settings.update { it.copy(audioMode = AudioMode.ServerStereoAac, isSdrForced = true) }
        h.prepare(h.active, PlaybackRequest(Fixtures.auroraDrift)).getOrThrow()
        seen = assertNotNull(h.fake.lastPlaybackInfo)
        assertEquals(2, seen.capabilities.maxAudioChannels)
        assertTrue(seen.capabilities.videoCodecs.all { it.hdr.isEmpty() })
    }

    @Test
    fun `a server stream plays the opaque TranscodingUrl over HLS`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.fake.supportsDirectPlay = false
        val plan = h.prepare(h.active, PlaybackRequest(Fixtures.neonTide)).getOrThrow()
        assertEquals(PlayMethod.DirectStream, plan.method)
        assertEquals(
            "http://fake/videos/movie-neon/master.m3u8?PlaySessionId=ps1&TranscodeReasons=AudioCodecNotSupported",
            plan.streamUrl.value,
        )
        assertTrue(plan.isHls)
    }

    @Test
    fun `a folder can't be played and asks the server nothing`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        assertEquals(
            AppError.PlaybackUnsupported.NotPlayable(Fixtures.signalLost.name),
            h.prepare(h.active, PlaybackRequest(Fixtures.signalLost)).error(),
        )
        assertNull(h.fake.lastPlaybackInfo)
    }

    @Test
    fun `a refusal keeps the server's why`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        for (reason in PlaybackRefusal.entries) {
            h.fake.playbackInfo = { PlaybackInfoResult.Refused(reason) }
            assertEquals(
                AppError.PlaybackUnsupported.Refused(reason),
                h.prepare(h.active, PlaybackRequest(Fixtures.auroraDrift)).error(),
            )
        }
    }

    @Test
    fun `a source plays directly if it can, and transcodes only when it can't stream`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val gateway = h.active.connection.playback
        val directSource = streamed.copy(supportsDirectPlay = true)
        val direct = h.prepareWith(directSource).getOrThrow()
        assertEquals(PlayMethod.DirectPlay, direct.method)
        assertEquals(gateway.directPlayUrl(Fixtures.auroraDrift.id, directSource), direct.streamUrl)

        val transcode = h.prepareWith(streamed.copy(supportsDirectStream = false)).getOrThrow()
        assertEquals(PlayMethod.Transcode, transcode.method)
        assertEquals(gateway.resolveServerUrl(assertNotNull(streamed.transcodingUrl)), transcode.streamUrl)
    }

    @Test
    fun `a source with no way to play, or no source, fails`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        assertEquals(
            AppError.PlaybackUnsupported.NoWayToPlay,
            h.prepareWith(streamed.copy(transcodingUrl = null)).error(),
        )
        assertEquals(
            AppError.PlaybackUnsupported.NoWayToPlay,
            h.prepareWith(streamed.copy(supportsDirectStream = false, supportsTranscoding = false)).error(),
        )
        assertEquals(AppError.PlaybackUnsupported.NoSource, h.prepareWith().error())
    }

    @Test
    fun `a local file plays before a remote source`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val remote = streamed.copy(id = MediaSourceId("remote"), isLocalFile = false)

        assertEquals(streamed.id, h.prepareWith(remote, streamed).getOrThrow().source.id)
        assertEquals(remote.id, h.prepareWith(remote).getOrThrow().source.id)
    }
}
