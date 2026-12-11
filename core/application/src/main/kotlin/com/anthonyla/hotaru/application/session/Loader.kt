package com.anthonyla.hotaru.application.session

import com.anthonyla.hotaru.application.Outcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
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
    private class Settled<T>(val outcome: Outcome<T>, val reconnects: Int)

    private var running: Deferred<Outcome<T>>? = null
    private var settled: Settled<T>? = null

    private val isLoading: Boolean get() = running?.isActive == true

    init {
        scope.launch {
            combine(isShown, connectivity.isOnline, connectivity.reconnects, ::Triple).collect { (isShown, isOnline, reconnects) ->
                if (isShown && isOnline && !isLoading && settled?.isStale(reconnects) == true) refresh()
            }
        }
    }

    fun load() = start(isSilent = false)

    fun refresh() = start(isSilent = settled?.outcome is Outcome.Success)

    fun clear() {
        running?.cancel()
        settled = null
    }

    suspend fun fresh(): Outcome<T> {
        if (!isLoading && settled?.isStale(connectivity.reconnects.value) != false) refresh()
        while (true) {
            val current = checkNotNull(running)
            try {
                return current.await()
            } catch (e: CancellationException) {
                if (running === current) throw e
            }
        }
    }

    private fun Settled<T>.isStale(current: Int) = outcome is Outcome.Failure || reloadsStale && reconnects < current

    private fun start(isSilent: Boolean) {
        running?.cancel()
        onStart(isSilent)
        running = scope.async {
            connectivity.retrying(request).also {
                settled = Settled(it, connectivity.reconnects.value)
                onResult(it)
            }
        }
    }
}
