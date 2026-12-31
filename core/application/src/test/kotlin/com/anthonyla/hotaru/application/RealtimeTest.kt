package com.anthonyla.hotaru.application

import com.anthonyla.hotaru.application.playback.PlayFailure
import com.anthonyla.hotaru.application.playback.PlaybackRequest
import com.anthonyla.hotaru.application.playback.StartCause
import com.anthonyla.hotaru.application.playback.TrackSelection
import com.anthonyla.hotaru.application.ports.PlayerState
import com.anthonyla.hotaru.application.ports.PlaystateCommand
import com.anthonyla.hotaru.application.ports.ServerEvent
import com.anthonyla.hotaru.application.ports.VolumeCommand
import com.anthonyla.hotaru.application.realtime.RealtimeNotice
import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.SubtitleChoice
import com.anthonyla.hotaru.domain.Ticks
import com.anthonyla.hotaru.domain.UserData
import com.anthonyla.hotaru.domain.ticks
import com.anthonyla.hotaru.testing.ApplicationHarness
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
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class RealtimeTest {

    private fun ApplicationHarness.playing() = assertNotNull(playback.current.value).plan.item.id

    private suspend fun ApplicationHarness.cacheDetail(id: ItemId) {
        loadItemDetail(id).getOrThrow()
        assertNotNull(cache.get(active.server.id, active.account.userId, id))
    }

    @Test
    fun `a user data change reaches screens and drops the cached item`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        runCurrent()
        val aurora = Fixtures.auroraDrift
        h.cacheDetail(aurora.id)
        var published: Map<ItemId, UserData>? = null
        launch { published = h.userDataEvents.changes.first() }
        runCurrent()

        h.fake.events.emit(ServerEvent.UserDataChanged(mapOf(aurora.id to UserData(isFavorite = true))))
        runCurrent()

        assertEquals(mapOf(aurora.id to UserData(isFavorite = true)), published)
        assertNull(h.cache.get(server.id, h.active.account.userId, aurora.id))
    }

    @Test
    fun `a reconnect drops the cached items, whose change events may have been missed`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        runCurrent()
        h.cacheDetail(Fixtures.auroraDrift.id)

        h.fake.events.emit(ServerEvent.Connection(isConnected = true))
        runCurrent()

        assertNull(h.cache.get(server.id, h.active.account.userId, Fixtures.auroraDrift.id))
    }

    @Test
    fun `a burst refreshes immediately and once more with the latest library`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        runCurrent()
        var fetches = 0
        h.fake.views = {
            fetches++
            Fixtures.views
        }
        h.fake.events.emit(ServerEvent.LibraryChanged(emptySet()))
        runCurrent()
        assertEquals(1, fetches)
        h.cacheDetail(Fixtures.season1.id)
        repeat(99) {
            h.fake.events.emit(ServerEvent.LibraryChanged(setOf(Fixtures.season1.id)))
            advanceTimeBy(5)
        }
        assertNull(h.cache.get(server.id, h.active.account.userId, Fixtures.season1.id))
        assertEquals(1, fetches)
        advanceTimeBy(2000)
        assertEquals(2, fetches)
    }

    @Test
    fun `a library change drops the cached items and notifies subscribers`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        runCurrent()
        h.cacheDetail(Fixtures.season1.id)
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

        assertEquals(
            listOf(RealtimeNotice.Message("Admin", "Restarting soon"), RealtimeNotice.ServerRestarting),
            notices,
        )
    }

    @Test
    fun `a stuck notice collector neither holds up server events nor misses the newest`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        runCurrent()
        h.cacheDetail(Fixtures.season1.id)
        val gate = CompletableDeferred<Unit>()
        val notices = mutableListOf<RealtimeNotice>()
        backgroundScope.launch {
            h.realtime.notices.collect {
                gate.await()
                notices += it
            }
        }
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
    fun `a cast advances past repeated items from the requested occurrence`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        val a = Fixtures.auroraDrift.id
        val b = Fixtures.neonTide.id
        val c = Fixtures.glassOrbit3D.id
        val ids = listOf(a, b, a, c)
        for (start in listOf(0, 2)) {
            h.fake.events.emit(ServerEvent.Play(ids, null, start, null, SubtitleChoice.Default))
            runCurrent()
            assertEquals(a, h.playing())
            for (expected in ids.drop(start + 1)) {
                h.fake.events.emit(ServerEvent.Playstate(PlaystateCommand.NextTrack, null))
                runCurrent()
                assertEquals(expected, h.playing())
            }
        }
    }

    @Test
    fun `a long cast resolves one page at a time and retries missing pages without losing its place`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        val a = Fixtures.auroraDrift.id
        val b = Fixtures.neonTide.id
        val ids = listOf(a) + List(40) { ItemId("gone-$it") } + listOf(b, b) + List(200) { a }
        h.fake.events.emit(ServerEvent.Play(ids, null, 0, null, SubtitleChoice.Default))
        runCurrent()
        assertEquals(a, h.playing())
        assertEquals(listOf(ids.take(20)), h.fake.itemBatches)

        h.fake.isOffline = true
        h.playback.next()
        runCurrent()
        assertEquals(a, h.playing())
        h.fake.isOffline = false
        h.playback.next()
        runCurrent()
        assertEquals(b, h.playing())
        assertEquals(ids.take(60).chunked(20), h.fake.itemBatches)
        h.playback.next()
        runCurrent()
        assertEquals(b, h.playing())
        assertEquals(3, h.fake.itemBatches.size)

        h.play(PlaybackRequest(Fixtures.glassOrbit3D))
        h.playback.next()
        runCurrent()
        assertEquals(Fixtures.glassOrbit3D.id, h.playing())
        assertEquals(3, h.fake.itemBatches.size)
    }

    @Test
    fun `a failed replacement or next request leaves the original cast queue intact`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        val first = Fixtures.auroraDrift
        val next = Fixtures.neonTide
        h.fake.events.emit(ServerEvent.Play(listOf(first.id, next.id), null, 0, null, SubtitleChoice.Default))
        runCurrent()

        h.fake.isOffline = true
        h.playback.play(PlaybackRequest(Fixtures.glassOrbit3D))
        runCurrent()
        h.playback.next()
        runCurrent()
        assertEquals(first.id, h.playing())
        assertFalse(h.players.last.isReleased)

        h.fake.isOffline = false
        h.playback.next()
        runCurrent()
        assertEquals(next.id, h.playing())
    }

    @Test
    fun `a remote play that starts on an unknown item plays nothing and says so`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        var failure: PlayFailure? = null
        launch { failure = h.playback.failures.first() }
        runCurrent()

        h.fake.events.emit(
            ServerEvent.Play(listOf(ItemId("gone"), Fixtures.auroraDrift.id), null, 0, null, SubtitleChoice.Default)
        )
        runCurrent()

        assertNull(h.playback.current.value)
        assertEquals(PlayFailure(StartCause.Remote, AppError.NotFound), failure)
    }

    @Test
    fun `a remote play of a season looks its episodes up together, and a failed lookup says why`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val failures = mutableListOf<PlayFailure>()
        backgroundScope.launch { h.playback.failures.toList(failures) }
        runCurrent()
        val ids = Fixtures.episodes.map { it.id }
        h.fake.itemDelay = 1.seconds

        h.fake.events.emit(ServerEvent.Play(ids, null, 0, null, SubtitleChoice.Default))
        advanceTimeBy(1.seconds)
        runCurrent()
        assertEquals(ids.first(), h.playing())

        h.fake.isOffline = true
        h.fake.events.emit(ServerEvent.Play(ids, null, 1, null, SubtitleChoice.Default))
        advanceTimeBy(1.seconds)
        runCurrent()
        assertEquals(ids.first(), h.playing())
        assertEquals(listOf(PlayFailure(StartCause.Remote, AppError.Network("fake offline"))), failures)
    }

    @Test
    fun `remote pause, unpause and play-pause drive the player`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        val player = h.players.last
        suspend fun send(command: PlaystateCommand) {
            h.fake.events.emit(ServerEvent.Playstate(command, null))
            runCurrent()
        }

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
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        val player = h.players.last
        suspend fun send(command: PlaystateCommand, seekTo: Ticks? = null) {
            h.fake.events.emit(ServerEvent.Playstate(command, seekTo))
            runCurrent()
        }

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
        h.play(PlaybackRequest(Fixtures.auroraDrift))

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
        h.play(PlaybackRequest(Fixtures.episodes[0]))
        val ended = h.players.last
        h.fake.playbackInfoDelay = 1.seconds
        ended.state.value = PlayerState.Ended
        runCurrent()
        advanceTimeBy(10.seconds)
        runCurrent()
        assertEquals(StartCause.Next, h.playback.starting.value?.cause)

        h.fake.events.emit(ServerEvent.Playstate(PlaystateCommand.Stop, null))
        advanceTimeBy(1.seconds)
        runCurrent()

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
        h.play(PlaybackRequest(Fixtures.episodes[1]))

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
            h.play(PlaybackRequest(Fixtures.episodes[0]))
            val playing = h.players.last
            h.fake.playbackInfoDelay = 1.seconds
            h.fake.events.emit(ServerEvent.Playstate(PlaystateCommand.NextTrack, null))
            runCurrent()
            assertEquals(StartCause.Next, h.playback.starting.value?.cause)

            stop()
            advanceTimeBy(1.seconds)
            runCurrent()
            assertSame(playing, h.players.last)
            assertNull(h.playback.current.value)
            assertNull(h.stage.state.value.playing)
        }

        nextThenStop {
            h.fake.events.emit(ServerEvent.Playstate(PlaystateCommand.Stop, null))
            runCurrent()
        }
        nextThenStop { h.playback.stop() }
    }

    @Test
    fun `a remote pause while a remote next track loads starts the next episode paused`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        h.play(PlaybackRequest(Fixtures.episodes[0]))
        h.fake.playbackInfoDelay = 1.seconds
        h.fake.events.emit(ServerEvent.Playstate(PlaystateCommand.NextTrack, null))
        runCurrent()

        h.fake.events.emit(ServerEvent.Playstate(PlaystateCommand.Pause, null))
        advanceTimeBy(1.seconds)
        runCurrent()
        assertEquals(Fixtures.episodes[1].id, h.playing())
        assertIs<PlayerState.Loading>(h.players.last.state.value, "never told to play")
    }

    @Test
    fun `a remote next track that can't look up the next episode keeps playing`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        h.play(PlaybackRequest(Fixtures.episodes[1]))
        val player = h.players.last
        var failed: PlayFailure? = null
        backgroundScope.launch { failed = h.playback.failures.first() }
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
        val session = h.play(PlaybackRequest(Fixtures.auroraDrift))
        h.players.last.listTracks()
        runCurrent()

        h.fake.events.emit(ServerEvent.SelectAudio(2))
        h.fake.events.emit(ServerEvent.SelectSubtitle(3))
        runCurrent()

        assertEquals(TrackSelection(2, 3), session.selection.value)
    }

    @Test
    fun `a remote track change to a stream the player can't switch to changes nothing, and the reports keep the selection`() =
        runTest {
            val h = ApplicationHarness(backgroundScope)
            h.signedIn()
            runCurrent()
            h.play(PlaybackRequest(Fixtures.auroraDrift, subtitles = SubtitleChoice.Stream(3)))
            val player = h.players.last
            player.listTracks()
            runCurrent()

            h.fake.events.emit(ServerEvent.SelectAudio(9))
            h.fake.events.emit(ServerEvent.SelectSubtitle(9))
            runCurrent()
            assertEquals("a0", player.selectedAudio)
            assertEquals("s1", player.selectedSubtitle)
            advanceTimeBy(3.seconds)
            runCurrent()
            val report = h.fake.reports.last().second
            assertEquals(1, report.audioStreamIndex)
            assertEquals(3, report.subtitleStreamIndex)

            h.fake.supportsDirectPlay = false
            h.play(PlaybackRequest(Fixtures.neonTide))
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
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        h.fake.events.emit(ServerEvent.SetVolume(40))
        advanceTimeBy(3.seconds)
        runCurrent()
        assertEquals(40, h.fake.reports.last().second.volume)

        h.fake.events.emit(ServerEvent.Volume(VolumeCommand.Mute))
        advanceTimeBy(3.seconds)
        runCurrent()
        assertEquals(0f, h.players.last.volume)
        assertTrue(h.fake.reports.last().second.isMuted)
    }

    @Test
    fun `an item that another replaces reports its own volume as it stops`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        val first = Fixtures.episodes[0]
        h.play(PlaybackRequest(first))
        h.fake.events.emit(ServerEvent.SetVolume(40))
        runCurrent()

        h.play(PlaybackRequest(Fixtures.auroraDrift))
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
        suspend fun socket(up: Boolean) {
            h.fake.events.emit(ServerEvent.Connection(up))
            runCurrent()
        }

        socket(up = true)
        assertEquals(1, h.fake.capabilityPosts)
        socket(up = false)
        socket(up = true)
        assertEquals(2, h.fake.capabilityPosts)

        h.fake.isOffline = true
        socket(up = false)
        socket(up = true)
        h.fake.isOffline = false
        advanceTimeBy(1.seconds)
        runCurrent()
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
