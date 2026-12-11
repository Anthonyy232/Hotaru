package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.application.playback.PlaybackRequest
import com.anthonyla.hotaru.application.ports.PlayerState
import com.anthonyla.hotaru.application.ports.ServerEvent
import com.anthonyla.hotaru.application.stage.ViewerPresence
import com.anthonyla.hotaru.domain.SubtitleChoice
import com.anthonyla.hotaru.presentation.connect.ServerPickerIntent
import com.anthonyla.hotaru.presentation.library.HomeIntent
import com.anthonyla.hotaru.presentation.player.PlayerIntent
import com.anthonyla.hotaru.testing.ApplicationHarness
import com.anthonyla.hotaru.testing.Fixtures
import com.anthonyla.hotaru.testing.getOrThrow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.Test
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class AppShellModelTest {
    @Test
    fun `a session change cancels its suspended tab bar load`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val shell = shell(h)
        shell.start()
        runCurrent()
        var cancelled = false
        h.fake.views = { try { awaitCancellation() } finally { cancelled = true } }
        val server = h.signedIn()
        runCurrent()

        h.signOut(forgetAccount = false)
        runCurrent()
        assertTrue(cancelled)
        assertTrue(shell.state.value.views.isEmpty())

        val replacement = listOf(Fixtures.views.last())
        h.fake.views = { replacement }
        h.signIn(server, "Quest", "quest").getOrThrow()
        runCurrent()
        assertEquals(replacement, shell.state.value.views)
    }

    @Test
    fun `signing in loads the libraries for the tab bar, or once the server is back`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val shell = shell(h)
        shell.start()
        h.signedIn()
        h.fake.isOffline = true
        runCurrent()
        assertEquals(listOf<Route>(Route.Home), shell.backStack.state.value.stack.map { it.route })
        assertEquals(emptyList(), shell.state.value.views)
        h.fake.isOffline = false
        h.fake.events.emit(ServerEvent.Connection(isConnected = true))
        runCurrent()
        assertEquals(Fixtures.views, shell.state.value.views)
    }

    @Test
    fun `the tab bar and home share one library fetch per sign-in, library change and reconnect`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val shell = shell(h)
        shell.start()
        var fetches = 0
        h.fake.views = { fetches++; Fixtures.views }
        h.signedIn()
        val home = homeViewModel(h)
        runCurrent()
        assertEquals(1, fetches)
        assertEquals(Fixtures.views, shell.state.value.views)
        assertEquals(4, home.state.value.rows.size)

        h.fake.events.emit(ServerEvent.LibraryChanged(emptySet()))
        runCurrent()
        assertEquals(2, fetches)

        h.fake.events.emit(ServerEvent.Connection(isConnected = true))
        runCurrent()
        assertEquals(2, fetches)
        h.socketReconnects()
        runCurrent()
        assertEquals(3, fetches)
    }

    @Test
    fun `retrying home after an offline start brings back the tab bar`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val shell = shell(h)
        shell.start()
        h.signedIn()
        h.fake.isOffline = true
        val home = homeViewModel(h)
        runCurrent()
        assertEquals(emptyList(), shell.state.value.views)

        h.fake.isOffline = false
        home.onIntent(HomeIntent.Retry)
        runCurrent()
        assertEquals(Fixtures.views, shell.state.value.views)
    }

    @Test
    fun `switching user opens sign-in on the same server, forgetting the account opens the server list`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val shell = shell(h)
        shell.start()
        val server = h.signedIn()
        runCurrent()
        h.signOut(forgetAccount = false)
        runCurrent()
        assertEquals(listOf(Route.ServerPicker, Route.SignIn(server)), shell.backStack.state.value.stack.map { it.route })
        assertTrue(shell.state.value.notices.isEmpty())

        h.restoreSession().getOrThrow()
        h.signOut(forgetAccount = true)
        runCurrent()
        assertEquals(listOf<Route>(Route.ServerPicker), shell.backStack.state.value.stack.map { it.route })
    }

    @Test
    fun `starting restores the last account to Home, and a token revoked later opens its sign-in`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        h.signOut(forgetAccount = false)
        val shell = shell(h)
        shell.start()
        runCurrent()
        assertEquals(listOf<Route>(Route.Home), shell.backStack.state.value.stack.map { it.route })

        h.fake.validTokens.clear()
        h.fake.events.emit(ServerEvent.LibraryChanged(emptySet()))
        runCurrent()
        assertEquals(listOf(Route.ServerPicker, Route.SignIn(server)), shell.backStack.state.value.stack.map { it.route })
        assertEquals("Signed out", shell.state.value.notices.single().header)
    }

    @Test
    fun `server notices show the newest few, each leaving on its own timer`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val shell = shell(h)
        shell.start()
        h.signedIn()
        runCurrent()
        fun notices() = shell.state.value.notices
        h.fake.events.emit(ServerEvent.ServerStopping)
        runCurrent()
        assertEquals(listOf(ShellNotice(null, "The server is restarting.")), notices())

        val messages = (1..5).map { ShellNotice("Admin", "Message $it") }
        fun send(message: ShellNotice) = h.fake.events.tryEmit(ServerEvent.DisplayMessage(message.header, message.text))
        messages.dropLast(1).forEach(::send)
        runCurrent()
        assertEquals((2..4).map { ShellNotice("Admin", "Message $it") }, notices())

        advanceTimeBy(3.seconds)
        send(messages.last())
        runCurrent()
        advanceTimeBy(3.seconds); runCurrent()
        assertEquals(listOf(messages.last()), notices())
        advanceTimeBy(3.seconds); runCurrent()
        assertTrue(notices().isEmpty())
    }

    @Test
    fun `a screen's effects reach the shell with no window showing, until its entry leaves the stack`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val shell = shell(h)
        fun routes() = shell.backStack.state.value.stack.map { it.route }
        val picker = shell.viewModel(shell.backStack.state.value.stack.single()) { serverPickerViewModel(h) }
        picker.onIntent(ServerPickerIntent.AddressChanged("fake"))
        picker.onIntent(ServerPickerIntent.Connect)
        runCurrent()
        val server = picker.state.value.servers.single()
        assertEquals(listOf(Route.ServerPicker, Route.SignIn(server)), routes())

        shell.backStack.replaceAll(Route.Home)
        picker.onIntent(ServerPickerIntent.Pick(server))
        runCurrent()
        assertEquals(listOf<Route>(Route.Home), routes())
    }

    @Test
    fun `a failed play shows a notice`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val shell = shell(h)
        shell.start()
        h.signedIn()
        runCurrent()
        h.fake.isOffline = true
        shell.handle(ScreenEffect.Play(Fixtures.auroraDrift))
        runCurrent()
        assertEquals(ShellNotice("Can't play", OFFLINE_MESSAGE), shell.state.value.notices.single())
    }

    @Test
    fun `a cast that can't start shows the same notice`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val shell = shell(h)
        shell.start()
        h.signedIn()
        runCurrent()
        h.fake.isOffline = true
        h.fake.events.emit(ServerEvent.Play(listOf(Fixtures.auroraDrift.id), null, null, null, SubtitleChoice.Default))
        runCurrent()
        assertEquals(ShellNotice("Can't play", OFFLINE_MESSAGE), shell.state.value.notices.single())
    }

    @Test
    fun `a play after the session ended says signed out, not wrong password`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val shell = shell(h)
        shell.start()
        h.signedIn()
        runCurrent()
        h.signOut(forgetAccount = false)
        shell.handle(ScreenEffect.Play(Fixtures.auroraDrift))
        runCurrent()
        assertEquals(ShellNotice("Can't play", "You've been signed out. Sign in again."), shell.state.value.notices.single())
    }

    @Test
    fun `a play shows what is starting until it plays, and back or cancel drops it`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val shell = shell(h)
        shell.start()
        h.signedIn()
        runCurrent()
        shell.backStack.push(Route.Search)
        h.fake.playbackInfoDelay = 1.seconds
        shell.handle(ScreenEffect.Play(Fixtures.auroraDrift))
        runCurrent()
        assertEquals("Aurora Drift", shell.state.value.starting)
        advanceTimeBy(2.seconds); runCurrent()
        assertNull(shell.state.value.starting)
        h.playback.stop()

        shell.handle(ScreenEffect.Play(Fixtures.neonTide))
        runCurrent()
        shell.back()
        advanceTimeBy(2.seconds); runCurrent()
        assertNull(shell.state.value.starting)
        assertNull(h.playback.current.value)
        assertEquals(2, shell.backStack.state.value.stack.size, "back dropped the start, not the screen")

        shell.handle(ScreenEffect.Play(Fixtures.neonTide))
        runCurrent()
        shell.cancelStart()
        advanceTimeBy(2.seconds); runCurrent()
        assertNull(h.playback.current.value)
        assertTrue(shell.state.value.notices.isEmpty())
    }

    @Test
    fun `a cast shows what is starting, and cancelling it plays nothing`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val shell = shell(h)
        shell.start()
        h.signedIn()
        runCurrent()
        h.fake.playbackInfoDelay = 1.seconds

        h.fake.events.emit(ServerEvent.Play(listOf(Fixtures.auroraDrift.id), null, null, null, SubtitleChoice.Default))
        runCurrent()
        assertEquals("Aurora Drift", shell.state.value.starting)
        assertEquals(Fixtures.auroraDrift.id, h.playback.starting.value?.item?.id)

        shell.cancelStart()
        advanceTimeBy(2.seconds); runCurrent()
        assertNull(shell.state.value.starting)
        assertNull(h.playback.starting.value)
        assertNull(h.playback.current.value)
        assertTrue(shell.state.value.notices.isEmpty())
    }

    @Test
    fun `a play while another starts is ignored`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val shell = shell(h)
        shell.start()
        h.signedIn()
        runCurrent()
        h.fake.playbackInfoDelay = 1.seconds
        shell.handle(ScreenEffect.Play(Fixtures.auroraDrift))
        runCurrent()
        shell.handle(ScreenEffect.Play(Fixtures.neonTide))
        advanceTimeBy(2.seconds); runCurrent()
        assertEquals(Fixtures.auroraDrift.id, h.playback.current.value?.plan?.item?.id)

        shell.handle(ScreenEffect.Play(Fixtures.neonTide))
        advanceTimeBy(2.seconds); runCurrent()
        assertEquals(Fixtures.neonTide.id, h.playback.current.value?.plan?.item?.id)
    }

    @Test
    fun `when the next item can't start, playback closes with a notice`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val shell = shell(h)
        shell.start()
        h.signedIn()
        runCurrent()
        h.play(PlaybackRequest(Fixtures.episodes[0]))
        runCurrent()

        h.fake.isOffline = true
        h.players.last.state.value = PlayerState.Ended
        runCurrent()
        assertNull(h.stage.state.value.playing)
        assertEquals("Can't play the next item", shell.state.value.notices.single().header)
    }

    @Test
    fun `a notice raised as the cinema closes waits for the window to open before its time runs`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val shell = shell(h)
        shell.start()
        h.signedIn()
        runCurrent()
        h.play(PlaybackRequest(Fixtures.episodes[0]))
        h.playback.setImmersive(true)
        h.presence.cinemaShown(true)
        h.presence.windowShown(false)
        runCurrent()

        h.fake.isOffline = true
        h.players.last.state.value = PlayerState.Ended
        runCurrent()
        h.presence.cinemaShown(false)
        advanceTimeBy(10.seconds); runCurrent()
        assertEquals("Can't play the next item", shell.state.value.notices.single().header)

        h.presence.windowShown(true)
        advanceTimeBy(5.seconds); runCurrent()
        assertEquals(1, shell.state.value.notices.size)
        advanceTimeBy(2.seconds); runCurrent()
        assertTrue(shell.state.value.notices.isEmpty())
    }

    @Test
    fun `a notice in the cinema waits out the headset being off, and starts over when it is back on`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val shell = shell(h)
        shell.start()
        h.signedIn()
        runCurrent()
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        h.playback.setImmersive(true)
        h.presence.cinemaShown(true)
        h.presence.windowShown(false)
        runCurrent()

        h.fake.events.emit(ServerEvent.DisplayMessage("Admin", "Hello"))
        runCurrent()
        advanceTimeBy(4.seconds)
        h.presence.headsetWorn(false)
        advanceTimeBy(1.minutes); runCurrent()
        assertEquals(listOf(ShellNotice("Admin", "Hello")), shell.state.value.notices)

        h.presence.headsetWorn(true)
        advanceTimeBy(5.seconds); runCurrent()
        assertEquals(1, shell.state.value.notices.size)
        advanceTimeBy(2.seconds); runCurrent()
        assertTrue(shell.state.value.notices.isEmpty())
    }

    @Test
    fun `back pops the stack while browsing and stops the player in the window or in immersive`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val player = playerViewModel(h)
        val shell = shell(h, player)
        shell.backStack.push(Route.Search)
        shell.back()
        assertEquals(listOf<Route>(Route.ServerPicker), shell.backStack.state.value.stack.map { it.route })

        shell.backStack.push(Route.Search)
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        runCurrent()
        shell.back()
        runCurrent()
        assertNull(h.stage.state.value.playing)
        assertEquals(2, shell.backStack.state.value.stack.size)

        h.play(PlaybackRequest(Fixtures.auroraDrift))
        player.onIntent(PlayerIntent.WatchInImmersive)
        runCurrent()
        assertEquals(true, h.stage.state.value.playing?.isImmersive)
        assertFalse(player.state.value.canWatchInImmersive)
        assertTrue(player.state.value.canWatchInWindow)
        shell.back()
        runCurrent()
        assertNull(h.stage.state.value.playing)
        assertTrue(h.players.last.isReleased)
    }

    @Test
    fun `the window going out of sight pauses what plays in it once nothing took over, until it is back, but leaves the cinema alone`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val shell = shell(h)
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        val player = h.players.last

        h.presence.windowShown(false); runCurrent()
        advanceTimeBy(ViewerPresence.HAND_OFF); runCurrent()
        assertEquals(PlayerState.Paused, player.state.value)
        h.presence.windowShown(true); runCurrent()
        assertEquals(PlayerState.Playing, player.state.value)

        h.playback.setImmersive(true)
        h.presence.cinemaShown(true)
        h.presence.windowShown(false); runCurrent()
        assertEquals(PlayerState.Playing, player.state.value)
    }

    @Test
    fun `closing a host stops only the playback it shows, and a window opened over immersive takes it back`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val player = playerViewModel(h)
        val shell = shell(h, player)
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        h.playback.setImmersive(true)

        shell.windowClosed()
        runCurrent()
        assertEquals(true, h.stage.state.value.playing?.isImmersive)
        shell.windowOpened()
        runCurrent()
        assertEquals(false, h.stage.state.value.playing?.isImmersive)
        shell.immersiveClosed()
        runCurrent()
        assertFalse(h.players.last.isReleased)

        shell.windowClosed()
        runCurrent()
        assertTrue(h.players.last.isReleased)
        assertNull(h.stage.state.value.playing)

        h.play(PlaybackRequest(Fixtures.glassOrbit3D))
        shell.immersiveClosed()
        runCurrent()
        assertTrue(h.players.last.isReleased)
    }
}
