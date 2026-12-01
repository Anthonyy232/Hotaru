package com.anthonyla.hotaru.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class ResumePolicyTest {
    private fun movieAt(position: Ticks?, runtime: Ticks? = 100.minutes.ticks) =
        Movie(ItemId("m"), "Movie", runtime = runtime, userData = UserData(resumePosition = position))

    @Test
    fun `ignores tiny and near-end positions`() {
        assertNull(ResumePolicy.resumePoint(movieAt(10.seconds.ticks)))
        assertNull(ResumePolicy.resumePoint(movieAt(99.minutes.ticks)))
        assertEquals(40.minutes.ticks, ResumePolicy.resumePoint(movieAt(40.minutes.ticks)))
    }

    @Test
    fun `a clip no longer than the end guard, or of unknown length, resumes anywhere past the start`() {
        assertEquals(60.seconds.ticks, ResumePolicy.resumePoint(movieAt(60.seconds.ticks, runtime = 90.seconds.ticks)))
        assertEquals(99.minutes.ticks, ResumePolicy.resumePoint(movieAt(99.minutes.ticks, runtime = null)))
    }

    @Test
    fun `progress is the resume position's share of the runtime, and none without both or at the start`() {
        assertEquals(0.25f, ResumePolicy.progressFraction(movieAt(25.minutes.ticks)))
        assertNull(ResumePolicy.progressFraction(movieAt(Ticks.ZERO)))
        assertNull(ResumePolicy.progressFraction(movieAt(null)))
        assertNull(ResumePolicy.progressFraction(movieAt(25.minutes.ticks, runtime = null)))
    }
}
