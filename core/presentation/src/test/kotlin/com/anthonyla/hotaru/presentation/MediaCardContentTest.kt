package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.Series
import com.anthonyla.hotaru.domain.UserData
import com.anthonyla.hotaru.presentation.library.MediaCardContent
import kotlin.test.Test
import kotlin.test.assertEquals

class MediaCardContentTest {
    private fun badges(data: UserData?) =
        MediaCardContent.of(Series(ItemId("s"), "S", userData = data)).let { Triple(it.isFavorite, it.isPlayed, it.unplayedCount) }

    @Test
    fun `an item without user data shows no badges`() {
        assertEquals(Triple(false, false, null), badges(null))
    }

    @Test
    fun `nothing left to watch shows no count`() {
        assertEquals(Triple(false, true, null), badges(UserData(played = true, unplayedItemCount = 0)))
    }

    @Test
    fun `a played series still counts its new episodes`() {
        assertEquals(Triple(false, true, "3"), badges(UserData(played = true, unplayedItemCount = 3)))
    }
}
