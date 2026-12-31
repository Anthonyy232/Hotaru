package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.application.playback.PickableStreams
import com.anthonyla.hotaru.application.playback.PlaybackRequest
import com.anthonyla.hotaru.application.playback.SessionTracks
import com.anthonyla.hotaru.application.playback.TrackSelection
import com.anthonyla.hotaru.application.ports.PlaybackFailure
import com.anthonyla.hotaru.application.ports.PlaybackInfoResult
import com.anthonyla.hotaru.application.ports.PlaybackRefusal
import com.anthonyla.hotaru.application.ports.PlayerState
import com.anthonyla.hotaru.application.ports.PlayerTrack
import com.anthonyla.hotaru.application.ports.ScreenPlacement
import com.anthonyla.hotaru.domain.AudioStream
import com.anthonyla.hotaru.domain.Environment
import com.anthonyla.hotaru.domain.ScreenGeometry
import com.anthonyla.hotaru.domain.SubtitleChoice
import com.anthonyla.hotaru.domain.SubtitleDelivery
import com.anthonyla.hotaru.domain.SubtitleStream
import com.anthonyla.hotaru.domain.ticks
import com.anthonyla.hotaru.presentation.player.PlayAction
import com.anthonyla.hotaru.presentation.player.PlayerIntent
import com.anthonyla.hotaru.presentation.player.PlayerUiState
import com.anthonyla.hotaru.presentation.player.TrackOption
import com.anthonyla.hotaru.testing.ApplicationHarness
import com.anthonyla.hotaru.testing.Fixtures
import com.anthonyla.hotaru.testing.getOrThrow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerViewModelTest {
    @Test
    fun `player controls speak in fractions of the duration and the screen range`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = playerViewModel(h)
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        val player = h.players.last
        player.listTracks()
        player.duration.value = 100.minutes.ticks
        runCurrent()
        assertEquals(listOf(0f, 0.2f, 0.4f, 0.6f, 0.8f), vm.state.value.chapterFractions)
        assertEquals("Off", vm.state.value.subtitleOptions.first { it.isSelected }.label)

        vm.onIntent(PlayerIntent.Scrub(0.25f))
        assertEquals("25:00", vm.state.value.positionText)
        assertEquals("Chapter 2 · 25:00", vm.state.value.previewLabel)
        vm.onIntent(PlayerIntent.SeekTo(0.25f))
        assertEquals(25.minutes.ticks, player.position.value)

        vm.onIntent(PlayerIntent.ResizeScreen(1f))
        runCurrent()
        assertEquals(ScreenGeometry.MAX_WIDTH_METERS, h.stage.state.value.screen.widthMeters)
        assertEquals(1f, vm.state.value.screenSizeFraction)
    }

    @Test
    fun `a moved screen stays where it was put for later items until a recenter`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = playerViewModel(h)
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        vm.onIntent(PlayerIntent.WatchInImmersive)
        runCurrent()
        val placement = ScreenPlacement(0.5f, 0.2f, -3f, 1f, 0f, 0f, 0f)

        vm.onIntent(PlayerIntent.ScreenMoved(placement))
        runCurrent()
        assertEquals(placement, h.settings.settings.value.cinemaScreenPlacement)
        h.play(PlaybackRequest(Fixtures.neonTide))
        runCurrent()
        assertEquals(placement, h.stage.screenPlacement)

        vm.onIntent(PlayerIntent.Recentered)
        runCurrent()
        assertNull(h.stage.screenPlacement)
    }

    @Test
    fun `cinema settings exist only in immersive, apply now, carry to the next item and close on the way back to the window`() =
        runTest {
            val h = ApplicationHarness(backgroundScope)
            h.signedIn()
            val vm = playerViewModel(h)
            h.play(PlaybackRequest(Fixtures.auroraDrift))
            runCurrent()
            assertFalse(vm.state.value.canAdjustCinema)
            vm.onIntent(PlayerIntent.WatchInImmersive)
            runCurrent()
            assertTrue(vm.state.value.canAdjustScreen)
            vm.onIntent(PlayerIntent.ToggleCinemaSettings)
            vm.onIntent(PlayerIntent.ScreenResized(6.5f))
            vm.onIntent(PlayerIntent.SetEnvironment(Environment.Dimmed))
            runCurrent()
            assertEquals(6.5f, h.stage.state.value.screen.widthMeters)

            vm.onIntent(PlayerIntent.Back)
            assertFalse(vm.state.value.showCinemaSettings)
            assertTrue(vm.state.value.showControls)

            h.play(PlaybackRequest(Fixtures.neonTide))
            runCurrent()
            val stage = h.stage.state.value
            assertEquals(true, stage.playing?.isImmersive)
            assertEquals(6.5f, stage.screen.widthMeters)
            assertEquals(Environment.Dimmed, stage.environment)

            vm.onIntent(PlayerIntent.ToggleCinemaSettings)
            vm.onIntent(PlayerIntent.ExitImmersive)
            runCurrent()
            assertFalse(vm.state.value.canAdjustCinema)
            assertFalse(vm.state.value.showCinemaSettings)
        }

    @Test
    fun `shown controls hide once playback has run five seconds untouched, with nothing open or held`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = playerViewModel(h)
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        val player = h.players.last
        player.state.value = PlayerState.Buffering
        fun after(seconds: Int): Boolean {
            advanceTimeBy(seconds.seconds)
            runCurrent()
            return vm.state.value.showControls
        }

        assertTrue(after(10))
        player.state.value = PlayerState.Playing
        assertTrue(after(4))
        vm.onIntent(PlayerIntent.SeekBy(10.seconds))
        assertTrue(after(4))
        assertFalse(after(1))

        vm.onIntent(PlayerIntent.ToggleTrackPicker)
        assertTrue(after(10))
        vm.onIntent(PlayerIntent.Back)
        assertFalse(after(5))

        vm.onIntent(PlayerIntent.ToggleControls)
        vm.onIntent(PlayerIntent.Scrub(0.5f))
        assertTrue(after(10))
        vm.onIntent(PlayerIntent.ScrubEnded)
        assertFalse(after(5))

        vm.onIntent(PlayerIntent.WatchInImmersive)
        vm.onIntent(PlayerIntent.ToggleControls)
        runCurrent()
        vm.onIntent(PlayerIntent.ScreenHeld(true))
        assertTrue(after(10))
        vm.onIntent(PlayerIntent.ScreenHeld(false))
        assertTrue(after(4))
        assertFalse(after(1))

        vm.onIntent(PlayerIntent.ToggleControls)
        vm.onIntent(PlayerIntent.HoverControls(true))
        assertTrue(after(10))
        vm.onIntent(PlayerIntent.HoverControls(false))
        assertTrue(after(4))
        assertFalse(after(1))
    }

    @Test
    fun `hovering the seek bar previews the time there without seeking, and a scrub takes over the preview`() =
        runTest {
            val h = ApplicationHarness(backgroundScope)
            h.signedIn()
            val vm = playerViewModel(h)
            h.play(PlaybackRequest(Fixtures.auroraDrift))
            val player = h.players.last
            player.duration.value = 100.minutes.ticks
            runCurrent()

            vm.onIntent(PlayerIntent.HoverSeekBar(0.5f))
            assertEquals("Chapter 3 · 50:00", vm.state.value.previewLabel)
            assertEquals(0.5f, vm.state.value.previewFraction)
            assertEquals(40.minutes.ticks, player.position.value)
            assertEquals("40:00", vm.state.value.positionText)

            vm.onIntent(PlayerIntent.Scrub(0.25f))
            assertEquals("Chapter 2 · 25:00", vm.state.value.previewLabel)
            vm.onIntent(PlayerIntent.ScrubEnded)
            vm.onIntent(PlayerIntent.HoverSeekBar(null))
            assertNull(vm.state.value.previewLabel)
        }

    @Test
    fun `hidden controls stop observing progress while reports and reopening use the live position`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = playerViewModel(h)
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        val player = h.players.last
        runCurrent()
        vm.onIntent(PlayerIntent.ToggleControls)
        runCurrent()
        val hidden = vm.state.value
        assertEquals(0, player.position.subscriptionCount.value)
        repeat(12) {
            player.advance(250.milliseconds)
            player.buffered.value = player.currentPosition + 30.seconds
            advanceTimeBy(250.milliseconds)
        }
        runCurrent()
        assertEquals(hidden, vm.state.value)
        assertEquals(player.currentPosition, h.fake.reports.last().second.position)

        vm.onIntent(PlayerIntent.ToggleControls)
        runCurrent()
        assertEquals(player.currentPosition, vm.state.value.position)
        assertEquals(player.buffered.value, vm.state.value.buffered)
        h.play(PlaybackRequest(Fixtures.neonTide))
        runCurrent()
        assertEquals(0, player.position.subscriptionCount.value)
        assertEquals(h.players.last.currentPosition, vm.state.value.position)
    }

    @Test
    fun `hidden controls keep skip prompts active and reveal a stopped position`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = playerViewModel(h)
        h.play(PlaybackRequest(Fixtures.episodes.first()))
        val player = h.players.last
        runCurrent()
        vm.onIntent(PlayerIntent.ToggleControls)
        runCurrent()
        player.seekTo(45.seconds.ticks)
        runCurrent()
        assertFalse(vm.state.value.showControls)
        assertEquals("Skip intro", vm.state.value.skipSegmentLabel)
        vm.onIntent(PlayerIntent.SkipSegment)
        runCurrent()
        assertEquals(90.seconds.ticks, player.currentPosition)
        assertNull(vm.state.value.skipSegmentLabel)
        player.state.value = PlayerState.Error(PlaybackFailure.Network)
        runCurrent()
        assertTrue(vm.state.value.showControls)
        assertEquals(player.currentPosition, vm.state.value.position)
    }

    @Test
    fun `back with the controls hidden brings them up, and only then closes the player`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = playerViewModel(h)
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        runCurrent()
        vm.onIntent(PlayerIntent.ToggleControls)

        vm.onIntent(PlayerIntent.Back)
        runCurrent()
        assertTrue(vm.state.value.showControls)
        assertTrue(vm.state.value.isPlaying)
        vm.onIntent(PlayerIntent.Back)
        runCurrent()
        assertNull(h.stage.state.value.playing)
    }

    @Test
    fun `a player error brings up the controls with a readable reason, and play retries`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = playerViewModel(h)
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        val player = h.players.last
        runCurrent()
        vm.onIntent(PlayerIntent.ToggleControls)

        player.state.value = PlayerState.Error(PlaybackFailure.Network)
        runCurrent()
        assertTrue(vm.state.value.showControls)
        assertEquals("Lost the connection to the server.", vm.state.value.error)

        vm.onIntent(PlayerIntent.TogglePlayPause)
        runCurrent()
        assertTrue(player.isReleased)
        assertTrue(vm.state.value.isPlaying)
        assertNull(vm.state.value.error)
    }

    @Test
    fun `the play button retries a failed playback and pauses one that is about to play`() = runTest {
        val stage = ApplicationHarness(backgroundScope).stage.state.value
        fun action(state: PlayerState) = PlayerUiState(stage = stage, playerState = state).playAction
        assertEquals(PlayAction.Retry, action(PlayerState.Error(PlaybackFailure.Unplayable)))
        assertEquals(PlayAction.Pause, action(PlayerState.Loading))
        assertEquals(PlayAction.Pause, action(PlayerState.Buffering))
    }

    @Test
    fun `a server stream offers every track of its source and marks the ones it plays`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.fake.supportsDirectPlay = false
        val vm = playerViewModel(h)
        h.play(PlaybackRequest(Fixtures.neonTide, subtitles = SubtitleChoice.Stream(4)))
        h.players.last.listTracks()
        runCurrent()
        assertEquals(listOf("English - EAC3 5.1", "French - AAC"), vm.state.value.audioOptions.map { it.label })
        assertEquals("English (PGS)", vm.state.value.subtitleOptions.single { it.isSelected }.label)
        assertEquals("a0", h.players.last.selectedAudio)
        assertNull(h.players.last.selectedSubtitle, "the server put these subtitles in the picture")
        assertFalse(vm.state.value.canDelaySubtitles)

        vm.onIntent(vm.state.value.audioOptions.last().intent)
        runCurrent()
        assertEquals(2, h.players.last.plan.audioStreamIndex)
        assertEquals("French - AAC", vm.state.value.audioOptions.single { it.isSelected }.label)
        assertEquals("English (PGS)", vm.state.value.subtitleOptions.single { it.isSelected }.label)
    }

    @Test
    fun `direct play offers tracks once the player lists them, marks the ones it plays, and only subtitles it draws can be delayed`() =
        runTest {
            val h = ApplicationHarness(backgroundScope)
            h.signedIn()
            val vm = playerViewModel(h)
            h.play(PlaybackRequest(Fixtures.auroraDrift))
            runCurrent()
            assertTrue(vm.state.value.audioOptions.isEmpty())
            assertTrue(vm.state.value.subtitleOptions.isEmpty(), "no Off to tap before the player has tracks")
            h.players.last.listTracks()
            runCurrent()
            fun selected(options: List<TrackOption>) = options.single { it.isSelected }.label
            assertEquals("English - EAC3 5.1", selected(vm.state.value.audioOptions))
            assertEquals("Off", selected(vm.state.value.subtitleOptions))
            assertFalse(vm.state.value.canDelaySubtitles)

            vm.onIntent(PlayerIntent.SelectSubtitle(3))
            vm.onIntent(PlayerIntent.SelectAudio(2))
            runCurrent()
            assertEquals("French - AAC", selected(vm.state.value.audioOptions))
            assertEquals("English", selected(vm.state.value.subtitleOptions))
            assertTrue(vm.state.value.canDelaySubtitles)

            vm.onIntent(PlayerIntent.SelectSubtitle(null))
            runCurrent()
            assertEquals("Off", selected(vm.state.value.subtitleOptions))
            assertFalse(vm.state.value.canDelaySubtitles)

            h.players.last.listTracks(
                audio = listOf(PlayerTrack("a0", isSupported = false), PlayerTrack("a1", isSupported = true)),
                subtitles = listOf(PlayerTrack("s0", isSupported = false)),
            )
            runCurrent()
            assertEquals("French - AAC", vm.state.value.audioOptions.single().label)
            assertEquals("Off", vm.state.value.subtitleOptions.single().label)
        }

    @Test
    fun `direct play names an untitled stream by its place among the streams the player can play`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val plan = h.play(PlaybackRequest(Fixtures.auroraDrift)).plan
        val pickable =
            PickableStreams(
                audio = listOf(AudioStream(1, "English"), AudioStream(3, null)),
                subtitles =
                    listOf(SubtitleStream(4, language = "eng", displayTitle = null, delivery = SubtitleDelivery.Embed)),
            )
        val state =
            PlayerUiState(
                plan = plan,
                tracks = SessionTracks(pickable = pickable),
                selectedTracks = TrackSelection(3, null),
                stage = h.stage.state.value,
            )
        assertEquals(listOf("English", "Audio 2"), state.audioOptions.map { it.label })
        assertEquals(PlayerIntent.SelectAudio(3), state.audioOptions.single { it.isSelected }.intent)
        assertEquals(listOf("Off", "Subtitle 1"), state.subtitleOptions.map { it.label })
    }

    @Test
    fun `the player shows loading while the next episode starts, and closing doesn't wait for it`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = playerViewModel(h)
        val (e0, e1) = Fixtures.episodes
        h.play(PlaybackRequest(e0))
        runCurrent()
        h.fake.playbackInfoDelay = 2.seconds

        h.players.last.state.value = PlayerState.Ended
        runCurrent()
        advanceTimeBy(10.seconds)
        runCurrent()
        assertTrue(vm.state.value.isBuffering)
        advanceTimeBy(2.seconds)
        runCurrent()
        assertEquals(e1.id, vm.state.value.plan?.item?.id)
        assertTrue(vm.state.value.isPlaying)

        h.players.last.state.value = PlayerState.Ended
        runCurrent()
        vm.onIntent(PlayerIntent.PlayUpNext)
        runCurrent()
        assertTrue(vm.state.value.isBuffering)
        vm.onIntent(PlayerIntent.Stop)
        runCurrent()
        assertNull(h.stage.state.value.playing)
        advanceTimeBy(2.seconds)
        runCurrent()
        assertNull(h.playback.current.value)
    }

    @Test
    fun `an ended episode brings up the controls and counts down to the next, which can be turned down`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = playerViewModel(h)
        h.play(PlaybackRequest(Fixtures.episodes[0]))
        runCurrent()
        vm.onIntent(PlayerIntent.ToggleControls)

        h.players.last.state.value = PlayerState.Ended
        runCurrent()
        assertTrue(vm.state.value.showControls)
        assertEquals("Up next in 10 s", vm.state.value.upNextPrompt)
        assertEquals("S01E02 · Carrier", vm.state.value.upNextTitle)
        advanceTimeBy(3.seconds)
        runCurrent()
        assertEquals("Up next in 7 s", vm.state.value.upNextPrompt)

        vm.onIntent(PlayerIntent.CancelUpNext)
        runCurrent()
        assertNull(vm.state.value.upNext)
        assertNull(h.stage.state.value.playing)
    }

    @Test
    fun `speed and subtitle delay show, and the window's subtitle lift reaches a restarted player`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = playerViewModel(h)
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        runCurrent()
        vm.onIntent(PlayerIntent.SetSpeed(1.5f))
        vm.onIntent(PlayerIntent.ShiftSubtitles((-250).milliseconds))
        vm.onIntent(PlayerIntent.LiftSubtitles(0.25f))
        runCurrent()
        assertEquals(1.5f, vm.state.value.speed)
        assertEquals((-250).milliseconds, vm.state.value.subtitleDelay)

        h.playback.retry().getOrThrow()
        assertEquals(0.25f, h.players.last.subtitleLift)
    }

    @Test
    fun `a playback that ends while its next episode starts leaves no loading, speed or subtitle delay behind`() =
        runTest {
            val h = ApplicationHarness(backgroundScope)
            h.signedIn()
            val vm = playerViewModel(h)
            val (e0) = Fixtures.episodes
            suspend fun endWhileNextStarts(nextFails: Boolean) {
                h.play(PlaybackRequest(e0))
                runCurrent()
                vm.onIntent(PlayerIntent.SetSpeed(1.5f))
                vm.onIntent(PlayerIntent.ShiftSubtitles((-250).milliseconds))
                val playbackInfo = h.fake.playbackInfo
                if (nextFails) h.fake.playbackInfo = { PlaybackInfoResult.Refused(PlaybackRefusal.NoCompatibleStream) }
                h.fake.playbackInfoDelay = 2.seconds
                h.players.last.state.value = PlayerState.Ended
                runCurrent()
                vm.onIntent(PlayerIntent.PlayUpNext)
                runCurrent()
                assertTrue(vm.state.value.isBuffering)
                if (!nextFails) vm.onIntent(PlayerIntent.Stop)
                advanceTimeBy(2.seconds)
                runCurrent()
                h.fake.playbackInfo = playbackInfo
                h.fake.playbackInfoDelay = Duration.ZERO
                assertNull(h.playback.current.value)
                assertEquals(PlayerState.Idle, vm.state.value.playerState)
                assertNull(vm.state.value.plan)

                h.play(PlaybackRequest(Fixtures.auroraDrift))
                runCurrent()
                assertEquals(1f, h.players.last.speed)
                assertEquals(Duration.ZERO, h.players.last.subtitleDelay)
                assertEquals(1f, vm.state.value.speed)
                assertEquals(Duration.ZERO, vm.state.value.subtitleDelay)
                h.playback.stop()
            }

            endWhileNextStarts(nextFails = true)
            endWhileNextStarts(nextFails = false)
        }

    @Test
    fun `the subtitle delay and screen width read with a dot whatever the device's locale`() = runTest {
        inCommaLocale {
            val state =
                PlayerUiState(
                    stage = ApplicationHarness(backgroundScope).stage.state.value,
                    subtitleDelay = 250.milliseconds,
                )
            assertEquals("+0.25 s", state.subtitleDelayText)
            assertEquals("4.0 m", state.screenWidthText)
        }
    }

    @Test
    fun `a seek while a server track change loads survives success or refusal`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.fake.supportsDirectPlay = false
        val vm = playerViewModel(h)
        h.play(PlaybackRequest(Fixtures.neonTide, startAt = 10.minutes.ticks))
        runCurrent()
        h.fake.playbackInfoDelay = 1.seconds
        vm.onIntent(PlayerIntent.SelectAudio(2))
        runCurrent()
        vm.onIntent(PlayerIntent.SeekBy(20.minutes))
        advanceTimeBy(1.seconds)
        runCurrent()

        assertEquals(2, h.players.last.plan.audioStreamIndex)
        assertEquals(30.minutes.ticks, h.players.last.currentPosition)

        h.fake.playbackInfo = { PlaybackInfoResult.Refused(PlaybackRefusal.NoCompatibleStream) }
        vm.onIntent(PlayerIntent.SelectAudio(1))
        runCurrent()
        vm.onIntent(PlayerIntent.SeekBy((-5).minutes))
        advanceTimeBy(1.seconds)
        runCurrent()

        assertNotNull(vm.state.value.error)
        assertEquals(2, h.players.last.plan.audioStreamIndex)
        assertEquals(25.minutes.ticks, h.players.last.currentPosition)
    }

    @Test
    fun `a failed track change shows why until a change works`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.fake.supportsDirectPlay = false
        val vm = playerViewModel(h)
        h.play(PlaybackRequest(Fixtures.neonTide))
        runCurrent()

        h.fake.isOffline = true
        vm.onIntent(PlayerIntent.SelectAudio(2))
        runCurrent()
        assertEquals(OFFLINE_MESSAGE, vm.state.value.error)

        h.fake.isOffline = false
        vm.onIntent(PlayerIntent.SelectAudio(2))
        runCurrent()
        assertNull(vm.state.value.error)
    }

    @Test
    fun `resuming a headset pause from the controls ends it, so the next episode plays once the viewer is back`() =
        runTest {
            val h = ApplicationHarness(backgroundScope)
            h.signedIn()
            val vm = playerViewModel(h)
            h.play(PlaybackRequest(Fixtures.episodes[0]))
            runCurrent()
            h.presence.headsetWorn(false)
            runCurrent()
            assertIs<PlayerState.Paused>(h.players.last.state.value)
            vm.onIntent(PlayerIntent.TogglePlayPause)
            runCurrent()
            assertIs<PlayerState.Playing>(h.players.last.state.value)
            h.presence.headsetWorn(true)
            runCurrent()

            h.players.last.state.value = PlayerState.Ended
            runCurrent()
            advanceTimeBy(10.seconds)
            runCurrent()
            assertEquals(Fixtures.episodes[1].id, h.players.last.plan.item.id)
            assertIs<PlayerState.Playing>(h.players.last.state.value)
        }
}
