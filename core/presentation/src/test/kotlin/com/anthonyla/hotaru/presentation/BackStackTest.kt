package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.testing.Fixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.test.runTest

class BackStackTest {
    private val BackStack.routes: List<Route>
        get() = state.value.stack.map { it.route }

    @Test
    fun `push ignores duplicates, pop keeps a root, replaceAll resets`() = runTest {
        val stack = BackStack(backgroundScope, Route.Home)
        stack.push(Route.Search)
        stack.push(Route.Item(ItemId("a")))
        stack.push(Route.Item(ItemId("a")))
        assertEquals(3, stack.routes.size)
        stack.pop()
        stack.pop()
        stack.pop()
        assertEquals(listOf<Route>(Route.Home), stack.routes)
        stack.push(Route.Settings)
        stack.replaceAll(Route.ServerPicker)
        assertEquals(listOf<Route>(Route.ServerPicker), stack.routes)
    }

    @Test
    fun `an entry keeps its view model until it leaves the stack, and a route opened twice gets its own`() = runTest {
        val stack = BackStack(backgroundScope, Route.Home)
        stack.push(Route.Item(ItemId("a")))
        stack.push(Route.Item(ItemId("b")))
        stack.push(Route.Item(ItemId("a")))
        val (home, first, _, second) = stack.state.value.stack
        var created = 0
        val create = { scope: CoroutineScope ->
            created++
            object : ViewModel<Unit, Unit>(Unit, scope) {
                override fun onIntent(intent: Unit) = Unit
            }
        }
        val vm = first.viewModel(ViewModel::class, create)
        assertNotSame(vm, second.viewModel(ViewModel::class, create))

        stack.pop()
        stack.pop()
        assertSame(first, stack.state.value.stack.last())
        assertSame(vm, first.viewModel(ViewModel::class, create))
        assertEquals(2, created)
        assertTrue(first.scope.isActive)
        assertFalse(second.scope.isActive)

        stack.replaceAll(Route.Home)
        assertFalse(home.scope.isActive)
        assertFalse(first.scope.isActive)
    }

    @Test
    fun `tab destinations open over the root and stay selected under what they open`() = runTest {
        val stack = BackStack(backgroundScope, Route.Home)
        val movies = Route.View(Fixtures.moviesView)
        stack.openTopLevel(movies)
        val moviesEntry = stack.state.value.stack.last()
        stack.push(Route.Item(ItemId("a")))
        assertEquals(Tab.View(Fixtures.moviesView.id), stack.state.value.tab)
        stack.openTopLevel(movies)
        assertSame(moviesEntry, stack.state.value.stack.last())
        stack.openTopLevel(Route.Search)
        assertEquals(listOf(Route.Home, Route.Search), stack.routes)
        stack.openTopLevel(Route.Home)
        assertEquals(listOf<Route>(Route.Home), stack.routes)
        assertTrue(stack.state.value.showsTabBar)
        stack.replaceAll(Route.ServerPicker)
        assertFalse(stack.state.value.showsTabBar)
    }

    @Test
    fun `a tab left for another comes back as it was, until back closes it or the stack resets`() = runTest {
        val stack = BackStack(backgroundScope, Route.Home)
        val movies = Route.View(Fixtures.moviesView)
        stack.openTopLevel(movies)
        stack.push(Route.Item(ItemId("a")))
        val moviesEntries = stack.state.value.stack.drop(1)

        stack.openTopLevel(Route.Search)
        val search = stack.state.value.stack.last()
        stack.openTopLevel(Route.Home)
        stack.openTopLevel(movies)
        assertEquals(moviesEntries, stack.state.value.stack.drop(1))
        assertTrue(moviesEntries.all { it.scope.isActive })

        stack.openTopLevel(Route.Search)
        assertSame(search, stack.state.value.stack.last())
        stack.pop()
        assertFalse(search.scope.isActive)
        stack.openTopLevel(Route.Search)
        assertNotSame(search, stack.state.value.stack.last())

        stack.replaceAll(Route.ServerPicker)
        assertTrue(moviesEntries.none { it.scope.isActive })
    }

    @Test
    fun `home keeps what it opened while another tab is shown`() = runTest {
        val stack = BackStack(backgroundScope, Route.Home)
        stack.push(Route.Item(ItemId("a")))
        val opened = stack.state.value.stack.last()

        stack.openTopLevel(Route.Search)
        stack.openTopLevel(Route.Home)
        assertEquals(listOf(Route.Home, Route.Item(ItemId("a"))), stack.routes)
        assertSame(opened, stack.state.value.stack.last())
        assertTrue(opened.scope.isActive)

        stack.openTopLevel(Route.Home)
        assertEquals(listOf<Route>(Route.Home), stack.routes)
        assertFalse(opened.scope.isActive)
    }

    @Test
    fun `a library tab survives a rename and goes once the library is gone`() = runTest {
        val stack = BackStack(backgroundScope, Route.Home)
        stack.openTopLevel(Route.View(Fixtures.moviesView))
        stack.push(Route.Item(ItemId("a")))
        val moviesEntries = stack.state.value.stack.drop(1)
        stack.openTopLevel(Route.Search)

        val renamed = Fixtures.moviesView.copy(name = "Films")
        stack.dropTabsMissingFrom(listOf(renamed, Fixtures.showsView))
        stack.openTopLevel(Route.View(renamed))
        assertEquals(moviesEntries, stack.state.value.stack.drop(1))
        assertEquals(Route.View(renamed).tab, stack.state.value.tab)

        stack.openTopLevel(Route.Search)
        stack.dropTabsMissingFrom(listOf(Fixtures.showsView))
        assertTrue(moviesEntries.none { it.scope.isActive })
        stack.openTopLevel(Route.View(renamed))
        assertTrue(moviesEntries.none { it in stack.state.value.stack })
    }

    @Test
    fun `a library deleted while its tab is open falls back to home`() = runTest {
        val stack = BackStack(backgroundScope, Route.Home)
        stack.push(Route.Item(ItemId("a")))
        val home = stack.state.value.stack
        stack.openTopLevel(Route.View(Fixtures.moviesView))
        stack.push(Route.Item(ItemId("b")))
        val moviesEntries = stack.state.value.stack.drop(1)

        stack.dropTabsMissingFrom(listOf(Fixtures.showsView))
        assertEquals(Tab.Home, stack.state.value.tab)
        assertEquals(home, stack.state.value.stack)
        assertTrue(moviesEntries.none { it.scope.isActive })
    }

    @Test
    fun `only the top screen of the selected tab is shown`() = runTest {
        val stack = BackStack(backgroundScope, Route.Home)
        stack.push(Route.Item(ItemId("a")))
        val (home, opened) = stack.state.value.stack
        stack.openTopLevel(Route.Search)
        val search = stack.state.value.stack.last()
        assertFalse(home.isShown.value)
        assertFalse(opened.isShown.value)
        assertTrue(search.isShown.value)

        stack.openTopLevel(Route.Home)
        assertTrue(opened.isShown.value)
        assertFalse(search.isShown.value)
        assertFalse(home.isShown.value)
        stack.pop()
        assertTrue(home.isShown.value)
    }
}
