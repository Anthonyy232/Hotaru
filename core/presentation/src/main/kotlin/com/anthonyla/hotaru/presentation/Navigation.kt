package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.LibraryView
import com.anthonyla.hotaru.domain.MediaItem
import com.anthonyla.hotaru.domain.Server
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlin.reflect.KClass
import kotlin.reflect.cast

sealed interface Route {
    data object ServerPicker : Route
    data class SignIn(val server: Server) : Route
    data object Home : Route
    data class View(val view: LibraryView) : Route
    data class Item(val itemId: ItemId) : Route
    data object Search : Route
    data object Settings : Route

    val isTopLevel: Boolean get() = this == Home || this == Search || this == Settings || this is View
}

val Route.tabKey: Any get() = if (this is Route.View) view.id else this

sealed interface ScreenEffect {
    data class OpenItem(val id: ItemId) : ScreenEffect
    data class Play(val item: MediaItem, val isFromStart: Boolean = false, val queue: List<MediaItem> = emptyList()) : ScreenEffect
    data class SignIn(val server: Server) : ScreenEffect
}

val List<BackStackEntry>.showsTabBar: Boolean get() = first().route == Route.Home

val List<BackStackEntry>.tabSelection: Route? get() = lastOrNull { it.route.isTopLevel }?.route

class BackStackEntry internal constructor(val route: Route, internal val scope: CoroutineScope) {
    var savedUi: Map<String, List<Any?>>? = null

    private var viewModel: ViewModel<*, *>? = null

    internal fun <VM : ViewModel<*, *>> viewModel(type: KClass<VM>, create: (CoroutineScope) -> VM): VM =
        type.cast(viewModel ?: create(scope).also { viewModel = it })
}

class BackStack(private val scope: CoroutineScope, initial: Route) {
    private val _stack = MutableStateFlow(listOf(entry(initial)))
    val stack: StateFlow<List<BackStackEntry>> = _stack.asStateFlow()
    private val parked = mutableMapOf<Any, List<BackStackEntry>>()

    fun push(route: Route) {
        if (stack.value.last().route != route) set(stack.value + entry(route))
    }

    fun pop() {
        if (stack.value.size > 1) set(stack.value.dropLast(1))
    }

    fun openTopLevel(route: Route) {
        val root = stack.value.first()
        val above = stack.value.drop(1)
        val tab = above.firstOrNull()?.takeIf { it.route.isTopLevel }
        val current = (tab ?: root).route.tabKey
        if (current != route.tabKey) parked[current] = above
        val opened = when {
            current == route.tabKey -> listOfNotNull(tab)
            route == root.route -> parked.remove(route.tabKey).orEmpty()
            else -> parked.remove(route.tabKey) ?: listOf(entry(route))
        }
        set(listOf(root) + opened)
    }

    fun dropTabsMissingFrom(views: List<LibraryView>) {
        val ids = views.map { it.id }.toSet()
        val gone = parked.keys.filter { it is ItemId && it !in ids }
        gone.forEach { key -> parked.remove(key)?.forEach { it.scope.cancel() } }
    }

    fun replaceAll(route: Route) {
        val tabs = parked.values.flatten()
        parked.clear()
        set(listOf(entry(route)))
        tabs.forEach { it.scope.cancel() }
    }

    private fun entry(route: Route) =
        BackStackEntry(route, CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job])))

    private fun set(entries: List<BackStackEntry>) {
        val left = stack.value - entries.toSet() - parked.values.flatten().toSet()
        _stack.value = entries
        left.forEach { it.scope.cancel() }
    }
}
