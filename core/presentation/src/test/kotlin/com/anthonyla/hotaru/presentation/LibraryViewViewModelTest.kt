package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.application.library.BrowseView
import com.anthonyla.hotaru.application.ports.LibrarySort
import com.anthonyla.hotaru.application.ports.ServerEvent
import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.Movie
import com.anthonyla.hotaru.domain.UserData
import com.anthonyla.hotaru.presentation.library.DetailIntent
import com.anthonyla.hotaru.presentation.library.LibraryViewIntent
import com.anthonyla.hotaru.presentation.library.LibraryViewViewModel
import com.anthonyla.hotaru.testing.ApplicationHarness
import com.anthonyla.hotaru.testing.Fixtures
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryViewViewModelTest {
    @Test
    fun `removing the first favorite keeps the last match across the page boundary`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val favorites = (1..61).map { n ->
            Movie(ItemId("lantern-$n"), "Lantern ${100 + n}", userData = UserData(isFavorite = true))
        }
        h.fake.items += favorites.associateBy { it.id }
        h.fake.parents += favorites.associate { it.id to Fixtures.moviesView.id }
        h.signedIn()
        val stack = BackStack(backgroundScope, Route.View(Fixtures.moviesView))
        val vm = LibraryViewViewModel(
            stack.state.value.stack.last().scope, Fixtures.moviesView, BrowseView(h.sessions), h.settings, h.userDataEvents, h.connectivity,
        )
        runCurrent()
        vm.onIntent(LibraryViewIntent.ToggleFavorites)
        runCurrent()
        assertTrue(vm.state.value.items.size in 1 until favorites.size)

        val first = vm.state.value.items.first().id
        stack.push(Route.Item(first))
        val detail = detailViewModel(h, first, stack.state.value.stack.last().scope)
        runCurrent()
        detail.onIntent(DetailIntent.ToggleFavorite)
        runCurrent()
        stack.pop()
        runCurrent()
        scrollToEnd(vm)
        assertEquals(favorites.drop(1), vm.state.value.items)
    }

    @Test
    fun `unplayed titles leave and rejoin the filtered grid in name order`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = libraryViewViewModel(h, Fixtures.moviesView)
        runCurrent()
        vm.onIntent(LibraryViewIntent.ToggleUnplayed)
        runCurrent()
        h.setPlayed(Fixtures.auroraDrift.id, true)
        runCurrent()
        assertEquals(listOf(Fixtures.glassOrbit3D.id), vm.state.value.items.map { it.id })

        h.setPlayed(Fixtures.auroraDrift.id, false)
        runCurrent()
        assertEquals(listOf(Fixtures.auroraDrift.id, Fixtures.glassOrbit3D.id), vm.state.value.items.map { it.id })
    }

    @Test
    fun `a mixed batch updates the reloaded library without changing old snapshots`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = libraryViewViewModel(h, Fixtures.moviesView)
        runCurrent()
        vm.onIntent(LibraryViewIntent.NextSort)
        runCurrent()
        val before = vm.state.value.items
        val changes = mapOf(
            ItemId("unrelated") to UserData(isPlayed = true),
            before.first().id to UserData(isFavorite = true),
            before.last().id to UserData(isPlayed = true),
        )
        h.fake.events.emit(ServerEvent.UserDataChanged(changes))
        runCurrent()
        val after = vm.state.value.items
        assertEquals(before.map { it.id }, after.map { it.id })
        assertFalse(before.first().isFavorite)
        assertTrue(after.first().isFavorite)
        assertTrue(after.last().isPlayed)
        assertEquals(before[1], after[1])
    }

    @Test
    fun `an empty filtered library suggests clearing the filters`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = libraryViewViewModel(h, Fixtures.moviesView)
        runCurrent()
        assertFalse(vm.state.value.showEmpty)
        vm.onIntent(LibraryViewIntent.ToggleFavorites)
        runCurrent()
        assertTrue(vm.state.value.showEmpty)
        assertEquals("Try clearing the filters.", vm.state.value.emptyMessage)
    }

    @Test
    fun `a failed next page waits for a retry that appends without repeating items`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        fun addMovie(name: String) {
            val movie = Movie(ItemId("movie-$name"), name)
            h.fake.items[movie.id] = movie
            h.fake.parents[movie.id] = Fixtures.moviesView.id
        }
        repeat(150) { addMovie("Movie %02d".format(it)) }
        h.signedIn()
        val vm = libraryViewViewModel(h, Fixtures.moviesView)
        runCurrent()
        val firstPage = vm.state.value.items
        val expected = h.fake.items.values.filter { h.fake.parents[it.id] == Fixtures.moviesView.id }.sortedBy { it.name }.map { it.id }
        assertTrue(firstPage.size in 1 until expected.size)

        h.fake.isOffline = true
        vm.onIntent(LibraryViewIntent.Scrolled(firstPage.lastIndex))
        runCurrent()
        assertEquals(OFFLINE_MESSAGE, vm.state.value.nextPageError)
        h.fake.isOffline = false
        vm.onIntent(LibraryViewIntent.Scrolled(firstPage.lastIndex))
        assertFalse(vm.state.value.isLoadingMore)

        addMovie("A New Arrival")
        vm.onIntent(LibraryViewIntent.Retry)
        runCurrent()
        scrollToEnd(vm)
        val ids = vm.state.value.items.map { it.id }
        assertEquals(expected, ids)
        assertNull(vm.state.value.nextPageError)

        h.fake.isOffline = true
        vm.onIntent(LibraryViewIntent.Scrolled(ids.lastIndex))
        runCurrent()
        assertNull(vm.state.value.nextPageError)
    }

    @Test
    fun `a library that failed to load reloads once the server is back`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.fake.isOffline = true
        val vm = libraryViewViewModel(h, Fixtures.views.first())
        runCurrent()
        assertEquals(OFFLINE_MESSAGE, vm.state.value.error)

        h.fake.isOffline = false
        h.fake.events.emit(ServerEvent.Connection(isConnected = true))
        runCurrent()
        assertNull(vm.state.value.error)
        assertTrue(vm.state.value.items.isNotEmpty())
    }

    @Test
    fun `the next order reloads the library and is the one another library opens in`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = libraryViewViewModel(h, Fixtures.moviesView)
        runCurrent()
        vm.onIntent(LibraryViewIntent.NextSort)
        runCurrent()
        assertEquals(listOf(Fixtures.glassOrbit3D.id, Fixtures.neonTide.id, Fixtures.auroraDrift.id), vm.state.value.items.map { it.id })

        val shows = libraryViewViewModel(h, Fixtures.showsView)
        runCurrent()
        assertEquals(LibrarySort.NewestAddedFirst, shows.state.value.sort)
    }
}
