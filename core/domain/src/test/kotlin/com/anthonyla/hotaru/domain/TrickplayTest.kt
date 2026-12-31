package com.anthonyla.hotaru.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class TrickplayTest {
    @Test
    fun `a position picks its thumbnail's sheet and cell, and the end of the video picks the last one`() {
        val sheets = listOf(OpaqueUrl("sheet0"), OpaqueUrl("sheet1"))
        val requested = mutableListOf<Int>()
        val trickplay =
            Trickplay(
                {
                    requested += it
                    sheets[it]
                },
                emptyMap(),
                columns = 10,
                perSheet = 100,
                count = 130,
                interval = 10.seconds.ticks,
                thumbnailWidth = 320,
                thumbnailHeight = 180,
            )

        assertEquals(emptyList(), requested)
        assertEquals(0, trickplay.thumbnailAt(Ticks(-1)).x)
        assertEquals(
            TrickplayThumbnail(sheets[0], emptyMap(), x = 3 * 320, y = 2 * 180, width = 320, height = 180),
            trickplay.thumbnailAt(235.seconds.ticks),
        )
        assertEquals(
            TrickplayThumbnail(sheets[1], emptyMap(), x = 9 * 320, y = 2 * 180, width = 320, height = 180),
            trickplay.thumbnailAt(30.minutes.ticks),
        )
        assertEquals(trickplay.thumbnailAt(30.minutes.ticks), trickplay.thumbnailAt(Ticks(Long.MAX_VALUE)))
        assertEquals(listOf(0, 1), requested)
    }
}
