package com.anthonyla.hotaru.platform.quest

import com.anthonyla.hotaru.application.playback.UpNext
import com.anthonyla.hotaru.application.ports.PlayerState
import com.anthonyla.hotaru.domain.Environment
import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.MediaSegment
import com.anthonyla.hotaru.domain.MediaSegmentKind
import com.anthonyla.hotaru.domain.Movie
import com.anthonyla.hotaru.domain.ScreenGeometry
import com.anthonyla.hotaru.domain.StageState
import com.anthonyla.hotaru.domain.Ticks
import com.anthonyla.hotaru.presentation.ShellNotice
import com.anthonyla.hotaru.presentation.ShellState
import com.anthonyla.hotaru.presentation.player.PlayerUiState
import org.junit.jupiter.api.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CinemaPanelsTest {
    @Test
    fun `a hidden control bar still follows the screen while any other panel is visible`() {
        val stage = StageState(null, ScreenGeometry(3f, 1.8f), Environment.Dark)
        val player = PlayerUiState(stage = stage, playerState = PlayerState.Playing, showControls = false)
        val shell = ShellState()
        val intro = MediaSegment(MediaSegmentKind.Intro, Ticks.ZERO, Ticks.ofMillis(5000))
        val next = UpNext.StillWatching(Movie(ItemId("next"), "Next"))
        assertFalse(player.hasVisiblePanels(shell))
        assertTrue(player.copy(showControls = true).hasVisiblePanels(shell))
        assertTrue(player.copy(playerState = PlayerState.Buffering).hasVisiblePanels(shell))
        assertTrue(player.copy(activeSegment = intro).hasVisiblePanels(shell))
        assertTrue(player.copy(upNext = next).hasVisiblePanels(shell))
        assertTrue(player.hasVisiblePanels(shell.copy(starting = "Next")))
        assertTrue(player.hasVisiblePanels(shell.copy(notices = listOf(ShellNotice(null, "Message")))))
    }
}
