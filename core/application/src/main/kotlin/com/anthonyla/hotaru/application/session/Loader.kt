package com.anthonyla.hotaru.application.session

import com.anthonyla.hotaru.application.map
import com.anthonyla.hotaru.application.Outcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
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
    private class Settled(val succeeded: Boolean, val reconnects: Int)

    private var running: Deferred<Outcome<Unit>>? = null
    private var settled: Settled? = null
    private val invalidated = MutableStateFlow(false)

    private val isLoading: Boolean get() = running?.isActive == true

    init {
        scope.launch {
            combine(isShown, connectivity.isOnline, connectivity.reconnects, invalidated) { shown, online, reconnects, dirty ->
                shown && (dirty || online && !isLoading && settled?.isStale(reconnects) == true)
            }.collect { if (it) refresh() }
        }
    }

    fun load() = start(isSilent = false)

    fun refresh() = start(isSilent = settled?.succeeded == true)

    fun invalidate() { invalidated.value = true }

    fun clear() {
        invalidated.value = false
        running?.cancel()
        settled = null
    }

    internal suspend fun awaitFresh(): Outcome<Unit> {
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

    private fun Settled.isStale(current: Int) = !succeeded || reloadsStale && reconnects < current

    private fun start(isSilent: Boolean) {
        invalidated.value = false
        running?.cancel()
        onStart(isSilent)
        running = scope.async {
            val result = connectivity.retrying(request)
            settled = Settled(result is Outcome.Success, connectivity.reconnects.value)
            onResult(result)
            result.map { }
        }
    }
}
