package com.anthonyla.hotaru.application.session

import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.map
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

class Loader<T>(
    private val scope: CoroutineScope,
    private val connectivity: Connectivity,
    private val reloadsStale: Boolean = true,
    isShown: Flow<Boolean> = flowOf(true),
    private val onStart: (isSilent: Boolean) -> Unit = {},
    private val onResult: (Outcome<T>) -> Unit = {},
    private val request: suspend () -> Outcome<T>,
) {
    private class Load(val reconnects: Int, var succeeded: Boolean? = null)

    private var running: Deferred<Outcome<Unit>>? = null
    private var latest: Load? = null
    private val invalidated = MutableStateFlow(false)

    init {
        scope.launch {
            combine(isShown, connectivity.isOnline, connectivity.reconnects, invalidated) {
                    shown,
                    online,
                    reconnects,
                    dirty ->
                    shown && (dirty || online && latest?.isStale(reconnects) == true)
                }
                .collect { if (it) refresh() }
        }
    }

    fun load() = start(isSilent = false)

    fun refresh() = start(isSilent = latest?.succeeded == true)

    fun invalidate() {
        invalidated.value = true
    }

    fun clear() {
        invalidated.value = false
        running?.cancel()
        latest = null
    }

    internal suspend fun awaitFresh(): Outcome<Unit> {
        if (latest?.isStale(connectivity.reconnects.value) != false) refresh()
        while (true) {
            val current = checkNotNull(running)
            try {
                return current.await()
            } catch (e: CancellationException) {
                if (running === current) throw e
            }
        }
    }

    private fun Load.isStale(current: Int) = succeeded == false || reloadsStale && reconnects < current

    private fun start(isSilent: Boolean) {
        invalidated.value = false
        running?.cancel()
        val load = Load(connectivity.reconnects.value)
        latest = load
        onStart(isSilent)
        running = scope.async {
            val result = connectivity.retrying(request)
            ensureActive()
            load.succeeded = result is Outcome.Success
            onResult(result)
            result.map {}
        }
    }
}
