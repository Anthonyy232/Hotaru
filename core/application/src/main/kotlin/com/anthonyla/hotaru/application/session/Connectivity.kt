package com.anthonyla.hotaru.application.session

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.Outcome
import jakarta.inject.Inject
import jakarta.inject.Singleton
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.time.Duration.Companion.seconds

private val FIRST_RETRY_DELAY = 1.seconds
private val LAST_RETRY_DELAY = 4.seconds

@Singleton
class Connectivity @Inject constructor() {
    private val _isOnline = MutableStateFlow(false)
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private val _generation = MutableStateFlow(0)

    /** Bumped by every connect but a session's first: data fetched in an older generation may have missed server events. */
    val generation: StateFlow<Int> = _generation.asStateFlow()

    private var connectedSession: ActiveSession? = null

    suspend fun <T> retrying(request: suspend () -> Outcome<T>): Outcome<T> {
        var wait = FIRST_RETRY_DELAY
        while (true) {
            val result = request()
            if (result !is Outcome.Failure || result.error !is AppError.Network || !isOnline.value || wait > LAST_RETRY_DELAY) return result
            delay(wait)
            wait *= 2
        }
    }

    @Synchronized
    internal fun connected(session: ActiveSession) {
        if (connectedSession === session) {
            if (isOnline.value) return
            _generation.update { it + 1 }
        }
        connectedSession = session
        _isOnline.value = true
    }

    @Synchronized
    internal fun disconnected(session: ActiveSession) {
        if (connectedSession === session) _isOnline.value = false
    }
}
