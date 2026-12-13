package com.anthonyla.hotaru.platform.quest

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class DevBridgeTest {
    @Test
    fun `a missing frame finishes the broadcast and a late frame cannot save`() = runTest {
        val frame = CompletableDeferred<Unit>()
        var finishes = 0
        var saved = false
        launchCapture({ finishes++ }) {
            frame.await()
            saved = true
        }
        testScheduler.advanceUntilIdle()
        assertEquals(1, finishes)
        frame.complete(Unit)
        testScheduler.advanceUntilIdle()
        assertFalse(saved)
        assertEquals(1, finishes)
    }

    @Test
    fun `unregistering before capture starts still finishes the broadcast`() = runTest {
        val job = Job()
        var finishes = 0
        CoroutineScope(coroutineContext + job).launchCapture({ finishes++ }) { error("capture started") }
        job.cancel()
        testScheduler.advanceUntilIdle()
        assertEquals(1, finishes)
    }

    @Test
    fun `the broadcast stays open until saving completes`() = runTest {
        var finishes = 0
        launchCapture({ finishes++ }) { assertEquals(0, finishes) }
        testScheduler.advanceUntilIdle()
        assertEquals(1, finishes)
    }
}
