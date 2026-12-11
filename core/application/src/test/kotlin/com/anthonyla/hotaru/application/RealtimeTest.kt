package com.anthonyla.hotaru.application

import com.anthonyla.hotaru.application.playback.PlaybackRequest
import com.anthonyla.hotaru.application.playback.TrackSelection
import com.anthonyla.hotaru.application.ports.PlayerState
import com.anthonyla.hotaru.application.ports.PlaystateCommand
import com.anthonyla.hotaru.application.ports.ServerEvent
import com.anthonyla.hotaru.application.ports.VolumeCommand
import com.anthonyla.hotaru.application.realtime.RealtimeNotice
import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.SubtitleChoice
import com.anthonyla.hotaru.domain.Ticks
import com.anthonyla.hotaru.domain.ticks
import com.anthonyla.hotaru.domain.UserData
import com.anthonyla.hotaru.testing.ApplicationHarness
import com.anthonyla.hotaru.testing.Fixtures
import com.anthonyla.hotaru.testing.getOrThrow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class RealtimeTest {

    private fun ApplicationHarness.playing() = assertNotNull(playback.current.value).plan.item.id

    @Test
    fun `a user data change reaches screens and drops the cached item`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        runCurrent()
        val aurora = Fixtures.auroraDrift
        h.getItem(aurora.id).getOrThrow()
        var published: Pair<ItemId, UserData>? = null
        launch { published = h.userDataEvents.changes.first() }
        runCurrent()

        h.fake.events.emit(ServerEvent.UserDataChanged(mapOf(aurora.id to UserData(isFavorite = true))))
        runCurrent()

        assertEquals(aurora.id to UserData(isFavorite = true), published)
        assertNull(h.cache.get(server.id, h.active.account.userId, aurora.id))
    }

    @Test
    fun `a reconnect drops the cached items, whose change events may have been missed`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        runCurrent()
        h.getItem(Fixtures.auroraDrift.id).getOrThrow()

        h.fake.events.emit(ServerEvent.Connection(isConnected = true))
        runCurrent()

        assertNull(h.cache.get(server.id, h.active.account.userId, Fixtures.auroraDrift.id))
    }

    @Test
    fun `a library change drops the cached items and tells the user`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        runCurrent()
        h.getItem(Fixtures.season1.id).getOrThrow()
        var notice: RealtimeNotice? = null
        launch { notice = h.realtime.notices.first() }
        runCurrent()

        h.fake.events.emit(ServerEvent.LibraryChanged(setOf(Fixtures.season1.id)))
        runCurrent()

        assertEquals(RealtimeNotice.LibraryChanged, notice)
        assertNull(h.cache.get(server.id, h.active.account.userId, Fixtures.season1.id))
    }

    @Test
    fun `messages and a server restart reach the user`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val notices = mutableListOf<RealtimeNotice>()
        backgroundScope.launch { h.realtime.notices.toList(notices) }
        runCurrent()

        h.fake.events.emit(ServerEvent.DisplayMessage("Admin", "Restarting soon"))
        h.fake.events.emit(ServerEvent.ServerStopping)
        runCurrent()

        assertEquals(listOf(RealtimeNotice.Message("Admin", "Restarting soon"), RealtimeNotice.ServerRestarting), notices)
    }

    @Test
    fun `the connection follows the socket, counts each reconnect, and drops with the session`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        var reconnects = 0
        backgroundScope.launch { h.realtime.reconnects.collect { reconnects++ } }
        runCurrent()
        suspend fun socket(up: Boolean) { h.fake.events.emit(ServerEvent.Connection(up)); runCurrent() }

        socket(up = true)
        assertTrue(h.realtime.isConnected.value)
        socket(up = false)
        assertFalse(h.realtime.isConnected.value)
        socket(up = true)
        socket(up = true)
        assertEquals(1, reconnects)

        h.signOut(forgetAccount = false)
        runCurrent()
        assertFalse(h.realtime.isConnected.value)
        h.signIn(server, "Quest", "quest").getOrThrow()
        runCurrent()
        socket(up = true)
        assertEquals(1, reconnects, "a session's first connect is no reconnect")
    }

    @Test
    fun `a network failure is retried a few times while the socket is up, and not at all while it is down`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        var attempts = 0
        val offline: suspend () -> Outcome<Unit> = { attempts++; AppError.Network("down").failure() }

        h.realtime.retryWhileConnected(offline)
        assertEquals(1, attempts)

        h.fake.events.emit(ServerEvent.Connection(isConnected = true))
        runCurrent()
        attempts = 0
        h.realtime.retryWhileConnected(offline)
        assertEquals(4, attempts)

        attempts = 0
        h.realtime.retryWhileConnected { attempts++; AppError.NotFound.failure() }
        assertEquals(1, attempts)
    }

    @Test
    fun `a stuck notice collector neither holds up server events nor misses the newest`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        runCurrent()
        h.getItem(Fixtures.season1.id).getOrThrow()
        val gate = CompletableDeferred<Unit>()
        val notices = mutableListOf<RealtimeNotice>()
        backgroundScope.launch { h.realtime.notices.collect { gate.await(); notices += it } }
        runCurrent()

        repeat(20) { h.fake.events.emit(ServerEvent.DisplayMessage(null, "Message $it")) }
        h.fake.events.emit(ServerEvent.LibraryChanged(setOf(Fixtures.season1.id)))
        runCurrent()
        assertNull(h.cache.get(server.id, h.active.account.userId, Fixtures.season1.id))

        gate.complete(Unit)
        runCurrent()
        assertEquals(RealtimeNotice.LibraryChanged, notices.last())
    }

    @Test
    fun `a remote play starts at the index of the ids sent, clamped to them`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        val (e0, e1) = Fixtures.episodes
        suspend fun play(ids: List<ItemId>, startIndex: Int?) {
            h.fake.events.emit(ServerEvent.Play(ids, null, startIndex, null, SubtitleChoice.Default))
            runCurrent()
        }

        play(listOf(e0.id, e1.id), 1)
        assertEquals(e1.id, h.playing())
        play(listOf(e0.id, e1.id), -1)
        assertEquals(e0.id, h.playing())
        play(listOf(e0.id, e1.id), 5)
        assertEquals(e1.id, h.playing())
        play(listOf(ItemId("gone"), e0.id, e1.id), 1)
        assertEquals(e0.id, h.playing(), "an id that doesn't resolve still counts")
    }

    @Test
    fun `a remote play that starts on an unknown item plays nothing and says so`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        var notice: RealtimeNotice? = null
        launch { notice = h.realtime.notices.first() }
        runCurrent()

        h.fake.events.emit(ServerEvent.Play(listOf(ItemId("gone"), Fixtures.auroraDrift.id), null, 0, null, SubtitleChoice.Default))
        runCurrent()

        assertNull(h.playback.current.value)
        assertEquals(RealtimeNotice.PlayFailed(AppError.NotFound), notice)
    }

    @Test
    fun `a remote play of a season looks its episodes up together, and a failed lookup says why`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val notices = mutableListOf<RealtimeNotice>()
        backgroundScope.launch { h.realtime.notices.toList(notices) }
        runCurrent()
        val ids = Fixtures.episodes.map { it.id }
        h.fake.itemDelay = 1.seconds

        h.fake.events.emit(ServerEvent.Play(ids, null, 0, null, SubtitleChoice.Default))
        advanceTimeBy(1.seconds); runCurrent()
        assertEquals(ids.first(), h.playing())

        h.fake.isOffline = true
        h.fake.events.emit(ServerEvent.Play(ids, null, 1, null, SubtitleChoice.Default))
        advanceTimeBy(1.seconds); runCurrent()
        assertEquals(ids.first(), h.playing())
        assertEquals(listOf<RealtimeNotice>(RealtimeNotice.PlayFailed(AppError.Network("fake offline"))), notices)
    }

    @Test
    fun `remote pause, unpause and play-pause drive the player`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        h.playback.play(PlaybackRequest(Fixtures.auroraDrift)).getOrThrow()
        val player = h.players.last
        suspend fun send(command: PlaystateCommand) { h.fake.events.emit(ServerEvent.Playstate(command, null)); runCurrent() }

        send(PlaystateCommand.Pause)
        assertEquals(PlayerState.Paused, player.state.value)
        send(PlaystateCommand.Unpause)
        assertEquals(PlayerState.Playing, player.state.value)
        send(PlaystateCommand.PlayPause)
        assertEquals(PlayerState.Paused, player.state.value)
        send(PlaystateCommand.PlayPause)
        assertEquals(PlayerState.Playing, player.state.value)
    }

    @Test
    fun `remote seeks move the player, never before the start`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        h.playback.play(PlaybackRequest(Fixtures.auroraDrift)).getOrThrow()
        val player = h.players.last
        suspend fun send(command: PlaystateCommand, seekTo: Ticks? = null) { h.fake.events.emit(ServerEvent.Playstate(command, seekTo)); runCurrent() }

        send(PlaystateCommand.Seek, 5.seconds.ticks)
        assertEquals(5.seconds.ticks, player.position.value)
        send(PlaystateCommand.FastForward)
        assertEquals(35.seconds.ticks, player.position.value)
        send(PlaystateCommand.Rewind)
        assertEquals(25.seconds.ticks, player.position.value)
        send(PlaystateCommand.Seek, 5.seconds.ticks)
        send(PlaystateCommand.Rewind)
        assertEquals(Ticks.ZERO, player.position.value)
        send(PlaystateCommand.Seek, 5.seconds.ticks)
        send(PlaystateCommand.PreviousTrack)
        assertEquals(Ticks.ZERO, player.position.value)
    }

    @Test
    fun `a remote stop ends playback`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        h.playback.play(PlaybackRequest(Fixtures.auroraDrift)).getOrThrow()

        h.fake.events.emit(ServerEvent.Playstate(PlaystateCommand.Stop, null))
        runCurrent()

        assertTrue(h.players.last.isReleased)
        assertNull(h.playback.current.value)
    }

    @Test
    fun `a remote stop while the next episode loads stops it`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        h.playback.play(PlaybackRequest(Fixtures.episodes[0])).getOrThrow()
        val ended = h.players.last
        h.fake.playbackInfoDelay = 1.seconds
        ended.state.value = PlayerState.Ended
        runCurrent()
        advanceTimeBy(10.seconds); runCurrent()
        assertTrue(h.playback.isStartingNext.value)

        h.fake.events.emit(ServerEvent.Playstate(PlaystateCommand.Stop, null))
        advanceTimeBy(1.seconds); runCurrent()

        assertSame(ended, h.players.last)
        assertNull(h.playback.current.value)
        assertNull(h.stage.state.value.playing)
    }

    @Test
    fun `a remote next track plays the next episode even with autoplay off`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        h.settings.update { it.copy(isAutoplayEnabled = false) }
        h.playback.play(PlaybackRequest(Fixtures.episodes[1])).getOrThrow()

        h.fake.events.emit(ServerEvent.Playstate(PlaystateCommand.NextTrack, null))
        runCurrent()

        assertEquals(Fixtures.episodes[2].id, h.playing())
    }

    @Test
    fun `a stop, remote or not, while a remote next track loads stops it`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        suspend fun nextThenStop(stop: suspend () -> Unit) {
            h.fake.playbackInfoDelay = Duration.ZERO
            h.playback.play(PlaybackRequest(Fixtures.episodes[0])).getOrThrow()
            val playing = h.players.last
            h.fake.playbackInfoDelay = 1.seconds
            h.fake.events.emit(ServerEvent.Playstate(PlaystateCommand.NextTrack, null))
            runCurrent()
            assertTrue(h.playback.isStartingNext.value)

            stop()
            advanceTimeBy(1.seconds); runCurrent()
            assertSame(playing, h.players.last)
            assertNull(h.playback.current.value)
            assertNull(h.stage.state.value.playing)
        }

        nextThenStop { h.fake.events.emit(ServerEvent.Playstate(PlaystateCommand.Stop, null)); runCurrent() }
        nextThenStop { h.playback.stop() }
    }

    @Test
    fun `a remote pause while a remote next track loads starts the next episode paused`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        h.playback.play(PlaybackRequest(Fixtures.episodes[0])).getOrThrow()
        h.fake.playbackInfoDelay = 1.seconds
        h.fake.events.emit(ServerEvent.Playstate(PlaystateCommand.NextTrack, null))
        runCurrent()

        h.fake.events.emit(ServerEvent.Playstate(PlaystateCommand.Pause, null))
        advanceTimeBy(1.seconds); runCurrent()
        assertEquals(Fixtures.episodes[1].id, h.playing())
        assertIs<PlayerState.Loading>(h.players.last.state.value, "never told to play")
    }

    @Test
    fun `a remote next track that can't look up the next episode keeps playing`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        h.playback.play(PlaybackRequest(Fixtures.episodes[1])).getOrThrow()
        val player = h.players.last
        var failed: AppError? = null
        backgroundScope.launch { failed = h.playback.nextFailed.first() }
        runCurrent()

        h.fake.isOffline = true
        h.fake.events.emit(ServerEvent.Playstate(PlaystateCommand.NextTrack, null))
        runCurrent()

        assertEquals(Fixtures.episodes[1].id, h.playing())
        assertFalse(player.isReleased)
        assertNull(failed)
    }

    @Test
    fun `a remote track change selects the stream`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        val session = h.playback.play(PlaybackRequest(Fixtures.auroraDrift)).getOrThrow()
        h.players.last.listTracks(); runCurrent()

        h.fake.events.emit(ServerEvent.SelectAudio(2))
        h.fake.events.emit(ServerEvent.SelectSubtitle(3))
        runCurrent()

        assertEquals(TrackSelection(2, 3), session.selection.value)
    }

    @Test
    fun `a remote track change to a stream the player can't switch to changes nothing, and the reports keep the selection`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        h.playback.play(PlaybackRequest(Fixtures.auroraDrift, subtitles = SubtitleChoice.Stream(3))).getOrThrow()
        val player = h.players.last
        player.listTracks(); runCurrent()

        h.fake.events.emit(ServerEvent.SelectAudio(9))
        h.fake.events.emit(ServerEvent.SelectSubtitle(9))
        runCurrent()
        assertEquals("a0", player.selectedAudio)
        assertEquals("s1", player.selectedSubtitle)
        advanceTimeBy(3.seconds); runCurrent()
        val report = h.fake.reports.last().second
        assertEquals(1, report.audioStreamIndex)
        assertEquals(3, report.subtitleStreamIndex)

        h.fake.supportsDirectPlay = false
        h.playback.play(PlaybackRequest(Fixtures.neonTide)).getOrThrow()
        val stream = h.players.last
        h.fake.events.emit(ServerEvent.SelectAudio(9))
        runCurrent()
        assertSame(stream, h.players.last, "a server stream doesn't restart for a stream its source lacks")
    }

    @Test
    fun `a remote volume or mute sets the player, and the reports carry it`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        h.playback.play(PlaybackRequest(Fixtures.auroraDrift)).getOrThrow()
        h.fake.events.emit(ServerEvent.SetVolume(40))
        advanceTimeBy(3.seconds); runCurrent()
        assertEquals(40, h.fake.reports.last().second.volume)

        h.fake.events.emit(ServerEvent.Volume(VolumeCommand.Mute))
        advanceTimeBy(3.seconds); runCurrent()
        assertEquals(0f, h.players.last.volume)
        assertTrue(h.fake.reports.last().second.isMuted)
    }

    @Test
    fun `an item that another replaces reports its own volume as it stops`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        val first = Fixtures.episodes[0]
        h.playback.play(PlaybackRequest(first)).getOrThrow()
        h.fake.events.emit(ServerEvent.SetVolume(40))
        runCurrent()

        h.playback.play(PlaybackRequest(Fixtures.auroraDrift)).getOrThrow()
        runCurrent()
        val stopped = h.fake.reports.single { it.first == "stopped" }.second
        assertEquals(first.id, stopped.itemId)
        assertEquals(40, stopped.volume)
    }

    @Test
    fun `capabilities are posted on every connect, and retried while the socket stays up`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        suspend fun socket(up: Boolean) { h.fake.events.emit(ServerEvent.Connection(up)); runCurrent() }

        socket(up = true)
        assertEquals(1, h.fake.capabilityPosts)
        socket(up = false)
        socket(up = true)
        assertEquals(2, h.fake.capabilityPosts)

        h.fake.isOffline = true
        socket(up = false)
        socket(up = true)
        h.fake.isOffline = false
        advanceTimeBy(1.seconds); runCurrent()
        assertEquals(3, h.fake.capabilityPosts)
    }

    @Test
    fun `a rejected capability post ends the session`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        val account = h.active.account
        h.signOut(forgetAccount = false)
        h.fake.validTokens.clear()

        h.sessions.restore(server, account).getOrThrow()
        runCurrent()
        h.fake.events.emit(ServerEvent.Connection(isConnected = true))
        runCurrent()

        assertNull(h.sessions.active.value)
        assertTrue(h.secure.map.isEmpty())
    }
}
