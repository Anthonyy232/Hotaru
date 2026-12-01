package com.anthonyla.hotaru.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class ResumePolicyTest {
    private fun movieAt(position: Ticks) = Movie(ItemId("m"), "Movie", runtime = 100.minutes.ticks, userData = UserData(resumePosition = position))

    @Test
    fun `ignores tiny and near-end positions`() {
        assertNull(ResumePolicy.resumePoint(movieAt(10.seconds.ticks)))
        assertNull(ResumePolicy.resumePoint(movieAt(99.minutes.ticks)))
        assertEquals(40.minutes.ticks, ResumePolicy.resumePoint(movieAt(40.minutes.ticks)))
    }
}
