package com.anthonyla.hotaru.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import com.anthonyla.hotaru.ui.kit.HotaruColors
import com.anthonyla.hotaru.ui.kit.HotaruDimens
import com.anthonyla.hotaru.ui.kit.HotaruShapes
import com.anthonyla.hotaru.ui.kit.glass
import com.meta.spatial.uiset.button.DestructiveButton
import com.meta.spatial.uiset.button.SecondaryButton
import com.meta.spatial.uiset.theme.SpatialTheme

@Composable
internal fun CenteredPane(maxWidth: Dp, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            Modifier.padding(HotaruDimens.lg)
                .widthIn(max = maxWidth)
                .glass(HotaruShapes.window)
                .padding(HotaruDimens.gutter),
            verticalArrangement = Arrangement.spacedBy(HotaruDimens.xl),
        ) {
            content()
        }
    }
}

@Composable
internal fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(HotaruDimens.md)) {
        Text(title, style = SpatialTheme.typography.body1Strong, color = HotaruColors.TextSecondary)
        content()
    }
}

@Composable
internal fun RowScope.TileText(title: String, subtitle: String) {
    Column(Modifier.weight(1f)) {
        Text(title, style = SpatialTheme.typography.body1Strong, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            subtitle,
            style = SpatialTheme.typography.body2,
            color = HotaruColors.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun RowScope.ConfirmPrompt(
    prompt: String,
    detail: String,
    action: String,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    TileText(prompt, detail)
    DestructiveButton(action, onConfirm)
    SecondaryButton("Cancel", onCancel)
}
