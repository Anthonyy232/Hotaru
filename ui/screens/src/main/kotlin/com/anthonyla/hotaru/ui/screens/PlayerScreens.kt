package com.anthonyla.hotaru.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.anthonyla.hotaru.presentation.AppShellModel
import com.anthonyla.hotaru.presentation.CinemaOptions
import com.anthonyla.hotaru.presentation.player.PlayAction
import com.anthonyla.hotaru.presentation.player.PlayerIntent
import com.anthonyla.hotaru.presentation.player.PlayerOptions
import com.anthonyla.hotaru.presentation.player.PlayerUiState
import com.anthonyla.hotaru.presentation.player.PlayerViewModel
import com.anthonyla.hotaru.presentation.player.TrackOption
import com.anthonyla.hotaru.ui.kit.BackButton
import com.anthonyla.hotaru.ui.kit.ChoiceRow
import com.anthonyla.hotaru.ui.kit.HotaruColors
import com.anthonyla.hotaru.ui.kit.HotaruDimens
import com.anthonyla.hotaru.ui.kit.HotaruMotion
import com.anthonyla.hotaru.ui.kit.HotaruShapes
import com.anthonyla.hotaru.ui.kit.IconAction
import com.anthonyla.hotaru.ui.kit.PrimaryTarget
import com.anthonyla.hotaru.ui.kit.SeekBar
import com.anthonyla.hotaru.ui.kit.Spinner
import com.anthonyla.hotaru.ui.kit.Tag
import com.anthonyla.hotaru.ui.kit.ToggleIconButton
import com.anthonyla.hotaru.ui.kit.TrickplayPreview
import com.anthonyla.hotaru.ui.kit.glass
import com.meta.spatial.uiset.button.PrimaryButton
import com.meta.spatial.uiset.button.PrimaryCircleButton
import com.meta.spatial.uiset.button.SecondaryButton
import com.meta.spatial.uiset.slider.SpatialSliderMedium
import com.meta.spatial.uiset.theme.SpatialTheme
import com.meta.spatial.uiset.theme.icons.SpatialIcons
import com.meta.spatial.uiset.theme.icons.regular.CheckAlt
import com.meta.spatial.uiset.theme.icons.regular.ClosedCaptioning
import com.meta.spatial.uiset.theme.icons.regular.Environment
import com.meta.spatial.uiset.theme.icons.regular.Media2d
import com.meta.spatial.uiset.theme.icons.regular.MediaImmersiveVideo
import com.meta.spatial.uiset.theme.icons.regular.Pause
import com.meta.spatial.uiset.theme.icons.regular.Play
import com.meta.spatial.uiset.theme.icons.regular.PlayNext
import com.meta.spatial.uiset.theme.icons.regular.Refresh
import com.meta.spatial.uiset.theme.icons.regular.Reorient
import com.meta.spatial.uiset.theme.icons.regular.TenSecondsBackward
import com.meta.spatial.uiset.theme.icons.regular.TenSecondsForward
import kotlin.time.Duration.Companion.seconds

@Composable
internal fun WindowPlayer(vm: PlayerViewModel, video: @Composable (Modifier) -> Unit) {
    val state by vm.state.collectAsState()
    var windowHeight by remember { mutableIntStateOf(0) }
    var pictureHeight by remember { mutableIntStateOf(0) }
    var barHeight by remember { mutableIntStateOf(0) }
    val barInset = HotaruDimens.xl
    val barInsetPx = with(LocalDensity.current) { barInset.roundToPx() }
    val hover = rememberControlsHover(vm)
    val covered =
        if (state.showControls && pictureHeight > 0)
            (barHeight + barInsetPx - (windowHeight - pictureHeight) / 2f) / pictureHeight
        else 0f
    val lift = covered.coerceIn(0f, MAX_SUBTITLE_LIFT)
    LaunchedEffect(lift) { vm.onIntent(PlayerIntent.LiftSubtitles(lift)) }
    DisposableEffect(Unit) { onDispose { vm.onIntent(PlayerIntent.LiftSubtitles(0f)) } }
    Box(
        Modifier.fillMaxSize().background(Color.Black).onSizeChanged { windowHeight = it.height },
        contentAlignment = Alignment.Center,
    ) {
        video(Modifier.aspectRatio(state.stage.screen.aspectRatio).onSizeChanged { pictureHeight = it.height })
        ToggleControlsArea(vm)
        if (state.isBuffering) Spinner(size = BufferingSpinnerSize)
        Column(
            Modifier.align(Alignment.BottomCenter).padding(barInset).widthIn(max = BarMaxWidth).controlsArea(hover),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(HotaruDimens.md),
        ) {
            state.skipSegmentLabel?.let { label -> SkipButton(label, vm) }
            if (state.upNext != null) UpNextCard(state, vm)
            AnimatedVisibility(
                state.showControls,
                enter = controlsEnter(above = false),
                exit = controlsExit(above = false),
            ) {
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(HotaruDimens.md),
                ) {
                    if (state.showTrackPicker) TrackPicker(state, vm)
                    Box(Modifier.onSizeChanged { barHeight = it.height }) { ControlBar(state, vm) }
                }
            }
        }
    }
}

private const val MAX_SUBTITLE_LIFT = 0.4f

private val BufferingSpinnerSize = 56.dp

private fun controlsEnter(above: Boolean) =
    fadeIn(tween(HotaruMotion.standardMs)) +
        slideInVertically(tween(HotaruMotion.standardMs)) { controlsSlide(it, above) }

private fun controlsExit(above: Boolean) =
    fadeOut(tween(HotaruMotion.quickMs)) + slideOutVertically(tween(HotaruMotion.quickMs)) { controlsSlide(it, above) }

private fun controlsSlide(height: Int, above: Boolean) = (if (above) -height else height) / 4

val CinemaControlsSize = DpSize(640.dp, 680.dp)

val CinemaStatusSize = DpSize(120.dp, 120.dp)

@Composable
fun CinemaControls(vm: PlayerViewModel, shell: AppShellModel, onRecenter: () -> Unit) {
    val state by vm.state.collectAsState()
    val shellState by shell.state.collectAsState()
    val hover = rememberControlsHover(vm)
    Box(Modifier.fillMaxSize()) {
        ToggleControlsArea(vm)
        Column(
            Modifier.fillMaxSize().padding(HotaruDimens.md),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(HotaruDimens.md),
        ) {
            AnimatedVisibility(
                state.showControls,
                Modifier.controlsArea(hover),
                enter = controlsEnter(above = true),
                exit = controlsExit(above = true),
            ) {
                ControlBar(state, vm)
            }
            state.skipSegmentLabel?.let { label -> Box(Modifier.controlsArea(hover)) { SkipButton(label, vm) } }
            if (state.upNext != null) Box(Modifier.controlsArea(hover)) { UpNextCard(state, vm) }
            AnimatedVisibility(
                state.showControls,
                Modifier.weight(1f, fill = false).controlsArea(hover),
                enter = fadeIn(tween(HotaruMotion.standardMs)),
                exit = fadeOut(tween(HotaruMotion.quickMs)),
            ) {
                Column(horizontalAlignment = Alignment.End) {
                    if (state.showTrackPicker) TrackPicker(state, vm)
                    if (state.showCinemaSettings) CinemaSettings(state, vm, onRecenter)
                }
            }
        }
        NoticeStack(shellState.notices, Modifier.align(Alignment.BottomCenter)) {
            shellState.starting?.let { StartingCard(it, shell::cancelStart) }
        }
    }
}

@Composable
fun CinemaStatus(vm: PlayerViewModel) {
    val state = vm.state.collectAsState()
    val buffering by remember(state) { derivedStateOf { state.value.isBuffering } }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        ToggleControlsArea(vm)
        if (buffering)
            Box(Modifier.glass(HotaruShapes.pill).padding(HotaruDimens.lg)) { Spinner(size = BufferingSpinnerSize) }
    }
}

@Composable
private fun ToggleControlsArea(vm: PlayerViewModel) {
    Box(
        Modifier.fillMaxSize().clickable(
            interactionSource = null,
            indication = null,
            onClickLabel = "Show or hide controls",
        ) {
            vm.onIntent(PlayerIntent.ToggleControls)
        }
    )
}

@Composable
private fun rememberControlsHover(vm: PlayerViewModel): MutableInteractionSource {
    val hover = remember { MutableInteractionSource() }
    val isHovered by hover.collectIsHoveredAsState()
    LaunchedEffect(isHovered) { vm.onIntent(PlayerIntent.HoverControls(isHovered)) }
    DisposableEffect(Unit) { onDispose { vm.onIntent(PlayerIntent.HoverControls(false)) } }
    return hover
}

private fun Modifier.controlsArea(hover: MutableInteractionSource): Modifier = pointerInput(Unit) {}.hoverable(hover)

@Composable
private fun SkipButton(label: String, vm: PlayerViewModel) {
    PrimaryTarget {
        PrimaryButton(
            label,
            { vm.onIntent(PlayerIntent.SkipSegment) },
            leading = { Icon(SpatialIcons.Regular.PlayNext, null) },
        )
    }
}

@Composable
private fun UpNextCard(state: PlayerUiState, vm: PlayerViewModel) {
    Row(
        Modifier.widthIn(max = UpNextMaxWidth)
            .glass()
            .padding(horizontal = HotaruDimens.xl, vertical = HotaruDimens.lg),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(HotaruDimens.targetGap),
    ) {
        Column(Modifier.weight(1f, fill = false)) {
            state.upNextPrompt?.let { Text(it, style = SpatialTheme.typography.body1Strong) }
            state.upNextTitle?.let {
                Text(
                    it,
                    style = SpatialTheme.typography.body2,
                    color = HotaruColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        SecondaryButton(state.upNextCancelLabel, { vm.onIntent(PlayerIntent.CancelUpNext) })
        PrimaryTarget {
            PrimaryButton(
                state.upNextPlayLabel,
                { vm.onIntent(PlayerIntent.PlayUpNext) },
                leading = { Icon(SpatialIcons.Regular.Play, null) },
            )
        }
    }
}

private val UpNextMaxWidth = 640.dp

@Composable
private fun TitleRow(state: PlayerUiState, vm: PlayerViewModel) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(HotaruDimens.targetGap),
    ) {
        BackButton({ vm.onIntent(PlayerIntent.Back) }, label = "Close player")
        Column(Modifier.weight(1f)) {
            Text(
                state.title,
                style = SpatialTheme.typography.headline3Strong,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            state.subtitle?.let {
                Text(
                    it,
                    style = SpatialTheme.typography.body2,
                    color = HotaruColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        state.error?.let {
            Text(
                it,
                style = SpatialTheme.typography.body2,
                color = HotaruColors.Red,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
        if (state.isTranscoding) Tag("Transcoding")
    }
}

private val BarMaxWidth = 960.dp

private val RoomyBarWidth = 860.dp

private val ScrubPreviewHeight = 64.dp

private val ReadoutWidth = 64.dp

private val DelayReadoutWidth = 88.dp

@Composable
private fun ControlBar(state: PlayerUiState, vm: PlayerViewModel) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val roomy = maxWidth >= RoomyBarWidth
        Column(
            Modifier.fillMaxWidth().glass().padding(horizontal = HotaruDimens.xl, vertical = HotaruDimens.lg),
            verticalArrangement = Arrangement.spacedBy(HotaruDimens.xs),
        ) {
            TitleRow(state, vm)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(HotaruDimens.md),
            ) {
                Text(
                    state.positionText,
                    style = SpatialTheme.typography.body1Strong,
                    modifier = Modifier.widthIn(min = ReadoutWidth),
                )
                SeekBar(
                    progress = state.progress,
                    label = "Playback position",
                    buffered = state.bufferedFraction,
                    chapterFractions = remember(state.timeline.chapters, state.duration) { state.chapterFractions },
                    bubble = state.previewLabel,
                    bubbleAt = state.previewFraction ?: state.progress,
                    preview =
                        state.previewThumbnail?.let { t ->
                            { TrickplayPreview(t, Modifier.height(ScrubPreviewHeight)) }
                        },
                    onScrub = { vm.onIntent(PlayerIntent.Scrub(it)) },
                    onScrubEnd = { vm.onIntent(PlayerIntent.ScrubEnded) },
                    onSeek = { vm.onIntent(PlayerIntent.SeekTo(it)) },
                    onHover = { vm.onIntent(PlayerIntent.HoverSeekBar(it)) },
                    modifier = Modifier.weight(1f),
                )
                Text(
                    state.remainingText,
                    style = SpatialTheme.typography.body1Strong,
                    color = HotaruColors.TextSecondary,
                    textAlign = TextAlign.End,
                    modifier = Modifier.widthIn(min = ReadoutWidth),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(HotaruDimens.targetGap),
            ) {
                val playIcon =
                    when (state.playAction) {
                        PlayAction.Retry -> SpatialIcons.Regular.Refresh
                        PlayAction.Pause -> SpatialIcons.Regular.Pause
                        PlayAction.Play -> SpatialIcons.Regular.Play
                    }
                PrimaryTarget {
                    PrimaryCircleButton(
                        { Icon(playIcon, state.playAction.label) },
                        { vm.onIntent(PlayerIntent.TogglePlayPause) },
                    )
                }
                IconAction(SpatialIcons.Regular.TenSecondsBackward, "Back 10 seconds") {
                    vm.onIntent(PlayerIntent.SeekBy((-10).seconds))
                }
                IconAction(SpatialIcons.Regular.TenSecondsForward, "Forward 10 seconds") {
                    vm.onIntent(PlayerIntent.SeekBy(10.seconds))
                }
                Spacer(Modifier.weight(1f))
                ToggleIconButton(
                    SpatialIcons.Regular.ClosedCaptioning,
                    "Audio, subtitles and speed",
                    checked = state.showTrackPicker,
                ) {
                    vm.onIntent(PlayerIntent.ToggleTrackPicker)
                }
                if (state.canAdjustCinema)
                    ToggleIconButton(
                        SpatialIcons.Regular.Environment,
                        "Cinema settings",
                        checked = state.showCinemaSettings,
                    ) {
                        vm.onIntent(PlayerIntent.ToggleCinemaSettings)
                    }
                if (state.canWatchInImmersive) {
                    if (roomy)
                        SecondaryButton(
                            "Watch in immersive",
                            { vm.onIntent(PlayerIntent.WatchInImmersive) },
                            leading = { Icon(SpatialIcons.Regular.MediaImmersiveVideo, null) },
                        )
                    else
                        IconAction(SpatialIcons.Regular.MediaImmersiveVideo, "Watch in immersive") {
                            vm.onIntent(PlayerIntent.WatchInImmersive)
                        }
                }
                if (state.canWatchInWindow)
                    IconAction(SpatialIcons.Regular.Media2d, "Watch in window") {
                        vm.onIntent(PlayerIntent.ExitImmersive)
                    }
            }
        }
    }
}

@Composable
private fun ColumnScope.TrackPicker(state: PlayerUiState, vm: PlayerViewModel) {
    val audio = remember(state.tracks.pickable.audio, state.selectedTracks) { state.audioOptions }
    val subtitles = remember(state.tracks.pickable.subtitles, state.selectedTracks) { state.subtitleOptions }
    Column(Modifier.weight(1f, fill = false).widthIn(max = 760.dp).glass().padding(PopoverPadding)) {
        Row(Modifier.weight(1f, fill = false), horizontalArrangement = Arrangement.spacedBy(HotaruDimens.md)) {
            TrackColumn("Audio", audio, Modifier.weight(1f), vm::onIntent)
            TrackColumn("Subtitles", subtitles, Modifier.weight(1f), vm::onIntent)
        }
        ChoiceRow("Speed", PlayerOptions.speed, state.speed) { vm.onIntent(PlayerIntent.SetSpeed(it)) }
        if (state.canDelaySubtitles) {
            Row(
                Modifier.padding(horizontal = HotaruDimens.lg, vertical = HotaruDimens.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(HotaruDimens.targetGap),
            ) {
                Text("Subtitle delay", style = SpatialTheme.typography.body1, modifier = Modifier.weight(1f))
                SecondaryButton(
                    "Earlier",
                    { vm.onIntent(PlayerIntent.ShiftSubtitles(-PlayerOptions.subtitleDelayStep)) },
                )
                Text(
                    state.subtitleDelayText,
                    style = SpatialTheme.typography.body1Strong,
                    color = HotaruColors.TextSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.width(DelayReadoutWidth),
                )
                SecondaryButton("Later", { vm.onIntent(PlayerIntent.ShiftSubtitles(PlayerOptions.subtitleDelayStep)) })
            }
        }
    }
}

@Composable
private fun TrackColumn(
    title: String,
    options: List<TrackOption>,
    modifier: Modifier,
    onIntent: (PlayerIntent) -> Unit,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(HotaruDimens.sm)) {
        Text(
            title,
            style = SpatialTheme.typography.body1Strong,
            color = HotaruColors.TextSecondary,
            modifier = Modifier.padding(horizontal = HotaruDimens.md),
        )
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(HotaruDimens.xs),
        ) {
            options.forEach { t ->
                Row(
                    Modifier.fillMaxWidth()
                        .heightIn(min = HotaruDimens.hitTarget)
                        .clip(HotaruShapes.group)
                        .selectable(t.isSelected, role = Role.RadioButton) { onIntent(t.intent) }
                        .padding(horizontal = HotaruDimens.md),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(HotaruDimens.md),
                ) {
                    Icon(
                        SpatialIcons.Regular.CheckAlt,
                        null,
                        tint = if (t.isSelected) HotaruColors.Glow else Color.Transparent,
                        modifier = Modifier.size(HotaruDimens.icon),
                    )
                    Text(t.label, style = SpatialTheme.typography.body1, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

private val PopoverPadding = PaddingValues(HotaruDimens.md)

@Composable
private fun CinemaSettings(state: PlayerUiState, vm: PlayerViewModel, onRecenter: () -> Unit) {
    Column(
        Modifier.glass().padding(PopoverPadding).widthIn(min = 520.dp),
        verticalArrangement = Arrangement.spacedBy(HotaruDimens.sm),
    ) {
        Row(
            Modifier.padding(start = HotaruDimens.lg, top = HotaruDimens.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Cinema", style = SpatialTheme.typography.headline3Strong, modifier = Modifier.weight(1f))
            SecondaryButton("Recenter", onRecenter, leading = { Icon(SpatialIcons.Regular.Reorient, null) })
        }
        if (state.canAdjustScreen) {
            Row(
                Modifier.padding(horizontal = HotaruDimens.lg),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(HotaruDimens.lg),
            ) {
                Text("Screen size", style = SpatialTheme.typography.body1, modifier = Modifier.width(140.dp))
                SpatialSliderMedium(
                    onChanged = { vm.onIntent(PlayerIntent.ResizeScreen(it)) },
                    modifier = Modifier.weight(1f),
                    value = state.screenSizeFraction,
                )
                Text(
                    state.screenWidthText,
                    color = HotaruColors.TextSecondary,
                    style = SpatialTheme.typography.body1Strong,
                    modifier = Modifier.width(ReadoutWidth),
                    textAlign = TextAlign.End,
                )
            }
        }
        ChoiceRow("Surroundings", CinemaOptions.environment, state.stage.environment) {
            vm.onIntent(PlayerIntent.SetEnvironment(it))
        }
    }
}
