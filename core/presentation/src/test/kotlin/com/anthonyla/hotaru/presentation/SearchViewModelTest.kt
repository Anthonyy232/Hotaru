package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.presentation.library.SearchIntent
import com.anthonyla.hotaru.testing.ApplicationHarness
import com.anthonyla.hotaru.testing.Fixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelTest {
    @Test
    fun `search only reports no results for a term it searched`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = searchViewModel(h)
        vm.onIntent(SearchIntent.QueryChanged(" a "))
        advanceTimeBy(250.milliseconds)
        runCurrent()
        assertNull(vm.state.value.noResultsMessage)
        vm.onIntent(SearchIntent.QueryChanged(" zzz "))
        advanceTimeBy(250.milliseconds)
        runCurrent()
        assertEquals("Nothing matches “zzz”.", vm.state.value.noResultsMessage)
        vm.onIntent(SearchIntent.QueryChanged("aurora"))
        advanceTimeBy(250.milliseconds)
        runCurrent()
        assertEquals(listOf(Fixtures.auroraDrift.id), vm.state.value.results.map { it.id })
        vm.onIntent(SearchIntent.QueryChanged("si"))
        advanceTimeBy(250.milliseconds)
        runCurrent()
        assertEquals(listOf(Fixtures.signalLost.id), vm.state.value.posterResults.map { it.id })
        assertEquals(listOf(Fixtures.episodes[2].id), vm.state.value.episodeResults.map { it.id })
    }

    @Test
    fun `search waits for typing to pause`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = searchViewModel(h)
        vm.onIntent(SearchIntent.QueryChanged("zzz"))
        advanceTimeBy(200.milliseconds)
        runCurrent()
        vm.onIntent(SearchIntent.QueryChanged("aurora"))
        advanceTimeBy(200.milliseconds)
        runCurrent()
        assertNull(vm.state.value.searchedTerm)
        advanceTimeBy(50.milliseconds)
        runCurrent()
        assertEquals("aurora", vm.state.value.searchedTerm)
    }

    @Test
    fun `done searches at once, and the pause after typing doesn't search again`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = searchViewModel(h)
        h.fake.searchDelay = 1.seconds
        vm.onIntent(SearchIntent.QueryChanged("aurora"))
        vm.onIntent(SearchIntent.Submit)
        runCurrent()
        assertTrue(vm.state.value.isSearching)

        advanceTimeBy(250.milliseconds)
        runCurrent()
        assertTrue(vm.state.value.isSearching)
        advanceTimeBy(750.milliseconds)
        runCurrent()
        assertEquals("aurora", vm.state.value.searchedTerm)
        assertEquals(listOf(Fixtures.auroraDrift.id), vm.state.value.results.map { it.id })
    }

    @Test
    fun `a previous result arriving while typing does not restart the debounce`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = searchViewModel(h)
        h.fake.searchDelay = 200.milliseconds
        vm.onIntent(SearchIntent.QueryChanged("zzz"))
        vm.onIntent(SearchIntent.Submit)
        runCurrent()

        h.fake.searchDelay = kotlin.time.Duration.ZERO
        vm.onIntent(SearchIntent.QueryChanged("aurora"))
        advanceTimeBy(250.milliseconds)
        runCurrent()

        assertEquals(listOf(Fixtures.auroraDrift.id), vm.state.value.results.map { it.id })
    }

    @Test
    fun `a failed search runs again for the same term`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = searchViewModel(h)
        h.fake.isOffline = true
        vm.onIntent(SearchIntent.QueryChanged("aurora"))
        advanceTimeBy(250.milliseconds)
        runCurrent()
        assertEquals(OFFLINE_MESSAGE, vm.state.value.error)

        h.fake.isOffline = false
        vm.onIntent(SearchIntent.Retry)
        runCurrent()
        assertNull(vm.state.value.error)
        assertEquals(listOf(Fixtures.auroraDrift.id), vm.state.value.results.map { it.id })
    }
}
