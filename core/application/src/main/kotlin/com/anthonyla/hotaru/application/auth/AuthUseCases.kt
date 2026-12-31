package com.anthonyla.hotaru.application.auth

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.failure
import com.anthonyla.hotaru.application.flatMap
import com.anthonyla.hotaru.application.onSuccess
import com.anthonyla.hotaru.application.ports.AccountStore
import com.anthonyla.hotaru.application.ports.QuickConnectCode
import com.anthonyla.hotaru.application.ports.QuickConnectState
import com.anthonyla.hotaru.application.ports.ServerStore
import com.anthonyla.hotaru.application.servers.ServerProbe
import com.anthonyla.hotaru.application.session.ActiveSession
import com.anthonyla.hotaru.application.session.SessionManager
import com.anthonyla.hotaru.application.success
import com.anthonyla.hotaru.domain.Server
import com.anthonyla.hotaru.domain.ServerId
import com.anthonyla.hotaru.domain.UserId
import jakarta.inject.Inject
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

private val QUICK_CONNECT_POLL_INTERVAL = 5.seconds

class SignInWithPassword @Inject constructor(private val sessions: SessionManager) {
    suspend operator fun invoke(server: Server, username: String, password: String): Outcome<ActiveSession> =
        sessions.authenticate(server) { it.authenticateByName(username.trim(), password) }
}

class SignInWithQuickConnect
@Inject
constructor(
    private val sessions: SessionManager,
    private val probe: ServerProbe,
) {
    suspend fun initiate(server: Server): Outcome<QuickConnectCode> =
        probe.verified(server).flatMap { it.quickConnectInitiate() }

    suspend operator fun invoke(server: Server, code: QuickConnectCode): Outcome<ActiveSession> {
        while (true) {
            when (val state = probe.verified(server).flatMap { it.quickConnectState(code.secret) }) {
                is Outcome.Failure -> if (state.error !is AppError.Network) return state
                is Outcome.Success ->
                    when (state.value) {
                        QuickConnectState.Pending -> Unit
                        QuickConnectState.Expired -> return AppError.QuickConnectExpired.failure()
                        QuickConnectState.Authorized -> {
                            currentCoroutineContext().ensureActive()
                            return sessions.authenticate(server) { it.authenticateWithQuickConnect(code.secret) }
                        }
                    }
            }
            delay(QUICK_CONNECT_POLL_INTERVAL)
        }
    }
}

class RestoreSession
@Inject
constructor(
    private val sessions: SessionManager,
    private val servers: ServerStore,
    private val accounts: AccountStore,
    private val scope: CoroutineScope,
) {
    suspend operator fun invoke(serverId: ServerId, userId: UserId): Outcome<ActiveSession> {
        val stored = accounts.get(serverId, userId) ?: return AppError.Unauthorized.failure()
        val server = servers.get(serverId) ?: return AppError.Unauthorized.failure()
        return sessions.restore(server, stored.account).flatMap { active ->
            val validation =
                scope.async(start = CoroutineStart.UNDISPATCHED) {
                    active.connection.account.currentUser().onSuccess { sessions.recordUse(active, it) }
                }
            if (!active.isConnected && !validation.isCompleted) return active.success()
            val me = validation.await()
            if (me is Outcome.Failure && (me.error == AppError.Unauthorized || me.error == AppError.ServerChanged)) me
            else active.success()
        }
    }
}
