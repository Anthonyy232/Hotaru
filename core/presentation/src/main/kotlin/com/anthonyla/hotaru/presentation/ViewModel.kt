package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.ports.PlaybackRefusal
import com.anthonyla.hotaru.application.session.Connectivity
import com.anthonyla.hotaru.application.session.Loader
import com.anthonyla.hotaru.domain.ServerVersion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

abstract class ViewModel<State, Intent>(initial: State, private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(initial)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _effects = MutableSharedFlow<ScreenEffect>(extraBufferCapacity = 16)
    val effects: SharedFlow<ScreenEffect> = _effects.asSharedFlow()

    protected val current: State
        get() = _state.value

    protected val isShown: Flow<Boolean>
        get() = scope.coroutineContext[Shown]?.isShown ?: flowOf(true)

    protected fun update(transform: (State) -> State) = _state.update(transform)

    protected fun emit(effect: ScreenEffect) {
        _effects.tryEmit(effect)
    }

    protected fun launch(block: suspend CoroutineScope.() -> Unit): Job = scope.launch(block = block)

    protected fun task(running: (State, Boolean) -> State): Task =
        Task(scope) { isRunning -> update { running(it, isRunning) } }

    protected fun <T> loader(
        connectivity: Connectivity,
        reloadsStale: Boolean = true,
        isShown: Flow<Boolean> = this.isShown,
        onStart: (isSilent: Boolean) -> Unit,
        onResult: (Outcome<T>) -> Unit,
        request: suspend () -> Outcome<T>,
    ): Loader<T> = Loader(scope, connectivity, reloadsStale, isShown, onStart, onResult, request)

    abstract fun onIntent(intent: Intent)
}

class Task internal constructor(private val scope: CoroutineScope, private val onRunning: (Boolean) -> Unit) {
    private var job: Job? = null

    val isRunning: Boolean
        get() = job != null

    fun launch(block: suspend CoroutineScope.() -> Unit) {
        if (job != null) return
        onRunning(true)
        val launched = scope.launch(block = block)
        job = launched
        launched.invokeOnCompletion { if (job === launched) settle() }
    }

    fun cancel() {
        job?.cancel() ?: return
        settle()
    }

    private fun settle() {
        job = null
        onRunning(false)
    }
}

fun AppError.userMessage(): String =
    when (this) {
        is AppError.Network -> "Can't reach the server" + (message?.let { ": ${it.removeSuffix(".")}" } ?: "") + "."
        AppError.Unauthorized -> "You've been signed out. Sign in again."
        AppError.QuickConnectExpired -> "The Quick Connect code expired. Use Quick Connect again for a new code."
        AppError.Forbidden -> "You don't have access to this."
        AppError.NotFound -> "That item is no longer on the server."
        AppError.ServerChanged ->
            "A different server answered at this address. Check the saved server address and try again."
        AppError.NotJellyfin -> "That address isn't a Jellyfin server."
        AppError.UntrustedCertificate -> "The headset doesn't trust the server's certificate."
        is AppError.ServerIncompatible ->
            "This server is too old: Jellyfin ${ServerVersion.MINIMUM_SUPPORTED} or newer is needed (found $found)."
        AppError.BadAddress -> "Couldn't understand that address."
        is AppError.PlaybackUnsupported.NotPlayable -> "$itemName can't be played."
        is AppError.PlaybackUnsupported.Refused ->
            when (reason) {
                PlaybackRefusal.NotAllowed -> "This account isn't allowed to play this."
                PlaybackRefusal.NoCompatibleStream -> "The server has no stream this headset can play."
                PlaybackRefusal.RateLimitExceeded -> "The server is at its stream limit."
            }
        AppError.PlaybackUnsupported.NoSource -> "The server has no playable source for this."
        AppError.PlaybackUnsupported.NoWayToPlay -> "The server offered no way to play this."
    }

fun AppError.addServerMessage(): String =
    when (this) {
        is AppError.Network -> "No Jellyfin server answers at that address. Check it, and that the server is running."
        else -> userMessage()
    }
