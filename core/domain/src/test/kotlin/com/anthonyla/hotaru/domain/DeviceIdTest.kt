package com.anthonyla.hotaru.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class DeviceIdTest {
    @Test
    fun `a user's device id never changes and differs from another user's`() {
        val base = DeviceId("quest-abc")
        val a = base.forUser(UserId("u1"))
        // The server keys tokens by device id: a new derivation would sign everyone out.
        assertEquals(DeviceId("0353b55c-2128-3c35-a1f6-9065c919c381"), a)
        assertNotEquals(a, base.forUser(UserId("u2")))
    }
}
