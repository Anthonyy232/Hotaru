package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.application.playback.PlaybackRequest
import com.anthonyla.hotaru.application.ports.ServerEvent
import com.anthonyla.hotaru.presentation.library.HomeIntent
import com.anthonyla.hotaru.presentation.library.HomeViewModel
import com.anthonyla.hotaru.testing.ApplicationHarness
import com.anthonyla.hotaru.testing.Fixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModelTest {
    private fun nextUp(vm: HomeViewModel) =
        vm.state.value.rows.firstOrNull { it.title == "Next Up" }?.items?.map { it.id }

    @Test
    fun `home recovers early offline rows when the socket returns before views finish`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.fake.views = {
            h.fake.isOffline = true
            delay(1.seconds)
            Fixtures.views
        }
        val vm = homeViewModel(h)
        runCurrent()
        h.fake.isOffline = false
        h.fake.events.emit(ServerEvent.Connection(isConnected = true))
        advanceTimeBy(1.seconds)
        runCurrent()

        assertEquals(
            listOf("resume", "nextup", "latest:${Fixtures.moviesView.id}", "latest:${Fixtures.showsView.id}"),
            vm.state.value.rows.map { it.id },
        )
        assertEquals(Fixtures.auroraDrift.id, vm.state.value.hero?.item?.id)
    }

    @Test
    fun `a library change replaces the library fetch the initial home load waits on`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        var cancelled = false
        h.fake.views = {
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        h.signedIn()
        val vm = homeViewModel(h)
        runCurrent()

        h.fake.views = { Fixtures.views }
        h.fake.events.emit(ServerEvent.LibraryChanged(emptySet()))
        runCurrent()

        assertTrue(cancelled)
        assertFalse(vm.state.value.isLoading)
        assertEquals(Fixtures.auroraDrift.id, vm.state.value.hero?.item?.id)
    }

    @Test
    fun `home shows an error, not an empty library, when every row fails, and reloads on the session's first connect`() =
        runTest {
            val h = ApplicationHarness(backgroundScope)
            h.signedIn()
            h.fake.views = { Fixtures.views.also { h.fake.isOffline = true } }
            val vm = homeViewModel(h)
            runCurrent()
            assertEquals(OFFLINE_MESSAGE, vm.state.value.error)
            assertFalse(vm.state.value.showEmpty)

            h.fake.views = { Fixtures.views }
            h.fake.isOffline = false
            h.fake.events.emit(ServerEvent.Connection(isConnected = true))
            runCurrent()
            assertNull(vm.state.value.error)
            assertEquals(4, vm.state.value.rows.size)
        }

    @Test
    fun `a socket that comes up while home loads still recovers that load when it fails`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.fake.views = {
            h.fake.isOffline = true
            delay(1.seconds)
            Fixtures.views
        }
        val vm = homeViewModel(h)
        runCurrent()
        h.fake.events.emit(ServerEvent.Connection(isConnected = true))
        advanceTimeBy(1.seconds)
        runCurrent()
        assertTrue(vm.state.value.isLoading)

        h.fake.views = { Fixtures.views }
        h.fake.isOffline = false
        advanceTimeBy(1.seconds)
        runCurrent()
        assertNull(vm.state.value.error)
        assertEquals(4, vm.state.value.rows.size)
    }

    @Test
    fun `a reconnect, but not the first connect, reloads home for what changed while the socket was down`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = homeViewModel(h)
        runCurrent()
        val (_, second, third) = Fixtures.episodes

        h.fake.updateUserData(second.id) { it.copy(isPlayed = true) }
        h.fake.events.emit(ServerEvent.Connection(isConnected = true))
        runCurrent()
        assertEquals(listOf(second.id), nextUp(vm), "the session's first connect leaves a loaded home alone")

        h.socketReconnects()
        runCurrent()
        assertEquals(listOf(third.id), nextUp(vm))
    }

    @Test
    fun `home starts independent rows while waiting for library names`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.fake.views = {
            delay(1.seconds)
            Fixtures.views
        }
        h.signedIn()
        val vm = homeViewModel(h)
        runCurrent()
        assertTrue(vm.state.value.isLoading)
        assertEquals(1, h.fake.nextUpRequests)
        advanceTimeBy(1.seconds)
        runCurrent()
        assertEquals(4, vm.state.value.rows.size)
        assertEquals(1, h.fake.nextUpRequests)
    }

    @Test
    fun `home titles its rows and offers to resume the hero`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = homeViewModel(h)
        runCurrent()
        assertEquals(
            listOf("Continue Watching", "Next Up", "Latest Movies", "Latest Shows"),
            vm.state.value.rows.map { it.title },
        )
        assertEquals("Resume", vm.state.value.hero?.playLabel)
    }

    @Test
    fun `next up follows a watched episode after a pause, but not while something plays`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = homeViewModel(h)
        runCurrent()
        val (_, second, third) = Fixtures.episodes

        h.setPlayed(second.id, true)
        runCurrent()
        assertEquals(listOf(second.id), nextUp(vm))
        advanceTimeBy(1.seconds)
        runCurrent()
        assertEquals(listOf(third.id), nextUp(vm))

        h.play(PlaybackRequest(Fixtures.auroraDrift))
        h.setPlayed(third.id, true)
        advanceTimeBy(2.seconds)
        runCurrent()
        assertEquals(listOf(third.id), nextUp(vm))
    }

    @Test
    fun `updates and a reconnect behind another screen cause one refresh on return`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val stack = BackStack(backgroundScope, Route.Home)
        val scope = stack.state.value.stack.single().scope
        val vm = HomeViewModel(scope, h.loadHome, h.userDataEvents, h.realtime, h.connectivity, h.playback)
        h.fake.events.emit(ServerEvent.Connection(isConnected = true))
        runCurrent()
        val (_, second, third) = Fixtures.episodes
        stack.push(Route.Item(second.id))
        h.setPlayed(second.id, true)
        repeat(4) {
            h.fake.events.emit(ServerEvent.LibraryChanged(emptySet()))
            advanceTimeBy(2.seconds)
        }
        h.socketReconnects()
        runCurrent()
        assertEquals(1, h.fake.nextUpRequests)
        assertEquals(listOf(second.id), nextUp(vm))

        stack.pop()
        runCurrent()
        assertEquals(2, h.fake.nextUpRequests)
        assertEquals(listOf(third.id), nextUp(vm))
        stack.openTopLevel(Route.Search)
        runCurrent()
        stack.openTopLevel(Route.Home)
        runCurrent()
        assertEquals(2, h.fake.nextUpRequests)
    }

    @Test
    fun `playing defers library and watch updates until the home screen returns`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = homeViewModel(h)
        runCurrent()
        val (_, second, third) = Fixtures.episodes
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        h.setPlayed(second.id, true)
        h.fake.events.emit(ServerEvent.LibraryChanged(emptySet()))
        advanceTimeBy(2.seconds)
        assertEquals(1, h.fake.nextUpRequests)
        h.playback.stop()
        advanceTimeBy(2.seconds)
        assertEquals(listOf(third.id), nextUp(vm))
        assertEquals(2, h.fake.nextUpRequests)
    }

    @Test
    fun `the spinner shows only while there are no rows`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = homeViewModel(h)
        assertTrue(vm.state.value.showLoading)
        runCurrent()
        vm.onIntent(HomeIntent.Retry)
        assertTrue(vm.state.value.isLoading)
        assertFalse(vm.state.value.showLoading)
    }
}
