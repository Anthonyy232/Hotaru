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
    /**
     * Asks every candidate at once, as one that never answers holds its probe for the whole connect timeout, and takes the
     * first in the SDK's order of preference that answers.
     */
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
            failures.maxBy { it.telling }.failure()
        }
        return found.map { (address, info) -> Server(id = info.id, name = info.name, baseUrl = address, lastSeen = clock.now()).also { servers.upsert(it) } }
    }

    private suspend fun probe(candidate: String): Outcome<Pair<String, ServerInfo>> = connections.publicServer(candidate).info().flatMap { info ->
        if (info.version < ServerVersion.MINIMUM_SUPPORTED) AppError.ServerIncompatible(info.version).failure() else (candidate.trimEnd('/') to info).success()
    }

    /** What the person can act on: something answered as Jellyfin, then something answered at all, beats silence. */
    private val AppError.telling: Int get() = when (this) {
        is AppError.ServerIncompatible -> 3
        AppError.UntrustedCertificate -> 2
        AppError.NotJellyfin -> 1
        else -> 0
    }
}
