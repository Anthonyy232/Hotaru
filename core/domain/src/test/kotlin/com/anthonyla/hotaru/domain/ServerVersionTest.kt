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
        assertEquals(ServerVersion(12, 0, 0), ServerVersion.parse("12.0.0-beta.1"))
        assertEquals(ServerVersion(12, 0, 0), ServerVersion.parse("12"))
    }

    @Test
    fun `malformed components cannot shift the version`() {
        for (text in listOf("nope", "bad.12.0", "12.bad.4", "12..4", "12.", "12.3x.4", "2147483648.12.0")) {
            assertNull(ServerVersion.parse(text), text)
        }
    }
}
