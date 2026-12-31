package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.ports.PlaybackRefusal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UserMessageTest {
    @Test
    fun `each reason playback fails reads as its own sentence`() {
        val reasons =
            PlaybackRefusal.entries.map(AppError.PlaybackUnsupported::Refused) +
                listOf(
                    AppError.PlaybackUnsupported.NotPlayable("Signal Lost"),
                    AppError.PlaybackUnsupported.NoSource,
                    AppError.PlaybackUnsupported.NoWayToPlay,
                )
        val messages = reasons.map { it.userMessage() }
        assertTrue(messages.none { it.isBlank() })
        assertEquals(messages.size, messages.distinct().size)
    }

    @Test
    fun `adding a server blames the address, not a session or an item`() {
        assertEquals(
            "No Jellyfin server answers at that address. Check it, and that the server is running.",
            AppError.Network("Failed to connect").addServerMessage(),
        )
        assertEquals("That address isn't a Jellyfin server.", AppError.NotJellyfin.addServerMessage())
        assertEquals(
            "The headset doesn't trust the server's certificate.",
            AppError.UntrustedCertificate.addServerMessage(),
        )
    }

    @Test
    fun `a network detail ends the sentence with one full stop`() {
        assertEquals("Can't reach the server: timeout.", AppError.Network("timeout").userMessage())
        assertEquals(
            "Can't reach the server: Trust anchor for certification path not found.",
            AppError.Network("Trust anchor for certification path not found.").userMessage(),
        )
    }
}
