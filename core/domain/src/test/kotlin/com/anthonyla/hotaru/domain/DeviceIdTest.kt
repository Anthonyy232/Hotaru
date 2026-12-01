package com.anthonyla.hotaru.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class DeviceIdTest {
    @Test
    fun `per user ids are stable and distinct`() {
        val base = DeviceId("quest-abc")
        val a = base.forUser(UserId("u1"))
        assertEquals(a, base.forUser(UserId("u1")))
        assertNotEquals(a, base.forUser(UserId("u2")))
        assertNotEquals(a, base)
    }
}
