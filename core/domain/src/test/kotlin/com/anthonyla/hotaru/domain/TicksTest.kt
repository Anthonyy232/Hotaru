package com.anthonyla.hotaru.domain

import kotlin.test.Test
import kotlin.test.assertEquals

class TicksTest {
    @Test
    fun `playback boundaries round up without delaying whole milliseconds`() {
        val at = Ticks.ofMillis(30_000)
        assertEquals(30_000L, at.ceilingMilliseconds)
        assertEquals(30_001L, (at + Ticks(1)).ceilingMilliseconds)
        assertEquals(30_000L, (at - Ticks(1)).ceilingMilliseconds)
        assertEquals(0L, Ticks(-1).ceilingMilliseconds)
    }
}
