package com.anthonyla.hotaru.application.session

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.Outcome
import jakarta.inject.Inject
import jakarta.inject.Singleton
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

private val FIRST_RETRY_DELAY = 1.seconds
private val LAST_RETRY_DELAY = 4.seconds

@Singleton
class Connectivity @Inject constructor() {
    private val _isOnline = MutableStateFlow(false)
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private val _reconnects = MutableStateFlow(0)
    internal val reconnects: StateFlow<Int> = _reconnects.asStateFlow()

    private var connectedSession: ActiveSession? = null

    suspend fun <T> retrying(request: suspend () -> Outcome<T>): Outcome<T> {
        var wait = FIRST_RETRY_DELAY
        while (true) {
            val result = request()
            if (
                result !is Outcome.Failure ||
                    result.error !is AppError.Network ||
                    !isOnline.value ||
                    wait > LAST_RETRY_DELAY
            )
                return result
            delay(wait)
            wait *= 2
        }
    }

    @Synchronized
    internal fun connected(session: ActiveSession) {
        if (connectedSession === session) {
            if (isOnline.value) return
            _reconnects.update { it + 1 }
        }
        connectedSession = session
        _isOnline.value = true
    }

    @Synchronized
    internal fun disconnected(session: ActiveSession) {
        if (connectedSession === session) _isOnline.value = false
    }
}
