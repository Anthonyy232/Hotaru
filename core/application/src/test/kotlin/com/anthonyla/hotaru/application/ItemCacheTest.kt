package com.anthonyla.hotaru.application

import com.anthonyla.hotaru.application.library.ItemCache
import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.MediaItem
import com.anthonyla.hotaru.domain.ServerId
import com.anthonyla.hotaru.domain.UserId
import com.anthonyla.hotaru.testing.FakeClock
import com.anthonyla.hotaru.testing.Fixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest

class ItemCacheTest {
    private val clock = FakeClock()
    private val cache = ItemCache(clock)
    private val item = Fixtures.auroraDrift
    private val server = ServerId("s1")
    private val otherServer = ServerId("s2")
    private val a = UserId("a")
    private val b = UserId("b")

    @Test
    fun `browsing many details evicts the least recently used item`() {
        val movies = List(129) { item.copy(id = ItemId("movie-$it")) }
        movies.take(128).forEach { cache.put(server, a, it) }
        assertEquals(movies.first(), cache.get(server, a, movies.first().id))
        cache.put(server, a, movies.last())
        assertNull(cache.get(server, a, movies[1].id))
        assertEquals(movies.first(), cache.get(server, a, movies.first().id))
        assertEquals(movies.last(), cache.get(server, a, movies.last().id))
    }

    @Test
    fun `an item is served for 10 minutes`() {
        cache.put(server, a, item)
        clock.advance(10.minutes - 1.seconds)
        assertEquals(item, cache.get(server, a, item.id))
        clock.advance(1.seconds)
        assertNull(cache.get(server, a, item.id))
    }

    @Test
    fun `invalidating drops the items for every user of the server only`() {
        cache.put(server, a, item)
        cache.put(server, b, item)
        cache.put(otherServer, a, item)

        cache.invalidate(server, setOf(item.id))

        assertNull(cache.get(server, a, item.id))
        assertNull(cache.get(server, b, item.id))
        assertEquals(item, cache.get(otherServer, a, item.id))
    }

    @Test
    fun `a late response cannot overwrite a newer load after reconnect`() = runTest {
        val response = CompletableDeferred<Outcome<MediaItem>>()
        val old =
            async(start = CoroutineStart.UNDISPATCHED) { cache.getOrLoad(server, a, item.id) { response.await() } }
        cache.forget(server, a)
        val newer = item.copy(name = "Renamed")
        cache.getOrLoad(server, a, item.id) { newer.success() }
        response.complete(item.success())
        old.await()

        assertEquals(newer, cache.get(server, a, item.id))
    }

    @Test
    fun `forgetting a user leaves other users of the server`() {
        cache.put(server, a, item)
        cache.put(server, b, item)

        cache.forget(server, a)

        assertNull(cache.get(server, a, item.id))
        assertEquals(item, cache.get(server, b, item.id))
    }
}
