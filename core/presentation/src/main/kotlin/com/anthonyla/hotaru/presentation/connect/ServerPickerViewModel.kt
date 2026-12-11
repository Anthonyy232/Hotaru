package com.anthonyla.hotaru.presentation.connect

import com.anthonyla.hotaru.application.auth.RestoreSession
import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.ports.AccountStore
import com.anthonyla.hotaru.application.ports.DiscoveredServer
import com.anthonyla.hotaru.application.ports.NetworkDiscovery
import com.anthonyla.hotaru.application.ports.ServerStore
import com.anthonyla.hotaru.application.servers.AddServer
import com.anthonyla.hotaru.application.servers.RelocateServer
import com.anthonyla.hotaru.application.session.SessionManager
import com.anthonyla.hotaru.domain.Account
import com.anthonyla.hotaru.domain.Server
import com.anthonyla.hotaru.presentation.ScreenEffect
import com.anthonyla.hotaru.presentation.addServerMessage
import com.anthonyla.hotaru.presentation.ViewModel
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

data class ServerPickerState(
    val servers: List<Server> = emptyList(),
    val accounts: List<Account> = emptyList(),
    val discovered: List<DiscoveredServer> = emptyList(),
    val isDiscovering: Boolean = false,
    val address: String = "",
    val isBusy: Boolean = false,
    val error: String? = null,
) {
    val canConnect: Boolean get() = address.isNotBlank()
    val unsaved: List<DiscoveredServer> get() = discovered.filter { found -> servers.none { it.id.value == found.id } }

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
    private val relocate: RelocateServer,
    private val restore: RestoreSession,
    private val sessions: SessionManager,
) : ViewModel<ServerPickerState, ServerPickerIntent>(ServerPickerState(), scope) {

    @AssistedFactory
    fun interface Factory {
        fun create(scope: CoroutineScope): ServerPickerViewModel
    }

    private var connecting: Job? = null
    private var discovering: Job? = null

    init {
        launch { servers.observeAll().collect { s -> update { it.copy(servers = s) } } }
        launch { accounts.observeAll().collect { a -> update { it.copy(accounts = a) } } }
        discover()
    }

    override fun onIntent(intent: ServerPickerIntent) {
        when (intent) {
            is ServerPickerIntent.AddressChanged -> update { it.copy(address = intent.value, error = null) }
            ServerPickerIntent.Connect -> if (current.canConnect) connect(current.address)
            ServerPickerIntent.CancelConnect -> {
                connecting?.cancel()
                update { it.copy(isBusy = false) }
            }
            is ServerPickerIntent.ConnectDiscovered -> connect(intent.server.address)
            is ServerPickerIntent.Pick -> if (!current.isBusy) pick(intent.server)
            is ServerPickerIntent.Remove -> launch { sessions.removeServer(intent.server) }
            ServerPickerIntent.Discover -> discover()
        }
    }

    private fun discover() {
        if (discovering?.isActive == true) return
        update { it.copy(discovered = emptyList(), isDiscovering = true) }
        discovering = launch {
            try {
                discovery.discover().collect { found ->
                    update { it.copy(discovered = (it.discovered + found).distinctBy(DiscoveredServer::id)) }
                }
            } finally {
                update { it.copy(isDiscovering = false) }
            }
        }
    }

    private fun connect(address: String) {
        if (current.isBusy) return
        update { it.copy(isBusy = true, error = null) }
        connecting = launch {
            when (val result = add(address)) {
                is Outcome.Success -> {
                    open(result.value)
                    update { it.copy(isBusy = false) }
                }
                is Outcome.Failure -> update { it.copy(isBusy = false, error = result.error.addServerMessage()) }
            }
        }
    }

    private fun pick(server: Server) {
        val found = current.discovered.firstOrNull { it.id == server.id.value }
        update { it.copy(isBusy = true, error = null) }
        connecting = launch {
            open(found?.let { relocate(server, it.address) } ?: server)
            update { it.copy(isBusy = false) }
        }
    }

    /** Adding a saved server again, as at a new address, resumes its account rather than asking for the password. */
    private suspend fun open(server: Server) {
        val last = current.lastAccountFor(server)
        if (last == null || restore(server.id, last.userId) is Outcome.Failure) emit(ScreenEffect.SignIn(server))
    }
}
