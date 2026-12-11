package com.anthonyla.hotaru.testing

import com.anthonyla.hotaru.application.auth.RestoreSession
import com.anthonyla.hotaru.application.auth.SignInWithPassword
import com.anthonyla.hotaru.application.auth.SignInWithQuickConnect
import com.anthonyla.hotaru.application.library.GetItem
import com.anthonyla.hotaru.application.library.ItemCache
import com.anthonyla.hotaru.application.library.LibraryViews
import com.anthonyla.hotaru.application.library.LoadHome
import com.anthonyla.hotaru.application.library.LoadItemDetail
import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.playback.PlaySession
import com.anthonyla.hotaru.application.playback.PlaybackCoordinator
import com.anthonyla.hotaru.application.playback.PlaybackRequest
import com.anthonyla.hotaru.application.playback.PreparePlayback
import com.anthonyla.hotaru.application.ports.DiscoveredServer
import com.anthonyla.hotaru.application.ports.NetworkDiscovery
import com.anthonyla.hotaru.application.realtime.RealtimeCoordinator
import com.anthonyla.hotaru.application.servers.AddServer
import com.anthonyla.hotaru.application.servers.OpenServer
import com.anthonyla.hotaru.application.servers.Opened
import com.anthonyla.hotaru.application.servers.ServerProbe
import com.anthonyla.hotaru.application.session.ActiveSession
import com.anthonyla.hotaru.application.session.Connectivity
import com.anthonyla.hotaru.application.session.SessionManager
import com.anthonyla.hotaru.application.stage.Stage
import com.anthonyla.hotaru.application.stage.ViewerPresence
import com.anthonyla.hotaru.application.userdata.SetFavorite
import com.anthonyla.hotaru.application.userdata.SetPlayed
import com.anthonyla.hotaru.application.userdata.UserDataEvents
import com.anthonyla.hotaru.domain.MediaItem
import com.anthonyla.hotaru.domain.Server
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.asFlow

class ApplicationHarness(scope: CoroutineScope) {
    val connections = FakeServerConnectionFactory()
    val fake = connections.server
    val servers = InMemoryServerStore()
    val accounts = InMemoryAccountStore()
    val secure = InMemorySecureStore()
    val settings = InMemorySettingsStore()
    val clock = FakeClock()
    val cache = ItemCache(clock)
    private val capabilities = FakeCapabilitiesProvider()
    val players = FakePlayerFactory()
    val stage = Stage(settings, scope)
    val presence = ViewerPresence(scope).apply { windowShown(true) }

    val sessions = SessionManager(connections, servers, accounts, secure, cache, clock, NoopLogger)
    val userDataEvents = UserDataEvents(cache, sessions)
    val signIn = SignInWithPassword(sessions, connections)
    val quickConnect = SignInWithQuickConnect(sessions, connections)
    val restoreSession = RestoreSession(sessions, servers, accounts, clock)
    var discovered: List<DiscoveredServer> = emptyList()
    var discoveries = 0
    val discovery = NetworkDiscovery { discoveries++; discovered.asFlow() }
    private val probe = ServerProbe(connections)
    val openServer = OpenServer(probe, discovery, servers, accounts, restoreSession, clock)
    val addServer = AddServer(connections, probe, servers, openServer, clock)
    val connectivity = Connectivity()
    val libraryViews = LibraryViews(sessions, connectivity, scope)
    val loadHome = LoadHome(sessions, libraryViews)
    val getItem = GetItem(sessions, cache)
    val loadItemDetail = LoadItemDetail(sessions, getItem)
    val setFavorite = SetFavorite(sessions, userDataEvents)
    val setPlayed = SetPlayed(sessions, userDataEvents)
    val prepare = PreparePlayback(capabilities, settings)
    val playback = PlaybackCoordinator(sessions, prepare, players, stage, presence, settings, userDataEvents, scope, NoopLogger)
    val realtime = RealtimeCoordinator(sessions, playback, cache, libraryViews, userDataEvents, connectivity, scope, NoopLogger)

    val active: ActiveSession get() = checkNotNull(sessions.active.value)

    suspend fun server(): Server = addServer("http://fake").getOrThrow().server

    suspend fun restoreLastUsed(): ActiveSession = when (val opened = openServer.lastUsed()) {
        is Opened.SignedIn -> opened.session
        else -> throw AssertionError("expected the last used account to be signed in, got $opened")
    }

    suspend fun signOut(forgetAccount: Boolean) = sessions.signOut(active, forgetAccount)

    suspend fun signedIn(): Server = server().also { signIn(it, "Quest", "quest").getOrThrow() }

    fun play(request: PlaybackRequest, queue: List<MediaItem> = emptyList()): PlaySession {
        playback.play(request, queue)
        return checkNotNull(playback.current.value?.takeIf { it.plan.item.id == request.item.id }) { "${request.item.name} didn't start" }
    }
}

fun <T> Outcome<T>.getOrThrow(): T = when (this) {
    is Outcome.Success -> value
    is Outcome.Failure -> throw AssertionError("expected success, got $error")
}
