package com.anthonyla.hotaru.presentation.connect

import com.anthonyla.hotaru.application.onFailure
import com.anthonyla.hotaru.application.onSuccess
import com.anthonyla.hotaru.application.ports.AccountStore
import com.anthonyla.hotaru.application.ports.DiscoveredServer
import com.anthonyla.hotaru.application.ports.NetworkDiscovery
import com.anthonyla.hotaru.application.ports.ServerStore
import com.anthonyla.hotaru.application.servers.AddServer
import com.anthonyla.hotaru.application.servers.OpenServer
import com.anthonyla.hotaru.application.servers.Opened
import com.anthonyla.hotaru.application.session.SessionManager
import com.anthonyla.hotaru.domain.Account
import com.anthonyla.hotaru.domain.Server
import com.anthonyla.hotaru.presentation.ScreenEffect
import com.anthonyla.hotaru.presentation.ViewModel
import com.anthonyla.hotaru.presentation.addServerMessage
import com.anthonyla.hotaru.presentation.userMessage
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first

data class ServerPickerState(
    val servers: List<Server> = emptyList(),
    val accounts: List<Account> = emptyList(),
    val discovered: List<DiscoveredServer> = emptyList(),
    val isDiscovering: Boolean = false,
    val address: String = "",
    val isBusy: Boolean = false,
    val error: String? = null,
) {
    val canConnect: Boolean
        get() = address.isNotBlank()

    val unsaved: List<DiscoveredServer>
        get() = discovered.filter { found -> servers.none { it.id.value == found.id } }

    fun discoveredAddress(server: Server): String? = discovered.firstOrNull { it.id == server.id.value }?.address

    fun lastAccountFor(server: Server): Account? = accounts.firstOrNull { it.serverId == server.id }
}

fun Server.removeLabel(): String = "Remove $name"

fun Server.removePrompt(): String = "Remove $name?"

sealed interface ServerPickerIntent {
    data class AddressChanged(val value: String) : ServerPickerIntent

    data object Connect : ServerPickerIntent

    data object CancelConnect : ServerPickerIntent

    data class ConnectDiscovered(val server: DiscoveredServer) : ServerPickerIntent

    data class Pick(val server: Server) : ServerPickerIntent

    data class Remove(val server: Server) : ServerPickerIntent

    data object Discover : ServerPickerIntent
}

@AssistedInject
class ServerPickerViewModel(
    @Assisted scope: CoroutineScope,
    servers: ServerStore,
    accounts: AccountStore,
    private val discovery: NetworkDiscovery,
    private val add: AddServer,
    private val open: OpenServer,
    private val sessions: SessionManager,
) : ViewModel<ServerPickerState, ServerPickerIntent>(ServerPickerState(), scope) {

    @AssistedFactory
    fun interface Factory {
        fun create(scope: CoroutineScope): ServerPickerViewModel
    }

    private val connecting = task { st, isRunning -> st.copy(isBusy = isRunning) }
    private val discovering = task { st, isRunning -> st.copy(isDiscovering = isRunning) }

    init {
        launch { servers.observeAll().collect { s -> update { it.copy(servers = s) } } }
        launch { accounts.observeAll().collect { a -> update { it.copy(accounts = a) } } }
        discover()
    }

    override fun onIntent(intent: ServerPickerIntent) {
        when (intent) {
            is ServerPickerIntent.AddressChanged -> update { it.copy(address = intent.value, error = null) }
            ServerPickerIntent.Connect -> if (current.canConnect) connect(current.address)
            ServerPickerIntent.CancelConnect -> connecting.cancel()
            is ServerPickerIntent.ConnectDiscovered -> connect(intent.server.address)
            is ServerPickerIntent.Pick -> pick(intent.server)
            is ServerPickerIntent.Remove -> launch { sessions.removeServer(intent.server) }
            ServerPickerIntent.Discover -> discover(clear = true)
        }
    }

    private fun discover(clear: Boolean = false) = discovering.launch {
        if (clear) update { it.copy(discovered = emptyList()) }
        discovery.discover().collect { found ->
            update { it.copy(discovered = (it.discovered + found).distinctBy(DiscoveredServer::id)) }
        }
    }

    private fun connect(address: String) = connecting.launch {
        update { it.copy(error = null) }
        add(address).onSuccess(::opened).onFailure { e -> update { it.copy(error = e.addServerMessage()) } }
    }

    private fun pick(server: Server) = connecting.launch {
        update { it.copy(error = null) }
        opened(
            open(server) {
                if (current.discoveredAddress(server) == null) discover()
                state.first { !it.isDiscovering || it.discoveredAddress(server) != null }.discoveredAddress(server)
            }
        )
    }

    private fun opened(opened: Opened) {
        when (opened) {
            is Opened.NeedsSignIn -> emit(ScreenEffect.SignIn(opened.server))
            is Opened.Failed -> update { it.copy(error = opened.error.userMessage()) }
            is Opened.SignedIn -> Unit
        }
    }
}
