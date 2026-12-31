package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.application.library.BrowseView
import com.anthonyla.hotaru.application.library.Search
import com.anthonyla.hotaru.application.ports.NetworkDiscovery
import com.anthonyla.hotaru.application.ports.ServerEvent
import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.LibraryView
import com.anthonyla.hotaru.domain.Server
import com.anthonyla.hotaru.presentation.connect.ServerPickerViewModel
import com.anthonyla.hotaru.presentation.connect.SignInViewModel
import com.anthonyla.hotaru.presentation.library.DetailViewModel
import com.anthonyla.hotaru.presentation.library.HomeViewModel
import com.anthonyla.hotaru.presentation.library.LibraryViewIntent
import com.anthonyla.hotaru.presentation.library.LibraryViewViewModel
import com.anthonyla.hotaru.presentation.library.SearchViewModel
import com.anthonyla.hotaru.presentation.player.PlayerViewModel
import com.anthonyla.hotaru.testing.ApplicationHarness
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent

internal const val OFFLINE_MESSAGE = "Can't reach the server: fake offline."

internal suspend fun ApplicationHarness.socketReconnects() =
    listOf(true, false, true).forEach { fake.events.emit(ServerEvent.Connection(it)) }

internal fun TestScope.playerViewModel(h: ApplicationHarness) =
    PlayerViewModel(backgroundScope, h.playback, h.stage, h.settings)

internal fun TestScope.shell(h: ApplicationHarness, player: PlayerViewModel = playerViewModel(h)) =
    AppShellModel(
        backgroundScope,
        h.sessions,
        h.openServer,
        h.libraryViews,
        h.playback,
        h.realtime,
        h.stage,
        h.presence,
        player,
    )

@OptIn(ExperimentalCoroutinesApi::class)
internal fun TestScope.effectsOf(vm: ViewModel<*, *>): List<ScreenEffect> =
    mutableListOf<ScreenEffect>().also { effects ->
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.effects.toList(effects) }
    }

internal fun TestScope.serverPickerViewModel(
    h: ApplicationHarness,
    discovery: NetworkDiscovery = NetworkDiscovery { emptyFlow() },
) = ServerPickerViewModel(backgroundScope, h.servers, h.accounts, discovery, h.addServer, h.openServer, h.sessions)

internal fun TestScope.signInViewModel(h: ApplicationHarness, server: Server) =
    SignInViewModel(backgroundScope, server, h.connections, h.quickConnect, h.signIn, h.restoreSession)

internal fun TestScope.homeViewModel(h: ApplicationHarness) =
    HomeViewModel(backgroundScope, h.loadHome, h.userDataEvents, h.realtime, h.connectivity, h.playback)

internal fun TestScope.detailViewModel(h: ApplicationHarness, id: ItemId, scope: CoroutineScope = backgroundScope) =
    DetailViewModel(scope, id, h.loadItemDetail, h.setFavorite, h.setPlayed, h.userDataEvents, h.connectivity)

internal fun TestScope.libraryViewViewModel(h: ApplicationHarness, view: LibraryView) =
    LibraryViewViewModel(backgroundScope, view, BrowseView(h.sessions), h.settings, h.userDataEvents, h.connectivity)

internal fun TestScope.searchViewModel(h: ApplicationHarness) =
    SearchViewModel(backgroundScope, Search(h.sessions), h.userDataEvents, h.connectivity)

@OptIn(ExperimentalCoroutinesApi::class)
internal fun TestScope.scrollToEnd(vm: LibraryViewViewModel) {
    while (vm.state.value.nextIndex != null) {
        val page = vm.state.value
        vm.onIntent(LibraryViewIntent.Scrolled(page.items.lastIndex))
        runCurrent()
        check(vm.state.value.items.size > page.items.size) { "No items appended at index ${page.nextIndex}" }
    }
}
