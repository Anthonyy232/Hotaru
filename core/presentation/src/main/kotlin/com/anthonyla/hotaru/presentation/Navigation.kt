package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.LibraryView
import com.anthonyla.hotaru.domain.MediaItem
import com.anthonyla.hotaru.domain.Server
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.reflect.KClass
import kotlin.reflect.cast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface Tab {
    data object Home : Tab

    data object Search : Tab

    data object Settings : Tab

    data class View(val id: ItemId) : Tab
}

sealed interface Route {
    data object ServerPicker : Route

    data class SignIn(val server: Server) : Route

    data object Home : Route

    data class View(val view: LibraryView) : Route

    data class Item(val itemId: ItemId) : Route

    data object Search : Route

    data object Settings : Route

    val tab: Tab?
        get() =
            when (this) {
                Home -> Tab.Home
                Search -> Tab.Search
                Settings -> Tab.Settings
                is View -> Tab.View(view.id)
                ServerPicker,
                is SignIn,
                is Item -> null
            }
}

sealed interface ScreenEffect {
    data class OpenItem(val id: ItemId) : ScreenEffect

    data class Play(val item: MediaItem, val isFromStart: Boolean = false, val queue: List<MediaItem> = emptyList()) :
        ScreenEffect

    data class SignIn(val server: Server) : ScreenEffect
}

internal class Shown(val isShown: StateFlow<Boolean>) : AbstractCoroutineContextElement(Shown) {
    companion object Key : CoroutineContext.Key<Shown>
}

class BackStackEntry internal constructor(val route: Route, parent: CoroutineScope) {
    var savedUi: Map<String, List<Any?>>? = null

    internal val isShown = MutableStateFlow(true)
    internal val scope =
        CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]) + Shown(isShown))

    private var viewModel: ViewModel<*, *>? = null

    internal fun <VM : ViewModel<*, *>> viewModel(type: KClass<VM>, create: (CoroutineScope) -> VM): VM =
        type.cast(viewModel ?: create(scope).also { viewModel = it })
}

class NavState
private constructor(
    private val root: BackStackEntry,
    val tab: Tab?,
    private val tabs: Map<Tab?, List<BackStackEntry>>,
) {
    internal constructor(root: BackStackEntry) : this(root, root.route.tab, emptyMap())

    private val rootTab: Tab?
        get() = root.route.tab

    internal val above: List<BackStackEntry>
        get() = tabs[tab].orEmpty()

    val stack: List<BackStackEntry> = listOf(root) + above
    val showsTabBar: Boolean
        get() = root.route == Route.Home

    internal val entries: Set<BackStackEntry>
        get() = tabs.values.flatten().toSet() + root

    internal fun withAbove(entries: List<BackStackEntry>): NavState =
        if (entries.isEmpty() && tab != rootTab) NavState(root, rootTab, tabs - tab)
        else NavState(root, tab, tabs + (tab to entries))

    internal fun select(tab: Tab, opened: () -> List<BackStackEntry>): NavState =
        NavState(root, tab, if (tab in tabs) tabs else tabs + (tab to (if (tab == rootTab) emptyList() else opened())))

    internal fun collapse(): NavState = withAbove(above.take(if (tab == rootTab) 0 else 1))

    internal fun without(gone: (Tab) -> Boolean): NavState {
        val kept = tabs.filterKeys { it == null || !gone(it) }
        return NavState(root, if (tab in kept) tab else rootTab, kept)
    }
}

class BackStack(private val scope: CoroutineScope, initial: Route) {
    private val _state = MutableStateFlow(NavState(entry(initial)))
    val state: StateFlow<NavState> = _state.asStateFlow()

    fun push(route: Route) {
        val nav = state.value
        if (nav.stack.last().route != route) set(nav.withAbove(nav.above + entry(route)))
    }

    fun pop() {
        val nav = state.value
        if (nav.above.isNotEmpty()) set(nav.withAbove(nav.above.dropLast(1)))
    }

    fun openTopLevel(route: Route) {
        val tab = requireNotNull(route.tab) { "$route is no tab" }
        val nav = state.value
        set(if (tab == nav.tab) nav.collapse() else nav.select(tab) { listOf(entry(route)) })
    }

    fun dropTabsMissingFrom(views: List<LibraryView>) {
        val ids = views.map { it.id }.toSet()
        set(state.value.without { it is Tab.View && it.id !in ids })
    }

    fun replaceAll(route: Route) = set(NavState(entry(route)))

    private fun entry(route: Route) = BackStackEntry(route, scope)

    private fun set(nav: NavState) {
        val left = state.value.entries - nav.entries
        _state.value = nav
        val shown = nav.stack.last()
        nav.entries.forEach { it.isShown.value = it === shown }
        left.forEach { it.scope.cancel() }
    }
}
