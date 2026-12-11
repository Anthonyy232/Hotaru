package com.anthonyla.hotaru.presentation.connect

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.auth.RestoreSession
import com.anthonyla.hotaru.application.auth.SignInWithPassword
import com.anthonyla.hotaru.application.auth.SignInWithQuickConnect
import com.anthonyla.hotaru.application.onFailure
import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.ports.PublicUser
import com.anthonyla.hotaru.application.ports.QuickConnectCode
import com.anthonyla.hotaru.application.ports.ServerConnectionFactory
import com.anthonyla.hotaru.domain.Server
import com.anthonyla.hotaru.presentation.userMessage
import com.anthonyla.hotaru.presentation.ViewModel
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

data class SignInState(
    val server: Server,
    val users: List<PublicUser> = emptyList(),
    val canUseQuickConnect: Boolean = false,
    val quickConnectCode: QuickConnectCode? = null,
    val selectedUser: PublicUser? = null,
    val username: String = "",
    val password: String = "",
    val showPassword: Boolean = false,
    val isBusy: Boolean = false,
    val error: String? = null,
    val loadError: String? = null,
) {
    val effectiveUsername: String get() = selectedUser?.name ?: username
    val canSubmit: Boolean get() = effectiveUsername.isNotBlank()

    val shownQuickConnectCode: QuickConnectCode? get() = quickConnectCode?.takeIf { !showPassword }
}

sealed interface SignInIntent {
    data object UseQuickConnect : SignInIntent
    data class SelectUser(val user: PublicUser) : SignInIntent
    data class UsernameChanged(val value: String) : SignInIntent
    data class PasswordChanged(val value: String) : SignInIntent
    data object UsePassword : SignInIntent
    data object Submit : SignInIntent
    data object Retry : SignInIntent
}

@AssistedInject
class SignInViewModel(
    @Assisted scope: CoroutineScope,
    @Assisted server: Server,
    connections: ServerConnectionFactory,
    private val quickConnect: SignInWithQuickConnect,
    private val signIn: SignInWithPassword,
    private val restore: RestoreSession,
) : ViewModel<SignInState, SignInIntent>(SignInState(server), scope) {

    @AssistedFactory
    fun interface Factory {
        fun create(scope: CoroutineScope, server: Server): SignInViewModel
    }

    private val publicServer = connections.publicServer(server.baseUrl)
    private var quickConnectJob: Job? = null
    private var loading: Job? = null

    init {
        load()
    }

    override fun onIntent(intent: SignInIntent) {
        when (intent) {
            SignInIntent.UseQuickConnect -> { update { it.copy(showPassword = false) }; beginQuickConnect() }
            is SignInIntent.SelectUser -> selectUser(intent.user)
            is SignInIntent.UsernameChanged -> update { it.copy(username = intent.value, selectedUser = null, error = null) }
            is SignInIntent.PasswordChanged -> update { it.copy(password = intent.value, error = null) }
            SignInIntent.UsePassword -> update { it.copy(showPassword = true) }
            SignInIntent.Submit -> if (current.canSubmit) submit()
            SignInIntent.Retry -> load()
        }
    }

    private fun load() {
        loading?.cancel()
        update { it.copy(loadError = null) }
        loading = launch {
            val (users, quickConnectEnabled) = coroutineScope {
                val users = async { publicServer.users() }
                val enabled = async { publicServer.quickConnectEnabled() }
                users.await() to enabled.await()
            }
            val failure = (users as? Outcome.Failure ?: quickConnectEnabled as? Outcome.Failure)?.error
            val enabled = quickConnectEnabled.getOrNull() == true
            update { it.copy(users = users.getOrNull() ?: it.users, canUseQuickConnect = enabled, loadError = failure?.userMessage()) }
            if (enabled && !current.showPassword) beginQuickConnect() else update { it.copy(showPassword = true) }
        }
    }

    private fun selectUser(user: PublicUser) {
        if (current.isBusy) return
        if (current.selectedUser?.id == user.id) {
            update { it.copy(selectedUser = null, error = null) }
            return
        }
        update { it.copy(selectedUser = user, showPassword = true, isBusy = true, error = null) }
        launch {
            when (restore(current.server.id, user.id)) {
                is Outcome.Success -> quickConnectJob?.cancel()
                is Outcome.Failure -> update { it.copy(isBusy = false) }
            }
        }
    }

    private fun beginQuickConnect() {
        quickConnectJob?.cancel()
        quickConnectJob = launch {
            when (val code = publicServer.quickConnectInitiate()) {
                is Outcome.Success -> {
                    update { it.copy(quickConnectCode = code.value, error = null) }
                    quickConnect(current.server, code.value).onFailure { e ->
                        update { it.copy(quickConnectCode = null, error = signInMessage(e)) }
                    }
                }
                is Outcome.Failure -> update { it.copy(showPassword = true, error = signInMessage(code.error)) }
            }
        }
    }

    private fun submit() {
        if (current.isBusy) return
        update { it.copy(isBusy = true, error = null) }
        launch {
            when (val r = signIn(current.server, current.effectiveUsername, current.password)) {
                is Outcome.Success -> quickConnectJob?.cancel()
                is Outcome.Failure -> update { it.copy(isBusy = false, error = signInMessage(r.error)) }
            }
        }
    }

    private fun signInMessage(error: AppError): String =
        if (error == AppError.Unauthorized) "Sign-in failed. Check the name and password." else error.userMessage()
}
