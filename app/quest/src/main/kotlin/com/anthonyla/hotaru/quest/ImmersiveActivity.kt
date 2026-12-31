package com.anthonyla.hotaru.quest

import android.app.PendingIntent
import android.content.Intent
import androidx.compose.runtime.Composable
import com.anthonyla.hotaru.application.ports.Logger
import com.anthonyla.hotaru.application.stage.Stage
import com.anthonyla.hotaru.application.stage.ViewerPresence
import com.anthonyla.hotaru.platform.quest.QuestSceneHost
import com.anthonyla.hotaru.presentation.AppShellModel
import com.anthonyla.hotaru.presentation.player.PlayerViewModel
import com.anthonyla.hotaru.ui.kit.HotaruTheme
import com.anthonyla.hotaru.ui.screens.CinemaControls
import com.anthonyla.hotaru.ui.screens.CinemaControlsSize
import com.anthonyla.hotaru.ui.screens.CinemaStatus
import com.anthonyla.hotaru.ui.screens.CinemaStatusSize

class ImmersiveActivity : QuestSceneHost() {
    private val graph
        get() = (application as HotaruApp).graph

    override val stage: Stage
        get() = graph.stage

    override val viewer: ViewerPresence
        get() = graph.presence

    override val player: PlayerViewModel
        get() = graph.player

    override val shell: AppShellModel
        get() = graph.shell

    override val logger: Logger
        get() = graph.logger

    override val controlsPanelSize = CinemaControlsSize

    @Composable
    override fun ControlsPanel(recenter: () -> Unit) = HotaruTheme { CinemaControls(player, shell, recenter) }

    override val statusPanelSize = CinemaStatusSize

    @Composable override fun StatusPanel() = HotaruTheme { CinemaStatus(player) }

    /** Horizon OS hybrid-app hand-off: Home reopens the panel window from this pending intent. */
    override fun returnToWindow() {
        val panel =
            Intent(this, PanelActivity::class.java)
                .setAction(Intent.ACTION_MAIN)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(
                    "extra_launch_in_home_pending_intent",
                    PendingIntent.getActivity(
                        this,
                        0,
                        panel,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    ),
                )
        )
        finish()
    }
}
