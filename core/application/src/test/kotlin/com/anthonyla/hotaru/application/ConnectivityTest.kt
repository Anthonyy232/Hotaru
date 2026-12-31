package com.anthonyla.hotaru.application

import com.anthonyla.hotaru.application.ports.ServerEvent
import com.anthonyla.hotaru.application.session.Loader
import com.anthonyla.hotaru.testing.ApplicationHarness
import com.anthonyla.hotaru.testing.getOrThrow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectivityTest {
    private suspend fun TestScope.socket(h: ApplicationHarness, up: Boolean) {
        h.fake.events.emit(ServerEvent.Connection(up))
        runCurrent()
    }

    private class Counted(val loader: Loader<Unit>, val requests: () -> Int)

    private fun TestScope.counted(h: ApplicationHarness, outcome: () -> Outcome<Unit>): Counted {
        var requests = 0
        val loader =
            Loader(backgroundScope, h.connectivity) {
                requests++
                outcome()
            }
        return Counted(loader) { requests }
    }

    @Test
    fun `online follows the socket, a reconnect counts but a session's first connect doesn't`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        runCurrent()

        socket(h, up = true)
        assertTrue(h.connectivity.isOnline.value)
        assertEquals(0, h.connectivity.reconnects.value)
        socket(h, up = true)
        assertEquals(0, h.connectivity.reconnects.value)
        socket(h, up = false)
        assertFalse(h.connectivity.isOnline.value)
        socket(h, up = true)
        assertEquals(1, h.connectivity.reconnects.value)

        h.signOut(forgetAccount = false)
        runCurrent()
        assertFalse(h.connectivity.isOnline.value)
        h.signIn(server, "Quest", "quest").getOrThrow()
        runCurrent()
        socket(h, up = true)
        assertEquals(1, h.connectivity.reconnects.value)
    }

    @Test
    fun `a network failure is retried a few times while online, and not at all while offline`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        var attempts = 0
        val offline: suspend () -> Outcome<Unit> = {
            attempts++
            AppError.Network("down").failure()
        }

        h.connectivity.retrying(offline)
        assertEquals(1, attempts)

        socket(h, up = true)
        attempts = 0
        h.connectivity.retrying(offline)
        assertEquals(4, attempts)

        attempts = 0
        h.connectivity.retrying {
            attempts++
            AppError.NotFound.failure()
        }
        assertEquals(1, attempts)
    }

    @Test
    fun `a load that failed before the first connect recovers on it`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        var isOffline = true
        val counted = counted(h) { if (isOffline) AppError.Network("down").failure() else Unit.success() }
        counted.loader.load()
        runCurrent()
        assertEquals(1, counted.requests())

        isOffline = false
        socket(h, up = true)
        assertEquals(2, counted.requests())
        socket(h, up = false)
        socket(h, up = true)
        assertEquals(3, counted.requests(), "a reconnect refreshes what loaded")
    }

    @Test
    fun `a load that succeeded is kept on the first connect and refreshed after a reconnect`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        val counted = counted(h) { Unit.success() }
        counted.loader.load()
        runCurrent()

        socket(h, up = true)
        assertEquals(1, counted.requests())
        socket(h, up = false)
        assertEquals(1, counted.requests())
        socket(h, up = true)
        assertEquals(2, counted.requests())
    }

    @Test
    fun `a reconnect replaces a request started before changes could be missed`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        socket(h, up = true)
        var value = "old"
        val received = mutableListOf<String>()
        val loader =
            Loader(backgroundScope, h.connectivity, onResult = { received += it.getOrThrow() }) {
                val snapshot = value
                delay(1.seconds)
                snapshot.success()
            }
        loader.load()
        runCurrent()
        socket(h, up = false)
        value = "new"
        socket(h, up = true)
        advanceTimeBy(2.seconds)
        assertEquals(listOf("new"), received)
    }

    @Test
    fun `a load that keeps failing while online stops retrying until the next connect`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        runCurrent()
        socket(h, up = true)
        val counted = counted(h) { AppError.Network("down").failure() }
        counted.loader.load()
        advanceTimeBy(60.seconds)
        runCurrent()
        assertEquals(4, counted.requests())

        socket(h, up = false)
        socket(h, up = true)
        advanceTimeBy(60.seconds)
        runCurrent()
        assertEquals(8, counted.requests())
    }
}
