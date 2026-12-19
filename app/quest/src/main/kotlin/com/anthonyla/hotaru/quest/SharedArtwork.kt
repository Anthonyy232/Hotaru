package com.anthonyla.hotaru.quest

import coil3.intercept.Interceptor
import coil3.request.ImageResult
import coil3.size.Size
import com.anthonyla.hotaru.domain.ImageRef
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap

internal class SharedArtwork : Interceptor {
    private val inFlight = ConcurrentHashMap<Pair<ImageRef, Size>, CompletableDeferred<Unit>>()

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val ref = chain.request.data as? ImageRef ?: return chain.proceed()
        val key = ref to chain.size
        val done = CompletableDeferred<Unit>()
        while (true) {
            val loading = inFlight.putIfAbsent(key, done) ?: break
            loading.await()
        }
        return try {
            chain.proceed()
        } finally {
            inFlight.remove(key)
            done.complete(Unit)
        }
    }
}
