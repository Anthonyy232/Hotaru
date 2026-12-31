package com.anthonyla.hotaru.application

import com.anthonyla.hotaru.application.playback.PlayFailure
import com.anthonyla.hotaru.application.playback.PlaybackRequest
import com.anthonyla.hotaru.application.playback.TrackSelection
import com.anthonyla.hotaru.application.playback.UpNext
import com.anthonyla.hotaru.application.ports.PlaybackFailure
import com.anthonyla.hotaru.application.ports.PlaybackInfoResult
import com.anthonyla.hotaru.application.ports.PlayerState
import com.anthonyla.hotaru.application.ports.PlayerTrack
import com.anthonyla.hotaru.application.ports.PlaystateCommand
import com.anthonyla.hotaru.application.ports.SegmentAction
import com.anthonyla.hotaru.application.ports.ServerEvent
import com.anthonyla.hotaru.application.ports.VideoRenderTarget
import com.anthonyla.hotaru.application.stage.ViewerPresence
import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.MediaSegment
import com.anthonyla.hotaru.domain.MediaSegmentKind
import com.anthonyla.hotaru.domain.MediaSourceId
import com.anthonyla.hotaru.domain.PlaySessionId
import com.anthonyla.hotaru.domain.Projection
import com.anthonyla.hotaru.domain.SubtitleChoice
import com.anthonyla.hotaru.domain.Ticks
import com.anthonyla.hotaru.domain.UserData
import com.anthonyla.hotaru.domain.ticks
import com.anthonyla.hotaru.testing.ApplicationHarness
import com.anthonyla.hotaru.testing.FakeMediaPlayer
import com.anthonyla.hotaru.testing.Fixtures
import com.anthonyla.hotaru.testing.getOrThrow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackTest {

    @Test
    fun `play session reports start, progress cadence, a pause at once and stop`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        val player = h.players.last
        assertEquals(40.minutes.ticks, player.plan.startAt)
        assertTrue(player.headers.containsKey("Authorization"))
        runCurrent()
        assertEquals("start", h.fake.reports.first().first)

        advanceTimeBy(3.seconds)
        player.advance(3.seconds)
        runCurrent()
        advanceTimeBy(3.seconds)
        player.advance(3.seconds)
        runCurrent()
        assertEquals(2, h.fake.reports.count { it.first == "progress" })

        player.pause()
        runCurrent()
        assertEquals(3, h.fake.reports.count { it.first == "progress" })
        advanceTimeBy(15.seconds)
        runCurrent()
        assertEquals(4, h.fake.reports.count { it.first == "progress" })
        assertTrue(h.fake.reports.last().second.isPaused)
        assertTrue(h.fake.pings.isEmpty(), "direct play never pings")

        h.playback.stop()
        assertTrue(player.isReleased)
        assertNull(h.stage.state.value.playing)
        assertNull(h.playback.current.value)
        assertEquals("progress", h.fake.reports.last().first, "closing doesn't wait for the server")
        runCurrent()
        assertEquals("stopped", h.fake.reports.last().first)
    }

    @Test
    fun `reports carry the player's position and playback's ids, and the stopped one where it stopped`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        val player = h.players.last
        runCurrent()

        player.advance(3.seconds)
        advanceTimeBy(3.seconds)
        runCurrent()
        assertEquals((40.minutes + 3.seconds).ticks, h.fake.reports.last { it.first == "progress" }.second.position)

        player.seekTo(52.minutes.ticks)
        h.playback.stop()
        runCurrent()
        val stopped = h.fake.reports.single { it.first == "stopped" }.second
        assertEquals(Fixtures.auroraDrift.id, stopped.itemId)
        assertEquals(MediaSourceId("src-movie-aurora"), stopped.mediaSourceId)
        assertEquals(PlaySessionId("ps-movie-aurora"), stopped.playSessionId)
        assertEquals(52.minutes.ticks, stopped.position)
    }

    @Test
    fun `a stop tells screens where it stopped, and an item played to the end is played`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val changes = mutableListOf<Map<ItemId, UserData>>()
        backgroundScope.launch { h.userDataEvents.changes.toList(changes) }
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        runCurrent()

        h.players.last.seekTo(52.minutes.ticks)
        h.playback.stop()
        runCurrent()
        assertEquals(mapOf(Fixtures.auroraDrift.id to UserData(resumePosition = 52.minutes.ticks)), changes.single())

        val episode = Fixtures.episodes[1]
        h.settings.update { it.copy(isAutoplayEnabled = false) }
        h.play(PlaybackRequest(episode))
        runCurrent()
        h.players.last.seekTo(assertNotNull(episode.runtime))
        h.players.last.state.value = PlayerState.Ended
        runCurrent()
        assertEquals(mapOf(episode.id to UserData(isPlayed = true)), changes.last())
    }

    @Test
    fun `a stop near the end tells screens what the server made of it, not a resume point`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val changes = mutableListOf<Map<ItemId, UserData>>()
        backgroundScope.launch { h.userDataEvents.changes.toList(changes) }
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        runCurrent()

        h.players.last.seekTo(107.minutes.ticks)
        h.playback.stop()
        runCurrent()
        assertEquals(mapOf(Fixtures.auroraDrift.id to UserData(isPlayed = true)), changes.single())
    }

    @Test
    fun `a stop the server can't hear about tells screens nothing, leaving them what the server knows`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val changes = mutableListOf<Map<ItemId, UserData>>()
        backgroundScope.launch { h.userDataEvents.changes.toList(changes) }
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        runCurrent()

        h.players.last.seekTo(52.minutes.ticks)
        h.fake.isOffline = true
        h.playback.stop()
        runCurrent()
        assertTrue(changes.isEmpty())
        assertEquals(Fixtures.auroraDrift.userData, h.fake.items.getValue(Fixtures.auroraDrift.id).userData)
    }

    @Test
    fun `a rejected playback progress report ends the session`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        runCurrent()
        h.fake.validTokens.clear()

        advanceTimeBy(3.seconds)
        runCurrent()

        assertNull(h.sessions.active.value)
        assertTrue(h.secure.map.isEmpty())
        assertTrue(h.players.last.isReleased)
        assertNull(h.playback.current.value)
        assertNull(h.stage.state.value.playing)
    }

    @Test
    fun `account changes stop their player without stopping replacement playback`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        runCurrent()
        val first = h.players.last

        h.signIn(server, "Quest", "quest").getOrThrow()
        runCurrent()
        assertTrue(first.isReleased)
        assertNull(h.playback.current.value)

        h.play(PlaybackRequest(Fixtures.neonTide))
        h.signIn(server, "Quest", "quest").getOrThrow()
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        val replacement = h.players.last
        runCurrent()
        assertFalse(replacement.isReleased)

        h.signOut(forgetAccount = false)
        runCurrent()
        assertTrue(replacement.isReleased)
        assertNull(h.playback.current.value)
        assertNull(h.stage.state.value.playing)
    }

    @Test
    fun `a playback closed by switching accounts tells the new account's screens nothing`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        val changes = mutableListOf<Map<ItemId, UserData>>()
        backgroundScope.launch { h.userDataEvents.changes.toList(changes) }
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        val player = h.players.last
        runCurrent()

        h.signIn(server, "Guest", "guest").getOrThrow()
        runCurrent()
        assertTrue(player.isReleased)
        assertTrue(changes.isEmpty())
    }

    @Test
    fun `a sign out while another item prepares starts no player for it`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        val first = h.players.last
        h.fake.playbackInfoDelay = 1.seconds
        val failures = mutableListOf<PlayFailure>()
        backgroundScope.launch { h.playback.failures.toList(failures) }
        h.playback.play(PlaybackRequest(Fixtures.neonTide))
        runCurrent()

        h.signOut(forgetAccount = false)
        advanceTimeBy(1.seconds)
        runCurrent()

        assertTrue(failures.isEmpty())
        assertNull(h.playback.starting.value)
        assertSame(first, h.players.last)
        assertNull(h.playback.current.value)
        assertNull(h.stage.state.value.playing)
    }

    @Test
    fun `a playback stopped while still loading sends no stopped report`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        h.players.last.pause()
        h.playback.retry().getOrThrow()
        runCurrent()
        val before = h.fake.reports.toList()

        h.playback.stop()
        runCurrent()
        assertEquals(before, h.fake.reports)
    }

    @Test
    fun `2d plays in the window and keeps its player across immersive, 3d only plays immersive`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val window = VideoRenderTarget("window", 1280, 720)
        val cinema = VideoRenderTarget("cinema", 1920, 1080)

        h.play(PlaybackRequest(Fixtures.auroraDrift))
        val player = h.players.last
        assertEquals(false, h.stage.state.value.playing?.isImmersive)
        h.stage.surfaceChanged(window)
        assertEquals(window, player.target)

        h.playback.setImmersive(true)
        assertEquals(true, h.stage.state.value.playing?.isImmersive)
        h.stage.surfaceChanged(cinema)
        h.stage.surfaceDestroyed(window)
        assertEquals(cinema, player.target)
        assertSame(player, h.players.last)
        assertFalse(player.isReleased)

        h.stage.surfaceDestroyed(cinema)
        h.playback.setImmersive(false)
        h.stage.surfaceChanged(window)
        assertEquals(false, h.stage.state.value.playing?.isImmersive)
        assertEquals(window, player.target)
        assertSame(player, h.players.last)

        h.play(PlaybackRequest(Fixtures.glassOrbit3D))
        assertEquals(true, h.stage.state.value.playing?.isImmersive)
        h.stage.surfaceDestroyed(window)
        h.stage.surfaceChanged(cinema)
        assertEquals(cinema, h.players.last.target)
        assertEquals(window, player.target, "the released player gets no more surfaces")
        h.playback.setImmersive(false)
        assertTrue(h.players.last.isReleased)
        assertNull(h.playback.current.value)
        assertNull(h.stage.state.value.playing)
    }

    @Test
    fun `a video only its name calls 360 plays in the cinema, and the window restarts it flat where it was, to stay flat`() =
        runTest {
            val h = ApplicationHarness(backgroundScope)
            h.signedIn()
            h.fake.playbackInfo = { item ->
                PlaybackInfoResult.Playable(
                    listOf(Fixtures.source(item, directPlay = true).copy(name = "Lagoon VR360")),
                    PlaySessionId("ps"),
                )
            }
            h.play(PlaybackRequest(Fixtures.auroraDrift))
            val projected = h.players.last
            assertEquals(Projection.Equirect360, projected.plan.projection)
            assertEquals(true, h.stage.state.value.playing?.isImmersive)
            projected.seekTo(41.minutes.ticks)

            h.playback.setImmersive(false).getOrThrow()
            val flat = h.players.last
            assertTrue(projected.isReleased)
            assertTrue(flat.plan.isFlat)
            assertEquals(41.minutes.ticks, flat.plan.startAt)
            assertEquals(false, h.stage.state.value.playing?.isImmersive)

            flat.listTracks()
            runCurrent()
            h.playback.selectAudio(2).getOrThrow()
            h.playback.retry().getOrThrow()
            assertTrue(h.players.last.plan.isFlat)
            assertEquals(2, h.players.last.plan.audioStreamIndex)
        }

    @Test
    fun `a projected video the window can't restart flat closes instead of staying immersive`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.fake.playbackInfo = { item ->
            PlaybackInfoResult.Playable(
                listOf(Fixtures.source(item, directPlay = true).copy(name = "Lagoon VR360")),
                PlaySessionId("ps"),
            )
        }
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        val projected = h.players.last

        h.fake.isOffline = true
        h.playback.setImmersive(false)
        assertTrue(projected.isReleased)
        assertNull(h.playback.current.value)
        assertNull(h.stage.state.value.playing)
    }

    @Test
    fun `back in the cinema a video shown flat in the window gets its own projection again, and keeps it on restarts`() =
        runTest {
            val h = ApplicationHarness(backgroundScope)
            h.signedIn()
            h.fake.playbackInfo = { item ->
                PlaybackInfoResult.Playable(
                    listOf(Fixtures.source(item, directPlay = true).copy(name = "Lagoon VR360")),
                    PlaySessionId("ps"),
                )
            }
            h.play(PlaybackRequest(Fixtures.auroraDrift))
            h.playback.setImmersive(false).getOrThrow()
            val flat = h.players.last
            flat.seekTo(42.minutes.ticks)

            h.playback.setImmersive(true).getOrThrow()
            val projected = h.players.last
            assertTrue(flat.isReleased)
            assertEquals(Projection.Equirect360, projected.plan.projection)
            assertEquals(42.minutes.ticks, projected.plan.startAt)
            assertEquals(true, h.stage.state.value.playing?.isImmersive)

            h.playback.retry().getOrThrow()
            assertEquals(Projection.Equirect360, h.players.last.plan.projection)
            assertEquals(true, h.stage.state.value.playing?.isImmersive)
        }

    @Test
    fun `a 180 episode watched in the window sends the next one to the window flat, and the cinema gives it its projection back`() =
        runTest {
            val h = ApplicationHarness(backgroundScope)
            h.signedIn()
            h.fake.playbackInfo = { item ->
                PlaybackInfoResult.Playable(
                    listOf(Fixtures.source(item, directPlay = true).copy(name = "${item.name} VR180")),
                    PlaySessionId("ps-${item.id.value}"),
                )
            }
            val (e0, e1) = Fixtures.episodes
            h.play(PlaybackRequest(e0))
            assertEquals(true, h.stage.state.value.playing?.isImmersive)
            h.playback.setImmersive(false).getOrThrow()

            h.players.last.state.value = PlayerState.Ended
            runCurrent()
            advanceTimeBy(10.seconds)
            runCurrent()
            val next = h.players.last.plan
            assertEquals(e1.id, next.item.id)
            assertTrue(next.isFlat)
            assertEquals(Projection.Equirect180, next.detectedProjection)
            assertEquals(false, h.stage.state.value.playing?.isImmersive)

            h.playback.setImmersive(true).getOrThrow()
            assertEquals(Projection.Equirect180, h.players.last.plan.projection)
            assertEquals(true, h.stage.state.value.playing?.isImmersive)
        }

    @Test
    fun `paused server streams are pinged so the transcode stays alive`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.fake.supportsDirectPlay = false
        h.play(PlaybackRequest(Fixtures.neonTide))
        runCurrent()
        h.players.last.pause()
        advanceTimeBy(3.seconds)
        runCurrent()
        assertEquals(1, h.fake.pings.size)
        advanceTimeBy(15.seconds)
        runCurrent()
        assertEquals(2, h.fake.pings.size)
    }

    @Test
    fun `an ignored intro does not mask a commercial inside it`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.settings.update { it.copy(introAction = SegmentAction.Ignore) }
        val episode = Fixtures.episodes.first()
        h.fake.segments[episode.id] =
            listOf(
                MediaSegment(MediaSegmentKind.Intro, 30.seconds.ticks, 90.seconds.ticks),
                MediaSegment(MediaSegmentKind.Commercial, 45.seconds.ticks, 60.seconds.ticks),
            )
        h.play(PlaybackRequest(episode))
        val player = h.players.last
        player.position.value = 45.seconds.ticks
        runCurrent()
        assertEquals(60.seconds.ticks, player.position.value)
    }

    @Test
    fun `intro segments follow the configured action`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val episode = Fixtures.episodes[1]
        h.signedIn()

        var session = h.play(PlaybackRequest(episode))
        var player = h.players.last
        runCurrent()
        assertEquals(1, player.position.subscriptionCount.value)
        assertEquals(0, player.buffered.subscriptionCount.value)
        assertEquals(setOf(30.seconds.ticks, 90.seconds.ticks), player.boundaries)
        assertNull(session.activeSegment.value)
        player.position.value = 45.seconds.ticks
        runCurrent()
        assertEquals(90.seconds.ticks, assertNotNull(session.activeSegment.value).end)
        session.skipActiveSegment()
        assertEquals(90.seconds.ticks, player.position.value)
        assertNull(session.activeSegment.value)
        player.position.value = 50.seconds.ticks
        runCurrent()
        assertNull(session.activeSegment.value, "seeking back into a skipped intro doesn't prompt again")
        assertEquals(0, player.position.subscriptionCount.value)
        h.playback.stop()

        h.settings.update { it.copy(introAction = SegmentAction.Skip) }
        session = h.play(PlaybackRequest(episode))
        player = h.players.last
        runCurrent()
        player.position.value = 45.seconds.ticks
        runCurrent()
        assertNull(session.activeSegment.value)
        assertEquals(90.seconds.ticks, player.position.value)
        player.position.value = 50.seconds.ticks
        runCurrent()
        assertEquals(50.seconds.ticks, player.position.value, "seeking back into a skipped intro doesn't skip it again")
        assertEquals(0, player.position.subscriptionCount.value)
        h.playback.stop()

        h.settings.update { it.copy(introAction = SegmentAction.Ignore) }
        session = h.play(PlaybackRequest(episode))
        player = h.players.last
        runCurrent()
        player.position.value = 45.seconds.ticks
        runCurrent()
        assertNull(session.activeSegment.value)
        assertEquals(45.seconds.ticks, player.position.value)
    }

    @Test
    fun `autoplay follows the queue, then the series, then goes back to browsing`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val (e0, e1, e2) = Fixtures.episodes

        fun endPlayback() {
            h.players.last.state.value = PlayerState.Ended
            runCurrent()
            advanceTimeBy(10.seconds)
            runCurrent()
        }

        h.play(PlaybackRequest(e0), queue = listOf(e0, e2))
        val first = h.players.last
        runCurrent()
        endPlayback()
        assertEquals(e2.id, assertNotNull(h.playback.current.value).plan.item.id)
        assertTrue(first.isReleased)
        assertEquals(false, h.stage.state.value.playing?.isImmersive)

        first.state.value = PlayerState.Paused
        runCurrent()
        first.state.value = PlayerState.Ended
        runCurrent()
        assertEquals(e2.id, assertNotNull(h.playback.current.value).plan.item.id)

        endPlayback()
        assertNull(h.playback.current.value)
        assertNull(h.stage.state.value.playing)

        h.play(PlaybackRequest(e0))
        endPlayback()
        assertEquals(e1.id, assertNotNull(h.playback.current.value).plan.item.id)
        h.settings.update { it.copy(isAutoplayEnabled = false) }
        endPlayback()
        assertNull(h.playback.current.value)
        assertNull(h.stage.state.value.playing)

        h.play(PlaybackRequest(Fixtures.auroraDrift))
        h.playback.next()
        runCurrent()
        assertEquals(
            Fixtures.auroraDrift.id,
            assertNotNull(h.playback.current.value).plan.item.id,
            "a remote Next with nothing to follow keeps playing",
        )
        assertFalse(h.players.last.isReleased)
    }

    @Test
    fun `the next episode plays the audio and subtitles chosen for the last`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val (e0, e1) = Fixtures.episodes
        h.play(PlaybackRequest(e0))
        h.players.last.listTracks()
        runCurrent()
        h.playback.selectAudio(2).getOrThrow()
        h.playback.selectSubtitle(3).getOrThrow()

        h.players.last.state.value = PlayerState.Ended
        runCurrent()
        advanceTimeBy(10.seconds)
        runCurrent()
        val next = h.players.last.plan
        assertEquals(e1.id, next.item.id)
        assertEquals(2, next.audioStreamIndex)
        assertEquals(3, next.subtitleStreamIndex)
    }

    @Test
    fun `speed, subtitle delay and volume last through a retry, a server stream's track change and the next episode, and a new playback starts without them`() =
        runTest {
            val h = ApplicationHarness(backgroundScope)
            h.signedIn()
            h.fake.supportsDirectPlay = false
            val (e0, e1) = Fixtures.episodes
            h.play(PlaybackRequest(e0))
            h.playback.setSpeed(1.5f)
            h.playback.shiftSubtitles((-250).milliseconds)
            h.playback.setVolume(0f)
            fun assertTuned(player: FakeMediaPlayer) {
                assertEquals(1.5f, player.speed)
                assertEquals((-250).milliseconds, player.subtitleDelay)
                assertEquals(0f, player.volume)
            }
            assertTuned(h.players.last)

            h.playback.retry().getOrThrow()
            assertTuned(h.players.last)
            val beforeTrackChange = h.players.last
            h.playback.selectSubtitle(3).getOrThrow()
            assertTrue(beforeTrackChange !== h.players.last)
            assertTuned(h.players.last)
            h.players.last.state.value = PlayerState.Ended
            runCurrent()
            advanceTimeBy(10.seconds)
            runCurrent()
            assertEquals(e1.id, h.players.last.plan.item.id)
            assertTuned(h.players.last)

            h.playback.stop()
            h.play(PlaybackRequest(Fixtures.auroraDrift))
            assertEquals(1f, h.players.last.speed)
            assertEquals(Duration.ZERO, h.players.last.subtitleDelay)
            assertEquals(1f, h.players.last.volume)
        }

    @Test
    fun `a plan lists the streams its media carries`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val direct = h.play(PlaybackRequest(Fixtures.auroraDrift)).plan
        assertEquals(listOf(1, 2), direct.deliveredAudio.map { it.index })
        assertEquals(listOf(4, 3), direct.playerSubtitles.map { it.index })
        h.fake.supportsDirectPlay = false
        val stream = h.play(PlaybackRequest(Fixtures.auroraDrift, audioStreamIndex = 2)).plan
        assertEquals(listOf(2), stream.deliveredAudio.map { it.index })
    }

    @Test
    fun `the plan's streams are selected once the player lists its tracks`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.play(PlaybackRequest(Fixtures.auroraDrift, subtitles = SubtitleChoice.Stream(3)))
        runCurrent()
        assertNull(h.players.last.selectedAudio)
        val start = h.fake.reports.single { it.first == "start" }.second
        assertNull(start.audioStreamIndex)
        assertNull(start.subtitleStreamIndex)

        h.players.last.listTracks()
        runCurrent()
        assertEquals("a0", h.players.last.selectedAudio)
        assertEquals("s1", h.players.last.selectedSubtitle, "the side-loaded stream 3 is listed after the embedded 4")
        advanceTimeBy(3.seconds)
        runCurrent()
        val progress = h.fake.reports.last().second
        assertEquals(1, progress.audioStreamIndex)
        assertEquals(3, progress.subtitleStreamIndex)
    }

    @Test
    fun `direct play switches tracks in the player and keeps the other selection`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val session = h.play(PlaybackRequest(Fixtures.auroraDrift))
        val player = h.players.last
        player.listTracks()
        runCurrent()
        h.playback.selectSubtitle(3).getOrThrow()
        h.playback.selectAudio(2).getOrThrow()
        assertSame(player, h.players.last)
        assertEquals("a1", player.selectedAudio)
        assertEquals("s1", player.selectedSubtitle)
        assertEquals(TrackSelection(2, 3), session.selection.value)
        h.playback.selectSubtitle(null).getOrThrow()
        assertNull(player.selectedSubtitle)
    }

    @Test
    fun `a track the player can't play keeps its stream's place but is never selected`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val session = h.play(PlaybackRequest(Fixtures.auroraDrift))
        val player = h.players.last
        player.listTracks(audio = listOf(PlayerTrack("a0", isSupported = false), PlayerTrack("a1", isSupported = true)))
        runCurrent()
        assertEquals("a1", player.selectedAudio, "the plan's stream 1 can't play, so the first that can")
        assertEquals(TrackSelection(2, null), session.selection.value)

        h.playback.selectAudio(1).getOrThrow()
        assertEquals("a1", player.selectedAudio)
        advanceTimeBy(3.seconds)
        runCurrent()
        assertEquals(2, h.fake.reports.last().second.audioStreamIndex)
    }

    @Test
    fun `player tracks past the plan's streams and streams past the player's tracks pair with nothing`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val session = h.play(PlaybackRequest(Fixtures.auroraDrift))
        val player = h.players.last
        val captions = PlayerTrack("cc", isSupported = true)
        player.listTracks(
            audio = listOf(PlayerTrack("a0", isSupported = true)),
            subtitles = listOf(PlayerTrack("s0", isSupported = true), PlayerTrack("s1", isSupported = true), captions),
        )
        runCurrent()
        val tracks = session.tracks.first()
        assertEquals(listOf("a0" to 1), tracks.audio.map { it.id to it.stream.index })
        assertEquals(listOf("s0" to 4, "s1" to 3), tracks.subtitles.map { it.id to it.stream.index })

        h.playback.selectAudio(2).getOrThrow()
        assertEquals("a0", player.selectedAudio)
        assertEquals(TrackSelection(1, null), session.selection.value)
    }

    @Test
    fun `retry before direct play lists tracks keeps the requested streams`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.play(PlaybackRequest(Fixtures.auroraDrift, audioStreamIndex = 2, subtitles = SubtitleChoice.Stream(3)))

        val first = h.players.last
        h.playback.retry().getOrThrow()
        assertTrue(first.isReleased)
        h.players.last.listTracks()
        runCurrent()
        assertEquals("a1", h.players.last.selectedAudio)
        assertEquals("s1", h.players.last.selectedSubtitle)
    }

    @Test
    fun `retry after a player error starts the item over where it stopped with the same tracks`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.fake.supportsDirectPlay = false
        h.play(PlaybackRequest(Fixtures.neonTide, audioStreamIndex = 2, subtitles = SubtitleChoice.Stream(3)))
        val failed = h.players.last
        failed.position.value = 7.minutes.ticks
        failed.state.value = PlayerState.Error(PlaybackFailure.Network)

        h.playback.retry().getOrThrow()
        val retried = h.players.last
        assertTrue(failed.isReleased)
        assertEquals(7.minutes.ticks, retried.plan.startAt)
        assertEquals(2, retried.plan.audioStreamIndex)
        assertEquals(3, retried.plan.subtitleStreamIndex)
        assertEquals(PlayerState.Playing, retried.state.value)
    }

    @Test
    fun `track change on a server stream re-prepares at the current position`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.fake.supportsDirectPlay = false
        h.play(PlaybackRequest(Fixtures.neonTide))
        val first = h.players.last
        runCurrent()
        first.position.value = 12.minutes.ticks
        h.playback.selectSubtitle(3).getOrThrow()
        val second = h.players.last
        assertTrue(first !== second)
        assertEquals(12.minutes.ticks, second.plan.startAt)
        assertEquals(1, second.plan.audioStreamIndex)
        assertEquals(3, second.plan.subtitleStreamIndex)
        h.playback.selectAudio(2).getOrThrow()
        val third = h.players.last
        assertEquals(2, third.plan.audioStreamIndex)
        assertEquals(3, third.plan.subtitleStreamIndex)

        h.playback.selectAudio(2).getOrThrow()
        assertSame(third, h.players.last, "re-picking the playing tracks keeps the stream")

        third.pause()
        h.playback.selectSubtitle(null).getOrThrow()
        val paused = h.players.last
        assertEquals(PlayerState.Loading, paused.state.value, "a paused video stays paused")
        paused.state.value = PlayerState.Paused
        runCurrent()
        assertEquals("start", h.fake.reports.last().first)
        assertTrue(h.fake.reports.last().second.isPaused)
    }

    @Test
    fun `taking the headset off pauses playing or buffering video, and putting it on resumes only what that paused`() =
        runTest {
            val h = ApplicationHarness(backgroundScope)
            h.signedIn()
            h.play(PlaybackRequest(Fixtures.auroraDrift))
            val player = h.players.last

            h.presence.headsetWorn(false)
            runCurrent()
            assertIs<PlayerState.Paused>(player.state.value)
            h.presence.headsetWorn(true)
            runCurrent()
            assertIs<PlayerState.Playing>(player.state.value)

            h.playback.pause()
            h.presence.headsetWorn(false)
            runCurrent()
            h.presence.headsetWorn(true)
            runCurrent()
            assertIs<PlayerState.Paused>(player.state.value)

            player.state.value = PlayerState.Buffering
            h.presence.headsetWorn(false)
            runCurrent()
            assertIs<PlayerState.Paused>(player.state.value)
            h.presence.headsetWorn(true)
            runCurrent()
            assertIs<PlayerState.Playing>(player.state.value)
        }

    @Test
    fun `moving the picture from the window to the cinema and back never pauses it`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        val states = mutableListOf<PlayerState>()
        backgroundScope.launch { h.players.last.state.toList(states) }
        runCurrent()

        h.playback.setImmersive(true).getOrThrow()
        h.presence.windowShown(false)
        runCurrent()
        advanceTimeBy(1.seconds)
        runCurrent()
        h.presence.cinemaShown(true)
        runCurrent()
        advanceTimeBy(1.minutes)
        runCurrent()
        h.playback.setImmersive(false).getOrThrow()
        h.presence.cinemaShown(false)
        runCurrent()
        advanceTimeBy(1.seconds)
        runCurrent()
        h.presence.windowShown(true)
        runCurrent()
        advanceTimeBy(1.minutes)
        runCurrent()

        assertEquals(listOf<PlayerState>(PlayerState.Playing), states)
    }

    @Test
    fun `the last surface closing pauses once a hand-off had time to land, but the headset coming off pauses at once`() =
        runTest {
            val h = ApplicationHarness(backgroundScope)
            h.signedIn()
            h.play(PlaybackRequest(Fixtures.auroraDrift))
            val player = h.players.last

            h.presence.windowShown(false)
            runCurrent()
            advanceTimeBy(ViewerPresence.HAND_OFF - 1.milliseconds)
            runCurrent()
            assertIs<PlayerState.Playing>(player.state.value)
            advanceTimeBy(1.milliseconds)
            runCurrent()
            assertIs<PlayerState.Paused>(player.state.value)
            h.presence.windowShown(true)
            runCurrent()
            assertIs<PlayerState.Playing>(player.state.value)

            h.playback.setImmersive(true).getOrThrow()
            h.presence.cinemaShown(true)
            h.presence.windowShown(false)
            runCurrent()
            advanceTimeBy(ViewerPresence.HAND_OFF)
            runCurrent()
            assertIs<PlayerState.Playing>(player.state.value)
            h.presence.cinemaShown(false)
            runCurrent()
            h.presence.headsetWorn(false)
            runCurrent()
            assertIs<PlayerState.Paused>(player.state.value)
        }

    @Test
    fun `a next episode that loads while the headset is off starts paused until it is back on`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val (e0, e1) = Fixtures.episodes
        h.play(PlaybackRequest(e0))
        h.fake.playbackInfoDelay = 1.seconds
        h.players.last.state.value = PlayerState.Ended
        runCurrent()
        advanceTimeBy(10.seconds)
        runCurrent()

        h.presence.headsetWorn(false)
        runCurrent()
        advanceTimeBy(1.seconds)
        runCurrent()
        val next = h.players.last
        assertEquals(e1.id, next.plan.item.id)
        assertIs<PlayerState.Loading>(next.state.value, "never told to play")

        h.presence.headsetWorn(true)
        runCurrent()
        assertIs<PlayerState.Playing>(next.state.value)
    }

    @Test
    fun `a remote unpause while the headset is off plays, but up next waits for the viewer and then plays`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.play(PlaybackRequest(Fixtures.episodes[0]))
        h.presence.headsetWorn(false)
        runCurrent()
        h.fake.events.emit(ServerEvent.Playstate(PlaystateCommand.Unpause, null))
        runCurrent()
        assertIs<PlayerState.Playing>(h.players.last.state.value)

        h.players.last.state.value = PlayerState.Ended
        runCurrent()
        advanceTimeBy(1.minutes)
        runCurrent()
        assertEquals(Fixtures.episodes[0].id, h.players.last.plan.item.id)
        assertEquals(UpNext.Countdown(Fixtures.episodes[1], 10.seconds), h.playback.upNext.value)

        h.presence.headsetWorn(true)
        runCurrent()
        advanceTimeBy(10.seconds)
        runCurrent()
        assertEquals(Fixtures.episodes[1].id, h.players.last.plan.item.id)
        assertIs<PlayerState.Playing>(h.players.last.state.value)
    }

    @Test
    fun `a headset pause ends with its playback`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.play(PlaybackRequest(Fixtures.episodes[0]))
        h.presence.headsetWorn(false)
        runCurrent()
        h.playback.stop()

        h.play(PlaybackRequest(Fixtures.auroraDrift))
        assertIs<PlayerState.Playing>(h.players.last.state.value)
    }

    @Test
    fun `a failed replacement keeps playback paused until the headset is back on`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        val player = h.players.last
        h.presence.headsetWorn(false)
        runCurrent()
        h.fake.isOffline = true
        h.playback.play(PlaybackRequest(Fixtures.neonTide))
        runCurrent()
        assertSame(player, h.playback.current.value?.player)
        assertIs<PlayerState.Paused>(player.state.value)
        h.fake.isOffline = false

        h.presence.headsetWorn(true)
        runCurrent()
        assertIs<PlayerState.Playing>(player.state.value)
    }

    @Test
    fun `a retry plays though the headset that paused it is still off`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        h.presence.headsetWorn(false)
        runCurrent()
        h.players.last.state.value = PlayerState.Error(PlaybackFailure.Network)

        h.playback.retry().getOrThrow()
        assertIs<PlayerState.Playing>(h.players.last.state.value)
    }

    @Test
    fun `a pause while the headset holds is the viewer's, so putting it on keeps it paused`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        h.presence.headsetWorn(false)
        runCurrent()
        h.playback.pause()

        h.presence.headsetWorn(true)
        runCurrent()
        assertIs<PlayerState.Paused>(h.players.last.state.value)
    }

    @Test
    fun `a held server stream restarts held for a track change and plays when the headset is back on`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.fake.supportsDirectPlay = false
        h.play(PlaybackRequest(Fixtures.neonTide))
        h.presence.headsetWorn(false)
        runCurrent()
        h.playback.selectAudio(2).getOrThrow()
        val restarted = h.players.last
        assertEquals(2, restarted.plan.audioStreamIndex)
        assertIs<PlayerState.Loading>(restarted.state.value, "never told to play")

        h.presence.headsetWorn(true)
        runCurrent()
        assertIs<PlayerState.Playing>(restarted.state.value)
    }

    private suspend fun TestScope.nextEpisodeAfter(during: (ApplicationHarness) -> Unit): FakeMediaPlayer {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.play(PlaybackRequest(Fixtures.episodes[0]))
        h.fake.playbackInfoDelay = 1.seconds
        h.players.last.state.value = PlayerState.Ended
        runCurrent()
        advanceTimeBy(10.seconds)
        runCurrent()
        during(h)
        advanceTimeBy(1.seconds)
        runCurrent()
        return h.players.last.also { assertEquals(Fixtures.episodes[1].id, it.plan.item.id) }
    }

    @Test
    fun `a pause while the next episode loads outlasts the headset coming off and back on`() = runTest {
        val next = nextEpisodeAfter {
            it.playback.pause()
            it.presence.headsetWorn(false)
            runCurrent()
            it.presence.headsetWorn(true)
            runCurrent()
        }
        assertIs<PlayerState.Loading>(next.state.value, "never told to play")
    }

    @Test
    fun `the headset back on before the next episode starts lets it play`() = runTest {
        val next = nextEpisodeAfter {
            it.presence.headsetWorn(false)
            runCurrent()
            it.presence.headsetWorn(true)
            runCurrent()
        }
        assertIs<PlayerState.Playing>(next.state.value)
    }

    @Test
    fun `a resume while the next episode loads lets it play`() = runTest {
        val next = nextEpisodeAfter {
            it.playback.pause()
            it.playback.resume()
        }
        assertIs<PlayerState.Playing>(next.state.value)
    }

    @Test
    fun `seeking back during up next resumes progress and the next end gets a fresh countdown`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val (episode, next) = Fixtures.episodes
        h.play(PlaybackRequest(episode))
        val player = h.players.last
        runCurrent()
        player.seekTo(assertNotNull(episode.runtime))
        player.state.value = PlayerState.Ended
        advanceTimeBy(4.seconds)
        runCurrent()
        assertEquals(UpNext.Countdown(next, 6.seconds), h.playback.upNext.value)

        h.fake.events.emit(ServerEvent.Playstate(PlaystateCommand.Seek, 12.minutes.ticks))
        runCurrent()
        player.state.value = PlayerState.Playing
        runCurrent()
        assertNull(h.playback.upNext.value)
        player.advance(3.seconds)
        advanceTimeBy(12.seconds)
        runCurrent()
        assertEquals(episode.id, h.playback.current.value?.plan?.item?.id)
        val progress = h.fake.reports.last { it.first == "progress" }.second
        assertEquals((12.minutes + 3.seconds).ticks, progress.position)
        assertFalse(progress.isPaused)

        player.state.value = PlayerState.Ended
        runCurrent()
        assertEquals(UpNext.Countdown(next, 10.seconds), h.playback.upNext.value)
    }

    @Test
    fun `the up next countdown runs only while the headset is on`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.play(PlaybackRequest(Fixtures.episodes[0]))
        h.players.last.state.value = PlayerState.Ended
        runCurrent()
        assertEquals(UpNext.Countdown(Fixtures.episodes[1], 10.seconds), h.playback.upNext.value)

        advanceTimeBy(3.seconds)
        runCurrent()
        h.presence.headsetWorn(false)
        runCurrent()
        advanceTimeBy(1.minutes)
        runCurrent()
        assertEquals(Fixtures.episodes[0].id, h.players.last.plan.item.id)
        assertEquals(UpNext.Countdown(Fixtures.episodes[1], 7.seconds), h.playback.upNext.value)

        h.presence.headsetWorn(true)
        runCurrent()
        advanceTimeBy(7.seconds)
        runCurrent()
        assertNull(h.playback.upNext.value)
        assertEquals(Fixtures.episodes[1].id, h.players.last.plan.item.id)
        assertIs<PlayerState.Playing>(h.players.last.state.value)
    }

    @Test
    fun `up next plays at once on request, and a cancel goes back to browsing from the window but holds the cinema's last frame`() =
        runTest {
            val h = ApplicationHarness(backgroundScope)
            h.signedIn()
            val (e0, e1) = Fixtures.episodes
            h.play(PlaybackRequest(e0))
            h.players.last.state.value = PlayerState.Ended
            runCurrent()
            h.playback.answerUpNext(play = true)
            runCurrent()
            assertEquals(e1.id, h.players.last.plan.item.id)

            h.players.last.state.value = PlayerState.Ended
            runCurrent()
            h.playback.answerUpNext(play = false)
            runCurrent()
            assertNull(h.playback.current.value)
            assertNull(h.stage.state.value.playing)

            h.play(PlaybackRequest(e0))
            h.playback.setImmersive(true)
            val ended = h.players.last
            ended.state.value = PlayerState.Ended
            runCurrent()
            h.playback.answerUpNext(play = false)
            advanceTimeBy(1.minutes)
            runCurrent()
            assertSame(ended, h.playback.current.value?.player)
            assertEquals(true, h.stage.state.value.playing?.isImmersive)
            assertNull(h.playback.upNext.value)

            h.playback.replay().getOrThrow()
            assertTrue(ended.isReleased)
            assertEquals(e0.id, h.players.last.plan.item.id)
            assertEquals(Ticks.ZERO, h.players.last.plan.startAt)
        }

    @Test
    fun `after three episodes nobody touched, the next waits to hear the viewer is still watching`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val queue = Fixtures.episodes + listOf(Fixtures.auroraDrift, Fixtures.neonTide, Fixtures.glassOrbit3D)
        h.play(PlaybackRequest(queue[0]), queue)
        fun endUnattended() {
            h.players.last.state.value = PlayerState.Ended
            runCurrent()
            advanceTimeBy(10.seconds)
            runCurrent()
        }

        endUnattended()
        h.playback.viewerActed()
        repeat(3) { endUnattended() }
        assertEquals(Fixtures.neonTide.id, h.players.last.plan.item.id)

        h.players.last.state.value = PlayerState.Ended
        advanceTimeBy(1.minutes)
        runCurrent()
        assertEquals(UpNext.StillWatching(Fixtures.glassOrbit3D), h.playback.upNext.value)
        assertEquals(Fixtures.neonTide.id, h.players.last.plan.item.id)

        h.playback.answerUpNext(play = true)
        runCurrent()
        assertEquals(Fixtures.glassOrbit3D.id, h.players.last.plan.item.id)
    }

    @Test
    fun `the headset coming off while a remote next track finds nothing leaves a paused item paused`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        h.play(PlaybackRequest(Fixtures.episodes[2]))
        val player = h.players.last
        h.playback.pause()
        h.fake.episodesDelay = 1.seconds
        h.playback.next()
        runCurrent()

        h.presence.headsetWorn(false)
        runCurrent()
        advanceTimeBy(1.seconds)
        runCurrent()
        h.presence.headsetWorn(true)
        runCurrent()
        assertSame(player, h.players.last)
        assertIs<PlayerState.Paused>(player.state.value)
    }

    @Test
    fun `a sign out while the next episode loads starts nothing and reports no failure`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.play(PlaybackRequest(Fixtures.episodes[0]))
        val ended = h.players.last
        var failed: PlayFailure? = null
        backgroundScope.launch { failed = h.playback.failures.first() }
        h.fake.playbackInfoDelay = 1.seconds
        ended.state.value = PlayerState.Ended
        runCurrent()
        h.playback.answerUpNext(play = true)
        runCurrent()
        assertEquals(Fixtures.episodes[1].id, h.playback.starting.value?.item?.id)

        h.signOut(forgetAccount = false)
        advanceTimeBy(1.seconds)
        runCurrent()
        assertSame(ended, h.players.last)
        assertNull(failed)
        assertNull(h.stage.state.value.playing)
    }
}
