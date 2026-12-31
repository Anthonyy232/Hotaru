package com.anthonyla.hotaru.application.session

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.failure
import com.anthonyla.hotaru.application.flatMap
import com.anthonyla.hotaru.application.library.ItemCache
import com.anthonyla.hotaru.application.logFailure
import com.anthonyla.hotaru.application.ports.AccountStore
import com.anthonyla.hotaru.application.ports.Logger
import com.anthonyla.hotaru.application.ports.PublicServer
import com.anthonyla.hotaru.application.ports.SecureStore
import com.anthonyla.hotaru.application.ports.ServerConnection
import com.anthonyla.hotaru.application.ports.ServerConnectionFactory
import com.anthonyla.hotaru.application.ports.ServerStore
import com.anthonyla.hotaru.application.ports.SettingsStore
import com.anthonyla.hotaru.application.servers.ServerProbe
import com.anthonyla.hotaru.application.success
import com.anthonyla.hotaru.domain.Account
import com.anthonyla.hotaru.domain.Server
import com.anthonyla.hotaru.domain.ServerId
import com.anthonyla.hotaru.domain.Session
import com.anthonyla.hotaru.domain.UserId
import jakarta.inject.Inject
import jakarta.inject.Singleton
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private fun tokenKey(serverId: ServerId, userId: UserId) = "v1:token:${serverId.value}:${userId.value}"

class ActiveSession
internal constructor(
    val server: Server,
    val account: Account,
    initial: ServerConnection?,
    connect: suspend (ActiveSession) -> Outcome<ServerConnection>,
    onUnauthorized: suspend (ActiveSession) -> Unit,
) {
    private val transport = SessionConnection(initial, { connect(this) }) { onUnauthorized(this) }
    val connection: ServerConnection
        get() = transport

    internal val isConnected: Boolean
        get() = transport.isConnected
}

sealed interface SessionEvent {
    data class SignedIn(val session: ActiveSession) : SessionEvent

    data class SignedOut(val server: Server, val isAccountForgotten: Boolean) : SessionEvent

    data class ServerChanged(val server: Server) : SessionEvent

    data class Unauthorized(val server: Server) : SessionEvent
}

@Singleton
class SessionManager
@Inject
constructor(
    private val connections: ServerConnectionFactory,
    private val servers: ServerStore,
    private val accounts: AccountStore,
    private val settings: SettingsStore,
    private val secureStore: SecureStore,
    private val cache: ItemCache,
    private val clock: Clock,
    private val logger: Logger,
) {
    private val probe = ServerProbe(connections)
    private val mutex = Mutex()
    private val _active = MutableStateFlow<ActiveSession?>(null)
    val active: StateFlow<ActiveSession?> = _active.asStateFlow()

    private val _events = MutableStateFlow<SessionEvent?>(null)
    val events: StateFlow<SessionEvent?> = _events.asStateFlow()

    suspend inline fun <T> withSession(block: (ActiveSession) -> Outcome<T>): Outcome<T> {
        val session = active.value ?: return AppError.Unauthorized.failure()
        return block(session)
    }

    internal suspend fun authenticate(
        server: Server,
        exchange: suspend (PublicServer) -> Outcome<Session>,
    ): Outcome<ActiveSession> =
        probe
            .verified(server)
            .flatMap { endpoint ->
                currentCoroutineContext().ensureActive()
                exchange(endpoint)
            }
            .flatMap { session ->
                if (session.account.serverId != server.id) AppError.ServerChanged.failure()
                else activate(server, session).success()
            }

    suspend fun activate(server: Server, session: Session): ActiveSession = mutex.withLock {
        settings.load()
        val userId = session.account.userId
        val key = tokenKey(server.id, userId)
        val previousToken = secureStore.read(key)
        val previousAccount = accounts.get(server.id, userId)
        currentCoroutineContext().ensureActive()
        val now = clock.now()
        servers.upsert(server.copy(lastSeen = now))
        try {
                accounts.upsert(session.account, now)
                secureStore.write(key, session.accessToken)
                signIn(server, session, restoring = false)
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) {
                    if (previousToken == null) secureStore.delete(key) else secureStore.write(key, previousToken)
                    if (previousAccount == null) accounts.remove(server.id, userId)
                    else accounts.upsert(previousAccount.account, previousAccount.lastUsed)
                }
                throw cancelled
            }
            .also { logger.info(TAG) { "signed in on ${server.name}" } }
    }

    suspend fun restore(server: Server, account: Account): Outcome<ActiveSession> = mutex.withLock {
        val token = secureStore.read(tokenKey(server.id, account.userId)) ?: return AppError.Unauthorized.failure()
        settings.load()
        signIn(server, Session(account, token), restoring = true).success()
    }

    private suspend fun signIn(server: Server, session: Session, restoring: Boolean): ActiveSession {
        currentCoroutineContext().ensureActive()
        val initial = if (restoring) null else connections.connect(server.baseUrl, session)
        val active =
            ActiveSession(
                server,
                session.account,
                initial,
                { owner -> verifiedConnection(owner, session) },
                ::onUnauthorized,
            )
        _active.value = active
        _events.value = SessionEvent.SignedIn(active)
        return active
    }

    private suspend fun verifiedConnection(owner: ActiveSession, session: Session): Outcome<ServerConnection> {
        val server = owner.server
        val error = probe(server.baseUrl).errorFor(server.id)
        return mutex.withLock {
            if (_active.value !== owner) return AppError.Unauthorized.failure()
            if (error == AppError.ServerChanged) {
                _active.value = null
                _events.value = SessionEvent.ServerChanged(server)
            }
            if (error != null) return error.failure()
            connections.connect(server.baseUrl, session).success()
        }
    }

    internal suspend fun recordUse(owner: ActiveSession, account: Account) = mutex.withLock {
        if (_active.value === owner) accounts.upsert(account, clock.now())
    }

    suspend fun signOut(session: ActiveSession, forgetAccount: Boolean): Unit =
        withContext(NonCancellable) {
            val toRevoke = mutex.withLock {
                if (_active.value !== session) return@withContext
                val forgotten = if (forgetAccount) listOfNotNull(forget(session.account)) else emptyList()
                _active.value = null
                _events.value = SessionEvent.SignedOut(session.server, forgetAccount)
                forgotten
            }
            revoke(session.server, toRevoke)
        }

    suspend fun removeServer(server: Server): Unit =
        withContext(NonCancellable) {
            val toRevoke = mutex.withLock {
                val forgotten =
                    accounts.observeAll().first().filter { it.serverId == server.id }.mapNotNull { forget(it) }
                servers.remove(server.id)
                if (_active.value?.server?.id == server.id) {
                    _active.value = null
                    _events.value = SessionEvent.SignedOut(server, isAccountForgotten = true)
                }
                forgotten
            }
            revoke(server, toRevoke)
        }

    private suspend fun forget(account: Account): Session? {
        val key = tokenKey(account.serverId, account.userId)
        val token = secureStore.read(key)
        secureStore.delete(key)
        accounts.remove(account.serverId, account.userId)
        cache.forget(account.serverId, account.userId)
        return token?.let { Session(account, it) }
    }

    private suspend fun revoke(server: Server, forgotten: List<Session>) {
        if (forgotten.isEmpty() || !probe(server.baseUrl).isServer(server.id)) return
        forgotten.forEach { connections.connect(server.baseUrl, it).account.logout().logFailure(logger, TAG, "logout") }
    }

    private suspend fun onUnauthorized(session: ActiveSession): Unit = mutex.withLock {
        val current = _active.value?.takeIf { it === session } ?: return
        secureStore.delete(tokenKey(current.server.id, current.account.userId))
        _active.value = null
        _events.value = SessionEvent.Unauthorized(current.server)
    }

    companion object {
        private const val TAG = "SessionManager"
    }
}
