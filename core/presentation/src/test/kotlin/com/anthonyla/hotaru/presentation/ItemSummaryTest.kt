package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.Movie
import com.anthonyla.hotaru.domain.Person
import com.anthonyla.hotaru.presentation.library.ItemSummary
import com.anthonyla.hotaru.testing.Fixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ItemSummaryTest {
    @Test
    fun `the rating keeps its dot in a comma locale`() = inCommaLocale {
        assertEquals("★ 7.5", ItemSummary.of(Movie(ItemId("m"), "M", communityRating = 7.5f)).communityRating)
    }

    @Test
    fun `an episode leads with its series and its code, without a year`() {
        val summary = ItemSummary.of(Fixtures.episodes[1].copy(productionYear = 2022))
        assertEquals("Signal Lost", summary.title)
        assertEquals("Carrier", summary.episodeTitle)
        assertEquals("S01E02", summary.episodeCode)
        assertNull(summary.year)
    }

    @Test
    fun `a movie shows its year and its cast with their roles`() {
        val summary =
            ItemSummary.of(Movie(ItemId("m"), "M", productionYear = 2024, people = listOf(Person("Ada", "Pilot"))))
        assertEquals("2024", summary.year)
        assertEquals("Ada as Pilot", summary.cast)
    }
}
