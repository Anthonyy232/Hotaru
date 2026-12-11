package com.anthonyla.hotaru.application.servers

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.ports.ServerConnectionFactory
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

    fun isServer(id: ServerId): Boolean = this is Jellyfin && info.id == id

    fun answersAsAnotherThan(id: ServerId): Boolean = when (this) {
        is Jellyfin -> info.id != id
        is TooOld -> info.id != id
        NotJellyfin -> true
        UntrustedCertificate, is Unreachable -> false
    }

    val error: AppError? get() = when (this) {
        is Jellyfin -> null
        is TooOld -> AppError.ServerIncompatible(info.version)
        NotJellyfin -> AppError.NotJellyfin
        UntrustedCertificate -> AppError.UntrustedCertificate
        is Unreachable -> cause
    }
}

class ServerProbe @Inject constructor(private val connections: ServerConnectionFactory) {
    suspend operator fun invoke(address: String): Probe = when (val answer = connections.publicServer(address).info()) {
        is Outcome.Success -> if (answer.value.version < ServerVersion.MINIMUM_SUPPORTED) Probe.TooOld(answer.value) else Probe.Jellyfin(answer.value)
        is Outcome.Failure -> when (answer.error) {
            AppError.NotJellyfin -> Probe.NotJellyfin
            AppError.UntrustedCertificate -> Probe.UntrustedCertificate
            else -> Probe.Unreachable(answer.error)
        }
    }
}
