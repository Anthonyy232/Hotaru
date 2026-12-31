package com.anthonyla.hotaru.domain

import kotlin.test.Test
import kotlin.test.assertEquals

class NextUpTest {
    private fun episode(season: Int, index: Int, played: Boolean = false) =
        Episode(
            ItemId("s${season}e$index"),
            "Episode $index",
            userData = UserData(isPlayed = played),
            indexNumber = index,
            parentIndexNumber = season,
        )

    @Test
    fun `next up is the first unwatched episode, specials last, and starts over once everything is watched`() {
        val special = episode(0, 1)
        val first = episode(1, 1, played = true)
        val second = episode(1, 2)
        val watched = episode(1, 2, played = true)
        assertEquals(second, listOf(special, first, second).nextUp())
        assertEquals(special, listOf(special, first, watched).nextUp())
        assertEquals(first, listOf(episode(0, 1, played = true), first, watched).nextUp())
    }
}
