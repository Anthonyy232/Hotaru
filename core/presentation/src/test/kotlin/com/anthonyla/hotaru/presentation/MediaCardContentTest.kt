package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.domain.DisplayTitles
import com.anthonyla.hotaru.domain.ImageRef
import com.anthonyla.hotaru.domain.ImageSet
import com.anthonyla.hotaru.domain.ImageType
import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.Movie
import com.anthonyla.hotaru.domain.Series
import com.anthonyla.hotaru.domain.UserData
import com.anthonyla.hotaru.presentation.library.MediaCardContent
import com.anthonyla.hotaru.testing.Fixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MediaCardContentTest {
    private fun badges(data: UserData?) =
        MediaCardContent.of(Series(ItemId("s"), "S", userData = data)).let { Triple(it.isFavorite, it.isPlayed, it.unplayedCount) }

    @Test
    fun `an item without user data shows no badges`() {
        assertEquals(Triple(false, false, null), badges(null))
    }

    @Test
    fun `nothing left to watch shows no count`() {
        assertEquals(Triple(false, true, null), badges(UserData(isPlayed = true, unplayedItemCount = 0)))
    }

    @Test
    fun `a played series still counts its new episodes`() {
        assertEquals(Triple(false, true, "3"), badges(UserData(isPlayed = true, unplayedItemCount = 3)))
    }

    @Test
    fun `an episode is placed in its series and a movie in its year, and only an episode still shows the code over it`() {
        val episode = Fixtures.episodes[1]
        val still = MediaCardContent.of(episode)
        assertEquals(DisplayTitles.episodeCode(episode), still.overlayCode)
        assertEquals(DisplayTitles.episodeContext(episode), still.subtitle)
        assertNull(MediaCardContent.of(episode, landscape = false).overlayCode)
        assertEquals("2024", MediaCardContent.of(Fixtures.auroraDrift).subtitle)
    }

    @Test
    fun `a landscape card prefers the thumb, then the poster, then the backdrop, and a poster card shows the poster`() {
        fun image(images: ImageSet, landscape: Boolean = true) = MediaCardContent.of(Movie(ItemId("m"), "M", images = images), landscape).image
        val primary = ImageRef(ItemId("m"), ImageType.Primary, "p")
        val backdrop = ImageRef(ItemId("m"), ImageType.Backdrop, "b")
        val thumb = ImageRef(ItemId("m"), ImageType.Thumb, "t")
        assertEquals(thumb, image(ImageSet(primary, backdrop, thumb)))
        assertEquals(primary, image(ImageSet(primary, backdrop)))
        assertEquals(backdrop, image(ImageSet(backdrop = backdrop)))
        assertEquals(primary, image(ImageSet(primary, backdrop, thumb), landscape = false))
    }
}
