package com.anthonyla.hotaru.infra.jellyfin

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.ports.AccountGateway
import com.anthonyla.hotaru.application.ports.ClientInfo
import com.anthonyla.hotaru.application.ports.DeviceIdentity
import com.anthonyla.hotaru.application.ports.DiscoveredServer
import com.anthonyla.hotaru.application.ports.ImageUrlResolver
import com.anthonyla.hotaru.application.ports.LibraryGateway
import com.anthonyla.hotaru.application.ports.Logger
import com.anthonyla.hotaru.application.ports.NetworkDiscovery
import com.anthonyla.hotaru.application.ports.PlaybackGateway
import com.anthonyla.hotaru.application.ports.PublicServer
import com.anthonyla.hotaru.application.ports.RealtimeGateway
import com.anthonyla.hotaru.application.ports.ServerConnection
import com.anthonyla.hotaru.application.ports.ServerConnectionFactory
import com.anthonyla.hotaru.application.ports.UserDataGateway
import com.anthonyla.hotaru.domain.DeviceId
import com.anthonyla.hotaru.domain.Session
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.binding
import jakarta.inject.Singleton
import java.security.cert.CertificateException
import java.util.Locale
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.jellyfin.sdk.Jellyfin
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.HttpClientOptions
import org.jellyfin.sdk.api.client.exception.ApiClientException
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.exception.SecureConnectionException
import org.jellyfin.sdk.api.okhttp.OkHttpFactory
import org.jellyfin.sdk.api.sockets.SocketReconnectPolicy
import org.jellyfin.sdk.createJellyfin
import org.jellyfin.sdk.model.ClientInfo as SdkClientInfo
import org.jellyfin.sdk.model.DeviceInfo

private val SOCKET_PING_INTERVAL = 15.seconds
private val MAX_RECONNECT_DELAY = 30.seconds

/**
 * Sign-in runs on the anonymous client (base DeviceId); authenticated clients announce the per-user DeviceId. This
 * relies on the server rebinding the device record when a known token arrives with a new DeviceId.
 */
@Singleton
@ContributesBinding(AppScope::class, binding = binding<ServerConnectionFactory>())
@ContributesBinding(AppScope::class, binding = binding<NetworkDiscovery>())
class JellyfinConnectionFactory(
    identity: DeviceIdentity,
    client: ClientInfo,
    private val logger: Logger,
    okHttp: OkHttpClient,
) : ServerConnectionFactory, NetworkDiscovery {

    private val baseDevice =
        DeviceInfo(identity.baseDeviceId.value, identity.deviceName, listOf(Locale.getDefault().toLanguageTag()))

    private val jellyfin: Jellyfin = createJellyfin {
        clientInfo = SdkClientInfo(client.name, client.version)
        deviceInfo = baseDevice
        val factory = OkHttpFactory(okHttp.newBuilder().pingInterval(SOCKET_PING_INTERVAL.toJavaDuration()).build())
        apiClientFactory = factory
        socketConnectionFactory = factory
    }

    override fun addressCandidates(input: String): List<String> =
        jellyfin.discovery.getAddressCandidates(input).toList()

    override fun publicServer(baseUrl: String): PublicServer =
        JellyfinPublicServer(jellyfin.createApi(baseUrl = baseUrl, deviceInfo = baseDevice))

    override fun connect(baseUrl: String, session: Session): ServerConnection {
        val deviceId = DeviceId(baseDevice.id).forUser(session.account.userId)
        val api =
            jellyfin.createApi(
                baseUrl = baseUrl,
                accessToken = session.accessToken,
                deviceInfo = baseDevice.copy(id = deviceId.value),
                httpClientOptions =
                    HttpClientOptions(
                        socketReconnectPolicy =
                            SocketReconnectPolicy.ExponentialDelayReconnect(maxDelay = MAX_RECONNECT_DELAY)
                    ),
            )
        return JellyfinServerConnection(api, session, logger)
    }

    /** UDP broadcast discovery (port 7359). Works only when headset and server share an L2 network. */
    override fun discover(): Flow<DiscoveredServer> =
        jellyfin.discovery
            .discoverLocalServers()
            .map { DiscoveredServer(id = it.id, name = it.name, address = it.address) }
            .catch { e -> logger.warn(TAG, { "local discovery failed: ${e.message}" }, e) }

    companion object {
        private const val TAG = "Discovery"
    }
}

internal class JellyfinServerConnection(
    api: ApiClient,
    session: Session,
    logger: Logger,
) : ServerConnection {
    override val account: AccountGateway = JellyfinAccountGateway(api, session)
    override val library: LibraryGateway = JellyfinLibraryGateway(api)
    override val userData: UserDataGateway = JellyfinUserDataGateway(api)
    override val playback: PlaybackGateway = JellyfinPlaybackGateway(api, session)
    override val realtime: RealtimeGateway = JellyfinRealtimeGateway(api, logger)
    override val images: ImageUrlResolver = JellyfinImageUrlResolver(api)
}

internal fun mapSdkError(e: ApiClientException): AppError =
    when {
        e is InvalidStatusException ->
            when (e.status) {
                401 -> AppError.Unauthorized
                403 -> AppError.Forbidden
                404 -> AppError.NotFound
                else -> AppError.Network("HTTP ${e.status}")
            }
        e is SecureConnectionException && e.isCertificateRejected -> AppError.UntrustedCertificate
        else -> AppError.Network(e.message)
    }

// A plain HTTP port can also fail a TLS handshake.
private val SecureConnectionException.isCertificateRejected: Boolean
    get() =
        generateSequence(cause, Throwable::cause).any { it is CertificateException || it is SSLPeerUnverifiedException }

internal suspend fun <T> sdk(
    mapError: (ApiClientException) -> AppError = ::mapSdkError,
    block: suspend () -> T,
): Outcome<T> =
    withContext(Dispatchers.IO) {
        try {
            Outcome.Success(block())
        } catch (e: ApiClientException) {
            Outcome.Failure(mapError(e))
        } catch (e: CancellationException) {
            // CancellationException also matches the IllegalStateException catch below.
            throw e
        } catch (e: IllegalStateException) {
            Outcome.Failure(AppError.Network(e.message))
        } catch (e: IllegalArgumentException) {
            Outcome.Failure(AppError.Network(e.message))
        }
    }
