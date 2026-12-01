package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.application.playback.PlaybackRequest
import com.anthonyla.hotaru.application.ports.ServerEvent
import com.anthonyla.hotaru.presentation.library.HomeIntent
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
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModelTest {
    @Test
    fun `a library refresh cancels the initial home request`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        var cancelled = false
        h.fake.views = { try { awaitCancellation() } finally { cancelled = true } }
        val vm = homeViewModel(h)
        runCurrent()

        h.fake.views = { Fixtures.views }
        h.fake.events.emit(ServerEvent.LibraryChanged(emptySet()))
        runCurrent()

        assertTrue(cancelled)
        assertFalse(vm.state.value.loading)
        assertEquals(Fixtures.auroraDrift.id, vm.state.value.hero?.item?.id)
    }

    @Test
    fun `home shows an error, not an empty library, when every row fails, and reloads once the server is back`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        // The server drops right after listing the libraries.
        h.fake.views = { Fixtures.views.also { h.fake.failNetwork = true } }
        val vm = homeViewModel(h)
        runCurrent()
        assertEquals(OFFLINE_MESSAGE, vm.state.value.error)
        assertFalse(vm.state.value.showEmpty)

        h.fake.views = { Fixtures.views }
        h.fake.failNetwork = false
        h.fake.events.emit(ServerEvent.Connection(connected = true))
        runCurrent()
        assertNull(vm.state.value.error)
        assertEquals(4, vm.state.value.rows.size)
    }

    @Test
    fun `home loads rows and the hero`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = homeViewModel(h)
        runCurrent()
        val state = vm.state.value
        assertFalse(state.loading)
        assertEquals(listOf("Continue Watching", "Next Up", "Latest Movies", "Latest Shows"), state.rows.map { it.title })
        assertEquals(Fixtures.auroraDrift.id, state.hero?.item?.id)
        assertEquals("Resume", state.hero?.playLabel)
    }

    @Test
    fun `next up follows a watched episode after a pause, but not while something plays`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = homeViewModel(h)
        runCurrent()
        fun nextUp() = vm.state.value.rows.firstOrNull { it.title == "Next Up" }?.items?.map { it.id }
        val (_, second, third) = Fixtures.episodes

        h.setPlayed(second.id, true)
        runCurrent()
        assertEquals(listOf(second.id), nextUp())
        advanceTimeBy(1.seconds); runCurrent()
        assertEquals(listOf(third.id), nextUp())

        h.playback.play(PlaybackRequest(Fixtures.auroraDrift)).getOrThrow()
        h.setPlayed(third.id, true)
        advanceTimeBy(2.seconds); runCurrent()
        assertEquals(listOf(third.id), nextUp())
    }

    @Test
    fun `the spinner shows only while there are no rows`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = homeViewModel(h)
        assertTrue(vm.state.value.showLoading)
        runCurrent()
        vm.onIntent(HomeIntent.Retry)
        assertTrue(vm.state.value.loading)
        assertFalse(vm.state.value.showLoading)
    }
}
