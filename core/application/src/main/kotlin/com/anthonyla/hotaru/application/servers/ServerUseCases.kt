package com.anthonyla.hotaru.application.servers

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.auth.RestoreSession
import com.anthonyla.hotaru.application.failure
import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.ports.AccountStore
import com.anthonyla.hotaru.application.ports.NetworkDiscovery
import com.anthonyla.hotaru.application.ports.ServerConnectionFactory
import com.anthonyla.hotaru.application.ports.ServerStore
import com.anthonyla.hotaru.application.session.ActiveSession
import com.anthonyla.hotaru.application.success
import com.anthonyla.hotaru.domain.Server
import com.anthonyla.hotaru.domain.ServerId
import com.anthonyla.hotaru.domain.ServerInfo
import jakarta.inject.Inject
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlin.time.Clock

sealed interface Opened {
    val server: Server

    data class SignedIn(val session: ActiveSession) : Opened {
        override val server: Server get() = session.server
    }

    data class NeedsSignIn(override val server: Server) : Opened
}

class AddServer @Inject constructor(
    private val connections: ServerConnectionFactory,
    private val probe: ServerProbe,
    private val servers: ServerStore,
    private val open: OpenServer,
    private val clock: Clock,
) {
    suspend operator fun invoke(input: String): Outcome<Opened> {
        val candidates = connections.addressCandidates(input.trim())
        if (candidates.isEmpty()) return AppError.BadAddress.failure()
        val (address, info) = when (val found = find(candidates)) {
            is Outcome.Success -> found.value
            is Outcome.Failure -> return found
        }
        servers.get(info.id)?.let { return open(it, hint = address).success() }
        val added = Server(id = info.id, name = info.name, baseUrl = address, lastSeen = clock.now())
        servers.upsert(added)
        return Opened.NeedsSignIn(added).success()
    }

    private suspend fun find(candidates: List<String>): Outcome<Pair<String, ServerInfo>> = coroutineScope {
        val probes = candidates.map { candidate -> async { candidate.trimEnd('/') to probe(candidate) } }
        val failures = mutableListOf<AppError>()
        for (pending in probes) {
            val (address, answer) = pending.await()
            if (answer is Probe.Jellyfin) {
                probes.forEach { it.cancel() }
                return@coroutineScope (address to answer.info).success()
            }
            failures += checkNotNull(answer.error)
        }
        failures.maxBy { it.usefulnessToShow }.failure()
    }

    private val AppError.usefulnessToShow: Int get() = when (this) {
        is AppError.ServerIncompatible -> 3
        AppError.UntrustedCertificate -> 2
        AppError.NotJellyfin -> 1
        else -> 0
    }
}

class OpenServer @Inject constructor(
    private val probe: ServerProbe,
    private val discovery: NetworkDiscovery,
    private val servers: ServerStore,
    private val accounts: AccountStore,
    private val restore: RestoreSession,
    private val clock: Clock,
) {
    suspend operator fun invoke(server: Server, hint: String? = null): Opened = open(server, hint, searchesNetwork = true)

    suspend fun lastUsed(): Opened? {
        val account = accounts.lastUsed() ?: return null
        return servers.get(account.serverId)?.let { open(it, hint = null, searchesNetwork = false) }
    }

    private suspend fun open(server: Server, hint: String?, searchesNetwork: Boolean): Opened {
        val located = locate(server, hint, searchesNetwork)
        val account = accounts.observeAll().first().firstOrNull { it.serverId == located.id } ?: return Opened.NeedsSignIn(located)
        return when (val restored = restore(located.id, account.userId)) {
            is Outcome.Success -> Opened.SignedIn(restored.value)
            is Outcome.Failure -> Opened.NeedsSignIn(located)
        }
    }

    private suspend fun locate(server: Server, hint: String?, searchesNetwork: Boolean): Server = coroutineScope {
        val atSaved = async { probe(server.baseUrl) }
        val elsewhere = (hint ?: if (searchesNetwork) discovered(server.id) else null)?.trimEnd('/')?.takeIf { it != server.baseUrl }
        if (elsewhere == null) {
            atSaved.cancel()
            return@coroutineScope server
        }
        val saved = atSaved.await()
        when {
            saved.isServer(server.id) -> server
            server.baseUrl.isHttps && !elsewhere.isHttps && !saved.answersAsAnotherThan(server.id) -> server
            !probe(elsewhere).isServer(server.id) -> server
            else -> server.copy(baseUrl = elsewhere, lastSeen = clock.now()).also { servers.upsert(it) }
        }
    }

    private suspend fun discovered(id: ServerId): String? = discovery.discover().firstOrNull { it.id == id.value }?.address

    private val String.isHttps: Boolean get() = startsWith("https://", ignoreCase = true)
}
