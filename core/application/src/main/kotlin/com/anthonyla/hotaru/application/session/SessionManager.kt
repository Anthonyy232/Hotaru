package com.anthonyla.hotaru.application.session

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.failure
import com.anthonyla.hotaru.application.library.ItemCache
import com.anthonyla.hotaru.application.logFailure
import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.ports.AccountStore
import com.anthonyla.hotaru.application.ports.Logger
import com.anthonyla.hotaru.application.ports.SecureStore
import com.anthonyla.hotaru.application.ports.ServerConnection
import com.anthonyla.hotaru.application.ports.ServerConnectionFactory
import com.anthonyla.hotaru.application.ports.ServerStore
import com.anthonyla.hotaru.application.success
import com.anthonyla.hotaru.domain.Account
import com.anthonyla.hotaru.domain.Server
import com.anthonyla.hotaru.domain.ServerId
import com.anthonyla.hotaru.domain.Session
import com.anthonyla.hotaru.domain.UserId
import jakarta.inject.Inject
import jakarta.inject.Singleton
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Clock

class ActiveSession internal constructor(
    val server: Server,
    val account: Account,
    connection: ServerConnection,
    onUnauthorized: suspend (ActiveSession) -> Unit,
) {
    val connection: ServerConnection = SessionConnection(connection) { onUnauthorized(this) }
}

sealed interface SessionEvent {
    data class SignedIn(val session: ActiveSession) : SessionEvent
    /** Without [forgotAccount] the user is switching to another account on [server]. */
    data class SignedOut(val server: Server, val forgotAccount: Boolean) : SessionEvent
    /** The server rejected our token. Presentation shows the sign-in flow once. */
    data class Unauthorized(val server: Server) : SessionEvent
}

/** The only holder of authenticated gateways. Tokens live only in [SecureStore]. */
@Singleton
class SessionManager @Inject constructor(
    private val connections: ServerConnectionFactory,
    private val servers: ServerStore,
    private val accounts: AccountStore,
    private val secureStore: SecureStore,
    private val cache: ItemCache,
    private val clock: Clock,
    private val logger: Logger,
) {
    private val mutex = Mutex()
    private val _active = MutableStateFlow<ActiveSession?>(null)
    val active: StateFlow<ActiveSession?> = _active.asStateFlow()

    private val _events = MutableStateFlow<SessionEvent?>(null)
    val events: StateFlow<SessionEvent?> = _events.asStateFlow()

    suspend inline fun <T> withSession(block: (ActiveSession) -> Outcome<T>): Outcome<T> {
        val session = active.value ?: return AppError.Unauthorized.failure()
        return block(session)
    }

    suspend fun activate(server: Server, session: Session): ActiveSession = mutex.withLock {
        val now = clock.now()
        servers.upsert(server.copy(lastSeen = now))
        accounts.upsert(session.account, now)
        secureStore.write(tokenKey(server.id, session.account.userId), session.accessToken)
        signIn(server, session).also { logger.info(TAG) { "signed in on ${server.name}" } }
    }

    /** Rebuild a session from the stored token without a network call; validation happens in RestoreSession. */
    suspend fun restore(server: Server, account: Account): Outcome<ActiveSession> = mutex.withLock {
        val token = secureStore.read(tokenKey(server.id, account.userId)) ?: return AppError.Unauthorized.failure()
        signIn(server, Session(account, token)).success()
    }

    private fun signIn(server: Server, session: Session): ActiveSession =
        ActiveSession(server, session.account, connections.connect(server.baseUrl, session), ::onUnauthorized).also {
            _active.value = it
            _events.value = SessionEvent.SignedIn(it)
        }

    // Both end the screen that asked, which cancels its scope; local removal and revocation must still finish.
    suspend fun signOut(session: ActiveSession, forgetAccount: Boolean): Unit = withContext(NonCancellable) {
        val toRevoke = mutex.withLock {
            if (_active.value !== session) return@withContext
            // Switching user keeps the token for picking this account again.
            val forgotten = if (forgetAccount) listOfNotNull(forget(session.account)) else emptyList()
            _active.value = null
            _events.value = SessionEvent.SignedOut(session.server, forgetAccount)
            forgotten
        }
        revoke(session.server, toRevoke)
    }

    /** Forgets [server], every account saved under it and their tokens, here and on the server. A session on it ends. */
    suspend fun removeServer(server: Server): Unit = withContext(NonCancellable) {
        val toRevoke = mutex.withLock {
            val forgotten = accounts.observeAll().first().filter { it.serverId == server.id }.mapNotNull { forget(it) }
            servers.remove(server.id)
            if (_active.value?.server?.id == server.id) {
                _active.value = null
                _events.value = SessionEvent.SignedOut(server, forgotAccount = true)
            }
            forgotten
        }
        revoke(server, toRevoke)
    }

    /** Deletes [account] locally; returns its session for [revoke] when a token was stored. */
    private suspend fun forget(account: Account): Session? {
        val key = tokenKey(account.serverId, account.userId)
        val token = secureStore.read(key)
        secureStore.delete(key)
        accounts.remove(account.serverId, account.userId)
        cache.forget(account.serverId, account.userId)
        return token?.let { Session(account, it) }
    }

    /** Best effort and outside the lock: a dead server holds each call until its timeout. */
    private suspend fun revoke(server: Server, forgotten: List<Session>) {
        forgotten.forEach { connections.connect(server.baseUrl, it).account.logout().logFailure(logger, TAG, "logout") }
    }

    /** The server answered 401 for [session]'s token. Ignored when a newer sign-in already replaced it. */
    private suspend fun onUnauthorized(session: ActiveSession): Unit = mutex.withLock {
        val current = _active.value?.takeIf { it === session } ?: return
        secureStore.delete(tokenKey(current.server.id, current.account.userId))
        _active.value = null
        _events.value = SessionEvent.Unauthorized(current.server)
    }

    companion object {
        private const val TAG = "SessionManager"
        private fun tokenKey(serverId: ServerId, userId: UserId) = "token:${serverId.value}:${userId.value}"
    }
}
