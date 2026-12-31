package com.anthonyla.hotaru.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.anthonyla.hotaru.domain.ServerId
import com.anthonyla.hotaru.presentation.connect.ServerPickerIntent
import com.anthonyla.hotaru.presentation.connect.ServerPickerViewModel
import com.anthonyla.hotaru.presentation.connect.removeLabel
import com.anthonyla.hotaru.presentation.connect.removePrompt
import com.anthonyla.hotaru.ui.kit.ErrorLine
import com.anthonyla.hotaru.ui.kit.HotaruColors
import com.anthonyla.hotaru.ui.kit.HotaruDimens
import com.anthonyla.hotaru.ui.kit.HotaruShapes
import com.anthonyla.hotaru.ui.kit.IconAction
import com.anthonyla.hotaru.ui.kit.PrimaryTarget
import com.anthonyla.hotaru.ui.kit.Spinner
import com.anthonyla.hotaru.ui.kit.TextInput
import com.anthonyla.hotaru.ui.kit.Wordmark
import com.meta.spatial.uiset.button.PrimaryButton
import com.meta.spatial.uiset.button.SecondaryButton
import com.meta.spatial.uiset.theme.SpatialTheme
import com.meta.spatial.uiset.theme.icons.SpatialIcons
import com.meta.spatial.uiset.theme.icons.regular.Computer
import com.meta.spatial.uiset.theme.icons.regular.Trash
import com.meta.spatial.uiset.theme.icons.regular.WifiOn

@Composable
internal fun ServerPickerScreen(vm: ServerPickerViewModel) {
    val state by vm.state.collectAsState()
    var removing by remember { mutableStateOf<ServerId?>(null) }
    CenteredPane(maxWidth = 760.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(HotaruDimens.sm)) {
            Wordmark()
            Text(
                "Connect to your Jellyfin server",
                style = SpatialTheme.typography.body1,
                color = HotaruColors.TextSecondary,
            )
        }

        if (state.servers.isNotEmpty()) {
            Section("Your servers") {
                LazyColumn(
                    Modifier.heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(HotaruDimens.sm),
                ) {
                    items(state.servers, key = { it.id.value }) { server ->
                        if (removing == server.id) {
                            Tile {
                                ConfirmPrompt(
                                    server.removePrompt(),
                                    "Its saved accounts are signed out, here and on the server.",
                                    "Remove",
                                    onConfirm = { vm.onIntent(ServerPickerIntent.Remove(server)) },
                                    onCancel = { removing = null },
                                )
                            }
                        } else {
                            ListTile(
                                SpatialIcons.Regular.Computer,
                                server.name,
                                server.baseUrl,
                                enabled = !state.isBusy,
                                onClick = { vm.onIntent(ServerPickerIntent.Pick(server)) },
                            ) {
                                state.lastAccountFor(server)?.let {
                                    Text(
                                        it.name,
                                        style = SpatialTheme.typography.body2,
                                        color = HotaruColors.TextSecondary,
                                    )
                                }
                                IconAction(SpatialIcons.Regular.Trash, server.removeLabel()) { removing = server.id }
                            }
                        }
                    }
                }
            }
        }

        Section("Found on your network") {
            Column(verticalArrangement = Arrangement.spacedBy(HotaruDimens.sm)) {
                state.unsaved.forEach { d ->
                    ListTile(
                        icon = SpatialIcons.Regular.WifiOn,
                        title = d.name,
                        subtitle = d.address,
                        enabled = !state.isBusy,
                        onClick = { vm.onIntent(ServerPickerIntent.ConnectDiscovered(d)) },
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(HotaruDimens.targetGap),
                ) {
                    if (state.isDiscovering) {
                        Spinner()
                        Text(
                            "Looking for servers…",
                            style = SpatialTheme.typography.body1,
                            color = HotaruColors.TextSecondary,
                        )
                    } else {
                        if (state.unsaved.isEmpty())
                            Text(
                                "None found.",
                                style = SpatialTheme.typography.body1,
                                color = HotaruColors.TextSecondary,
                            )
                        SecondaryButton("Search again", { vm.onIntent(ServerPickerIntent.Discover) })
                    }
                }
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(HotaruDimens.targetGap),
        ) {
            TextInput(
                value = state.address,
                label = "Add a server",
                onValueChange = { vm.onIntent(ServerPickerIntent.AddressChanged(it)) },
                onSubmit = { vm.onIntent(ServerPickerIntent.Connect) },
                modifier = Modifier.weight(1f),
                placeholder = "192.168.1.10:8096 or https://jellyfin.example.com",
                keyboardType = KeyboardType.Uri,
            )
            if (state.isBusy) {
                Spinner()
                SecondaryButton("Cancel", { vm.onIntent(ServerPickerIntent.CancelConnect) })
            } else
                PrimaryTarget {
                    PrimaryButton("Connect", { vm.onIntent(ServerPickerIntent.Connect) }, isEnabled = state.canConnect)
                }
        }
        state.error?.let { ErrorLine(it) }
    }
}

@Composable
private fun ListTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    enabled: Boolean,
    onClick: () -> Unit,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Tile(Modifier.clickable(enabled = enabled, onClick = onClick)) {
        Icon(icon, null, modifier = Modifier.size(HotaruDimens.icon))
        TileText(title, subtitle)
        trailing()
    }
}

@Composable
private fun Tile(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = HotaruDimens.hitTargetPrimary)
            .clip(HotaruShapes.group)
            .background(HotaruColors.Fill)
            .then(modifier)
            .padding(horizontal = HotaruDimens.lg, vertical = HotaruDimens.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(HotaruDimens.targetGap),
        content = content,
    )
}
