package com.anthonyla.hotaru.application

import com.anthonyla.hotaru.application.library.HomeRow
import com.anthonyla.hotaru.testing.ApplicationHarness
import com.anthonyla.hotaru.testing.Fixtures
import com.anthonyla.hotaru.testing.getOrThrow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class LibraryTest {
    @Test
    fun `getting an item caches only that full fetch`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val aurora = Fixtures.auroraDrift.id
        assertTrue(h.loadHome().getOrThrow().any { row -> row.items.any { it.id == aurora } })
        h.fake.failNetwork = true
        assertIs<Outcome.Failure>(h.getItem(aurora))
        h.fake.failNetwork = false
        val first = h.getItem(aurora).getOrThrow()
        h.fake.failNetwork = true
        assertEquals(first, h.getItem(aurora).getOrThrow())
    }

    @Test
    fun `a cached item never reaches another user of the server`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        h.getItem(Fixtures.auroraDrift.id).getOrThrow()
        h.signIn(server, "Guest", "guest").getOrThrow()
        h.fake.failNetwork = true
        assertIs<Outcome.Failure>(h.getItem(Fixtures.auroraDrift.id))
    }

    @Test
    fun `home keeps the rows that loaded when another row fails`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.fake.failNextUp = true
        val rows = h.loadHome().getOrThrow()
        assertTrue(rows.none { it is HomeRow.NextUp })
        assertTrue(rows.any { it is HomeRow.Resume })
    }
}
