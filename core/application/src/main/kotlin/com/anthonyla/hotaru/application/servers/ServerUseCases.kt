package com.anthonyla.hotaru.application.servers

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.failure
import com.anthonyla.hotaru.application.flatMap
import com.anthonyla.hotaru.application.map
import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.ports.ServerConnectionFactory
import com.anthonyla.hotaru.application.ports.ServerStore
import com.anthonyla.hotaru.application.success
import com.anthonyla.hotaru.domain.Server
import com.anthonyla.hotaru.domain.ServerInfo
import com.anthonyla.hotaru.domain.ServerVersion
import jakarta.inject.Inject
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlin.time.Clock

class AddServer @Inject constructor(private val connections: ServerConnectionFactory, private val servers: ServerStore, private val clock: Clock) {
    suspend operator fun invoke(input: String): Outcome<Server> {
        val candidates = connections.addressCandidates(input.trim())
        if (candidates.isEmpty()) return AppError.BadAddress.failure()
        val found = coroutineScope {
            val probes = candidates.map { candidate -> async { probe(candidate) } }
            val failures = mutableListOf<AppError>()
            for (probe in probes) {
                when (val result = probe.await()) {
                    is Outcome.Success -> {
                        probes.forEach { it.cancel() }
                        return@coroutineScope result
                    }
                    is Outcome.Failure -> failures += result.error
                }
            }
            failures.maxBy { it.usefulnessToShow }.failure()
        }
        return found.map { (address, info) -> Server(id = info.id, name = info.name, baseUrl = address, lastSeen = clock.now()).also { servers.upsert(it) } }
    }

    private suspend fun probe(candidate: String): Outcome<Pair<String, ServerInfo>> = connections.publicServer(candidate).info().flatMap { info ->
        if (info.version < ServerVersion.MINIMUM_SUPPORTED) AppError.ServerIncompatible(info.version).failure() else (candidate.trimEnd('/') to info).success()
    }

    private val AppError.usefulnessToShow: Int get() = when (this) {
        is AppError.ServerIncompatible -> 3
        AppError.UntrustedCertificate -> 2
        AppError.NotJellyfin -> 1
        else -> 0
    }
}

class RelocateServer @Inject constructor(private val connections: ServerConnectionFactory, private val servers: ServerStore, private val clock: Clock) {
    suspend operator fun invoke(server: Server, address: String): Server {
        val found = address.trimEnd('/')
        if (found == server.baseUrl) return server
        val atSaved = connections.publicServer(server.baseUrl).info()
        if (atSaved.getOrNull()?.id == server.id) return server
        if (server.baseUrl.isHttps && !found.isHttps && !atSaved.answeredAsAnotherServer) return server
        if (connections.publicServer(found).info().getOrNull()?.id != server.id) return server
        return server.copy(baseUrl = found, lastSeen = clock.now()).also { servers.upsert(it) }
    }

    private val String.isHttps: Boolean get() = startsWith("https://", ignoreCase = true)

    private val Outcome<ServerInfo>.answeredAsAnotherServer: Boolean
        get() = this is Outcome.Success || (this as Outcome.Failure).error == AppError.NotJellyfin
}
