package com.anthonyla.hotaru.application

import com.anthonyla.hotaru.application.library.HomeRow
import com.anthonyla.hotaru.domain.UserData
import com.anthonyla.hotaru.testing.ApplicationHarness
import com.anthonyla.hotaru.testing.Fixtures
import com.anthonyla.hotaru.testing.getOrThrow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest

class LibraryTest {
    @Test
    fun `getting an item caches only that full fetch`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val aurora = Fixtures.auroraDrift.id
        assertTrue(h.loadHome().getOrThrow().any { row -> row.items.any { it.id == aurora } })
        h.fake.isOffline = true
        assertIs<Outcome.Failure>(h.loadItemDetail(aurora))
        h.fake.isOffline = false
        val first = h.loadItemDetail(aurora).getOrThrow().item
        h.fake.isOffline = true
        assertEquals(first, h.loadItemDetail(aurora).getOrThrow().item)
    }

    @Test
    fun `a watch update during a detail request prevents caching its old response`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val movie = Fixtures.auroraDrift
        h.fake.itemDelay = 1.seconds
        val detail = async(start = CoroutineStart.UNDISPATCHED) { h.loadItemDetail(movie.id) }

        val data = UserData(isPlayed = true)
        val updated = movie.copy(userData = data)
        h.userDataEvents.publish(h.active, mapOf(movie.id to data))
        assertEquals(movie, detail.await().getOrThrow().item)
        h.fake.items[movie.id] = updated

        assertEquals(updated, h.loadItemDetail(movie.id).getOrThrow().item)
    }

    @Test
    fun `a cached item never reaches another user of the server`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        h.loadItemDetail(Fixtures.auroraDrift.id).getOrThrow()
        h.signIn(server, "Guest", "guest").getOrThrow()
        h.fake.isOffline = true
        assertIs<Outcome.Failure>(h.loadItemDetail(Fixtures.auroraDrift.id))
    }

    @Test
    fun `a late detail response cannot refill a forgotten account's cache`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        val user = h.active.account.userId
        val id = Fixtures.auroraDrift.id
        h.fake.itemDelay = 1.seconds
        val detail = async(start = CoroutineStart.UNDISPATCHED) { h.loadItemDetail(id) }

        h.signOut(forgetAccount = true)
        h.signIn(server, "Guest", "guest").getOrThrow()

        assertEquals(AppError.Unauthorized, assertIs<Outcome.Failure>(detail.await()).error)
        assertNull(h.cache.get(server.id, user, id))
    }

    @Test
    fun `home opened immediately after sign-in shares the tab bar request`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        var fetches = 0
        h.fake.views = {
            fetches++
            Fixtures.views
        }
        h.signedIn()

        val home = h.loadHome().getOrThrow()

        assertTrue(home.any { it is HomeRow.Latest })
        assertEquals(1, fetches)
    }

    @Test
    fun `home keeps the rows that loaded when another row fails`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.fake.isNextUpFailing = true
        val rows = h.loadHome().getOrThrow()
        assertTrue(rows.none { it is HomeRow.NextUp })
        assertTrue(rows.any { it is HomeRow.Resume })
    }
}
