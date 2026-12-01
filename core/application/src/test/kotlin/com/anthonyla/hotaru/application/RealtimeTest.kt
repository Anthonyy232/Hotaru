package com.anthonyla.hotaru.application

import com.anthonyla.hotaru.application.auth.SignOut
import com.anthonyla.hotaru.application.playback.PlaybackRequest
import com.anthonyla.hotaru.application.ports.PlayerState
import com.anthonyla.hotaru.application.ports.PlaystateCommand
import com.anthonyla.hotaru.application.ports.ServerEvent
import com.anthonyla.hotaru.application.ports.VolumeCommand
import com.anthonyla.hotaru.application.realtime.RealtimeNotice
import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.SubtitleChoice
import com.anthonyla.hotaru.domain.UserData
import com.anthonyla.hotaru.testing.ApplicationHarness
import com.anthonyla.hotaru.testing.Fixtures
import com.anthonyla.hotaru.testing.getOrThrow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class RealtimeTest {

    @Test
    fun `server events invalidate the cache, fan out user data and drive playback`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        runCurrent()

        val aurora = Fixtures.auroraDrift
        h.itemDetail(aurora.id).getOrThrow()
        var published: Pair<ItemId, UserData>? = null
        launch { published = h.userDataEvents.changes.first() }
        runCurrent()
        h.fake.events.emit(ServerEvent.UserDataChanged(mapOf(aurora.id to UserData(isFavorite = true))))
        runCurrent()
        assertTrue(assertNotNull(published).second.isFavorite)
        assertNull(h.cache.get(server.id, h.active.account.userId, aurora.id))

        h.itemDetail(Fixtures.season1.id).getOrThrow()
        var notice: RealtimeNotice? = null
        launch { notice = h.realtime.notices.first() }
        runCurrent()
        h.fake.events.emit(ServerEvent.LibraryChanged(setOf(Fixtures.season1.id)))
        runCurrent()
        assertIs<RealtimeNotice.LibraryChanged>(notice)
        assertNull(h.cache.get(server.id, h.active.account.userId, Fixtures.season1.id))

        val (e0, e1) = Fixtures.episodes
        h.fake.events.emit(ServerEvent.Play(listOf(e0.id, e1.id), null, 1, null, SubtitleChoice.Default))
        runCurrent()
        val session = assertNotNull(h.playback.current.value)
        assertEquals(e1.id, session.plan.item.id)

        h.fake.events.emit(ServerEvent.Playstate(PlaystateCommand.Pause, null))
        runCurrent()
        assertIs<PlayerState.Paused>(h.players.last.state.value)
        h.players.last.listTracks(); runCurrent()
        h.fake.events.emit(ServerEvent.SelectSubtitle(3))
        runCurrent()
        assertEquals(3, session.selection.value?.subtitle)
        h.fake.events.emit(ServerEvent.SetVolume(40))
        runCurrent()
        assertEquals(0.4f, h.players.last.volume)

        h.settings.update { it.copy(autoplayNext = false) }
        h.fake.events.emit(ServerEvent.Playstate(PlaystateCommand.NextTrack, null))
        runCurrent()
        assertEquals(Fixtures.episodes[2].id, assertNotNull(h.playback.current.value).plan.item.id)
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
        assertEquals("a1", player.selectedAudio)
        assertEquals("s3", player.selectedSubtitle)
        advanceTimeBy(3.seconds); runCurrent()
        val report = h.fake.reports.last().second
        assertEquals(1, report.audioStreamIndex)
        assertEquals(3, report.subtitleStreamIndex)

        h.fake.directPlay = false
        h.playback.play(PlaybackRequest(Fixtures.neonTide)).getOrThrow()
        val stream = h.players.last
        h.fake.events.emit(ServerEvent.SelectAudio(9))
        runCurrent()
        assertSame(stream, h.players.last, "a server stream doesn't restart for a stream its source lacks")
    }

    @Test
    fun `a remote volume or mute lasts through the next episode and a retry, and the reports carry it`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        val (e0, e1) = Fixtures.episodes
        h.playback.play(PlaybackRequest(e0)).getOrThrow()
        h.fake.events.emit(ServerEvent.SetVolume(40))
        runCurrent()

        h.players.last.state.value = PlayerState.Ended
        runCurrent()
        assertEquals(e1.id, h.players.last.plan.item.id)
        assertEquals(0.4f, h.players.last.volume)
        val start = h.fake.reports.last { it.first == "start" }.second
        assertEquals(e1.id, start.itemId)
        assertEquals(40, start.volume)

        h.fake.events.emit(ServerEvent.Volume(VolumeCommand.Mute))
        runCurrent()
        h.playback.retry().getOrThrow()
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
    fun `a rejected capability post ends the session`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        val account = h.active.account
        SignOut(h.sessions)(forgetAccount = false)
        h.fake.validTokens.clear()

        // Restoring makes no request of its own, so only realtime's capability post meets the rejected token.
        h.sessions.restore(server, account).getOrThrow()
        runCurrent()

        assertNull(h.sessions.active.value)
        assertTrue(h.secure.map.isEmpty())
    }
}
