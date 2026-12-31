package com.anthonyla.hotaru.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class DisplayTitlesTest {
    private val ep =
        Episode(
            id = ItemId("e1"),
            name = "Pilot",
            seriesName = "Signal Lost",
            indexNumber = 2,
            parentIndexNumber = 1,
        )

    @Test
    fun `episode code and title`() {
        assertEquals("S01E02", DisplayTitles.episodeCode(ep))
        assertEquals("S01E02 · Pilot", DisplayTitles.episodeTitle(ep))
        assertEquals("S01E02-03", DisplayTitles.episodeCode(ep.copy(indexNumberEnd = 3)))
        assertEquals("Signal Lost · S01E02", DisplayTitles.episodeContext(ep))
    }

    @Test
    fun `an episode without a season or number has no code and falls back to its names`() {
        val unnumbered = ep.copy(parentIndexNumber = null)
        assertNull(DisplayTitles.episodeCode(unnumbered))
        assertNull(DisplayTitles.episodeCode(ep.copy(indexNumber = null)))
        assertEquals("Pilot", DisplayTitles.episodeTitle(unnumbered))
        assertEquals("Signal Lost", DisplayTitles.episodeContext(unnumbered))
        assertNull(DisplayTitles.episodeContext(unnumbered.copy(seriesName = null)))
    }

    @Test
    fun `runtime and clock`() {
        assertEquals("1h 42m", DisplayTitles.runtime((102).minutes.ticks))
        assertEquals("48m", DisplayTitles.runtime(48.minutes.ticks))
        assertEquals("1m", DisplayTitles.runtime(30.seconds.ticks))
        assertEquals("1:02:03", DisplayTitles.clock((3723).seconds.ticks))
        assertEquals("42:10", DisplayTitles.clock((2530).seconds.ticks))
    }
}
