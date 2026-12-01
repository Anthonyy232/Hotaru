package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.ports.PlaybackRefusal
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.Test

class UserMessageTest {
    @Test
    fun `each reason playback fails reads as its own sentence`() {
        val reasons = PlaybackRefusal.entries.map(AppError.PlaybackUnsupported::Refused) + listOf(
            AppError.PlaybackUnsupported.NotPlayable("Signal Lost"),
            AppError.PlaybackUnsupported.NoSource,
            AppError.PlaybackUnsupported.NoWayToPlay,
        )
        val messages = reasons.map { it.userMessage() }
        assertTrue(messages.none { it.isBlank() })
        assertEquals(messages.size, messages.distinct().size)
    }
}
