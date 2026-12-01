package com.anthonyla.hotaru.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ServerVersionTest {
    @Test
    fun `parses and compares`() {
        assertEquals(ServerVersion(12, 2, 0), ServerVersion.parse("12.2"))
        assertEquals(ServerVersion(10, 11, 11), ServerVersion.parse("10.11.11"))
        assertTrue(ServerVersion.parse("12.0.0")!! >= ServerVersion.MINIMUM_SUPPORTED)
        assertTrue(ServerVersion.parse("10.11.11")!! < ServerVersion.MINIMUM_SUPPORTED)
        assertNull(ServerVersion.parse("nope"))
    }
}
