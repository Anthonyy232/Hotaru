package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.Movie
import com.anthonyla.hotaru.presentation.library.ItemSummary
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.Test

class ItemSummaryTest {
    @Test
    fun `the rating keeps its dot in a comma locale`() {
        val default = Locale.getDefault()
        Locale.setDefault(Locale.GERMANY)
        try {
            assertEquals("★ 7.5", ItemSummary.of(Movie(ItemId("m"), "M", communityRating = 7.5f)).communityRating)
        } finally {
            Locale.setDefault(default)
        }
    }
}
