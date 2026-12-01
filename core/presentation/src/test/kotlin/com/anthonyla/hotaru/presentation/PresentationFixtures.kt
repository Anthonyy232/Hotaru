package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.application.library.BrowseView
import com.anthonyla.hotaru.application.library.Search
import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.LibraryView
import com.anthonyla.hotaru.domain.Server
import com.anthonyla.hotaru.presentation.connect.SignInViewModel
import com.anthonyla.hotaru.presentation.library.DetailViewModel
import com.anthonyla.hotaru.presentation.library.HomeViewModel
import com.anthonyla.hotaru.presentation.library.LibraryViewViewModel
import com.anthonyla.hotaru.presentation.library.SearchViewModel
import com.anthonyla.hotaru.presentation.player.PlayerViewModel
import com.anthonyla.hotaru.testing.ApplicationHarness
import kotlinx.coroutines.test.TestScope

/** What the fake server's failures read as. */
internal const val OFFLINE_MESSAGE = "Can't reach the server: fake offline"

internal fun TestScope.playerViewModel(h: ApplicationHarness) = PlayerViewModel(backgroundScope, h.playback, h.stage, h.settings)

internal fun TestScope.shell(h: ApplicationHarness, player: PlayerViewModel = playerViewModel(h)) =
    AppShellModel(backgroundScope, h.sessions, h.restoreSession, h.loadViews, h.playback, h.realtime, h.stage, player)

internal fun TestScope.signInViewModel(h: ApplicationHarness, server: Server) =
    SignInViewModel(backgroundScope, server, h.connections, h.quickConnect, h.signIn, h.restoreSession)

internal fun TestScope.homeViewModel(h: ApplicationHarness) = HomeViewModel(backgroundScope, h.loadHome, h.userDataEvents, h.realtime, h.playback)

internal fun TestScope.detailViewModel(h: ApplicationHarness, id: ItemId) =
    DetailViewModel(backgroundScope, id, h.loadItemDetail, h.setFavorite, h.setPlayed, h.userDataEvents)

internal fun TestScope.libraryViewViewModel(h: ApplicationHarness, view: LibraryView) =
    LibraryViewViewModel(backgroundScope, view, BrowseView(h.sessions), h.settings, h.userDataEvents)

internal fun TestScope.searchViewModel(h: ApplicationHarness) = SearchViewModel(backgroundScope, Search(h.sessions), h.userDataEvents)
