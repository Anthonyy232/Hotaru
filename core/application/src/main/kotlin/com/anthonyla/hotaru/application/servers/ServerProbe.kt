package com.anthonyla.hotaru.application.servers

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.failure
import com.anthonyla.hotaru.application.ports.PublicServer
import com.anthonyla.hotaru.application.ports.ServerConnectionFactory
import com.anthonyla.hotaru.application.success
import com.anthonyla.hotaru.domain.Server
import com.anthonyla.hotaru.domain.ServerId
import com.anthonyla.hotaru.domain.ServerInfo
import com.anthonyla.hotaru.domain.ServerVersion
import jakarta.inject.Inject

sealed interface Probe {
    data class Jellyfin(val info: ServerInfo) : Probe

    data class TooOld(val info: ServerInfo) : Probe

    data object NotJellyfin : Probe

    data object UntrustedCertificate : Probe

    data class Unreachable(val cause: AppError) : Probe

    fun isServer(id: ServerId): Boolean = errorFor(id) == null

    fun errorFor(id: ServerId): AppError? = if (answersAsAnotherThan(id)) AppError.ServerChanged else error

    fun answersAsAnotherThan(id: ServerId): Boolean =
        when (this) {
            is Jellyfin -> info.id != id
            is TooOld -> info.id != id
            NotJellyfin -> true
            UntrustedCertificate,
            is Unreachable -> false
        }

    val error: AppError?
        get() =
            when (this) {
                is Jellyfin -> null
                is TooOld -> AppError.ServerIncompatible(info.version)
                NotJellyfin -> AppError.NotJellyfin
                UntrustedCertificate -> AppError.UntrustedCertificate
                is Unreachable -> cause
            }
}

class ServerProbe @Inject constructor(private val connections: ServerConnectionFactory) {
    suspend operator fun invoke(address: String): Probe = inspect(connections.publicServer(address))

    suspend fun verified(server: Server): Outcome<PublicServer> {
        val endpoint = connections.publicServer(server.baseUrl)
        val error = inspect(endpoint).errorFor(server.id)
        return error?.failure() ?: endpoint.success()
    }

    private suspend fun inspect(endpoint: PublicServer): Probe =
        when (val answer = endpoint.info()) {
            is Outcome.Success ->
                if (answer.value.version < ServerVersion.MINIMUM_SUPPORTED) Probe.TooOld(answer.value)
                else Probe.Jellyfin(answer.value)
            is Outcome.Failure ->
                when (answer.error) {
                    AppError.NotJellyfin -> Probe.NotJellyfin
                    AppError.UntrustedCertificate -> Probe.UntrustedCertificate
                    else -> Probe.Unreachable(answer.error)
                }
        }
}
