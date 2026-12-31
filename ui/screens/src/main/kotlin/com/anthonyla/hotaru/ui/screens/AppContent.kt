package com.anthonyla.hotaru.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.anthonyla.hotaru.domain.LibraryView
import com.anthonyla.hotaru.presentation.AppShellModel
import com.anthonyla.hotaru.presentation.BackStackEntry
import com.anthonyla.hotaru.presentation.Route
import com.anthonyla.hotaru.presentation.ShellNotice
import com.anthonyla.hotaru.presentation.Tab
import com.anthonyla.hotaru.presentation.connect.ServerPickerViewModel
import com.anthonyla.hotaru.presentation.connect.SignInViewModel
import com.anthonyla.hotaru.presentation.library.DetailViewModel
import com.anthonyla.hotaru.presentation.library.HomeViewModel
import com.anthonyla.hotaru.presentation.library.LibraryViewViewModel
import com.anthonyla.hotaru.presentation.library.SearchViewModel
import com.anthonyla.hotaru.presentation.player.PlayerViewModel
import com.anthonyla.hotaru.presentation.settings.SettingsViewModel
import com.anthonyla.hotaru.ui.kit.HotaruColors
import com.anthonyla.hotaru.ui.kit.HotaruDimens
import com.anthonyla.hotaru.ui.kit.HotaruMotion
import com.anthonyla.hotaru.ui.kit.HotaruShapes
import com.anthonyla.hotaru.ui.kit.ProvideWindowLayout
import com.anthonyla.hotaru.ui.kit.Spinner
import com.anthonyla.hotaru.ui.kit.glass
import com.anthonyla.hotaru.ui.kit.libraryIcon
import com.anthonyla.hotaru.ui.kit.selectableFill
import com.meta.spatial.uiset.button.SecondaryButton
import com.meta.spatial.uiset.theme.SpatialTheme
import com.meta.spatial.uiset.theme.icons.SpatialIcons
import com.meta.spatial.uiset.theme.icons.regular.Home
import com.meta.spatial.uiset.theme.icons.regular.Search
import com.meta.spatial.uiset.theme.icons.regular.Settings
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay

interface ScreenViewModels {
    val serverPicker: ServerPickerViewModel.Factory
    val signIn: SignInViewModel.Factory
    val home: HomeViewModel.Factory
    val libraryView: LibraryViewViewModel.Factory
    val detail: DetailViewModel.Factory
    val search: SearchViewModel.Factory
    val settings: SettingsViewModel.Factory
}

@Composable
fun WindowContent(
    shell: AppShellModel,
    viewModels: ScreenViewModels,
    player: PlayerViewModel,
    video: @Composable (Modifier) -> Unit,
) {
    val state = player.state.collectAsState()
    val showPlayer by remember(state) { derivedStateOf { state.value.stage.isInWindow } }
    val shellState by shell.state.collectAsState()
    ProvideWindowLayout {
        if (showPlayer) WindowPlayer(player, video) else BrowseContent(shell, shellState.views, viewModels)
        NoticeStack(shellState.notices) { shellState.starting?.let { StartingCard(it, shell::cancelStart) } }
    }
}

@Composable
private fun BrowseContent(shell: AppShellModel, views: List<LibraryView>, viewModels: ScreenViewModels) {
    val nav by shell.backStack.state.collectAsState()
    Row(Modifier.fillMaxSize()) {
        if (nav.showsTabBar) TabBar(views, nav.tab, onOpen = shell.backStack::openTopLevel)
        AnimatedContent(
            targetState = nav.stack.last(),
            modifier =
                Modifier.weight(1f)
                    .fillMaxHeight()
                    .then(
                        if (nav.showsTabBar) Modifier.glass(HotaruShapes.window).clip(HotaruShapes.window) else Modifier
                    ),
            transitionSpec = {
                (fadeIn(tween(HotaruMotion.standardMs)) +
                        scaleIn(initialScale = 0.98f, animationSpec = tween(HotaruMotion.standardMs)))
                    .togetherWith(
                        fadeOut(tween(HotaruMotion.quickMs)) +
                            scaleOut(targetScale = 1.02f, animationSpec = tween(HotaruMotion.quickMs))
                    )
            },
            label = "route",
        ) { entry ->
            SavedUi(entry) { Screen(shell, viewModels, entry) }
        }
    }
}

@Composable
private fun SavedUi(entry: BackStackEntry, content: @Composable () -> Unit) {
    val registry = remember(entry) { SaveableStateRegistry(entry.savedUi) { true } }
    CompositionLocalProvider(LocalSaveableStateRegistry provides registry, content = content)
    DisposableEffect(registry) { onDispose { entry.savedUi = registry.performSave() } }
}

@Composable
private fun Screen(shell: AppShellModel, viewModels: ScreenViewModels, entry: BackStackEntry) {
    when (val route = entry.route) {
        Route.ServerPicker -> ServerPickerScreen(shell.viewModel(entry) { viewModels.serverPicker.create(it) })
        is Route.SignIn ->
            SignInScreen(shell.viewModel(entry) { viewModels.signIn.create(it, route.server) }, onBack = shell::back)
        Route.Home -> HomeScreen(shell.viewModel(entry) { viewModels.home.create(it) })
        is Route.View -> LibraryViewScreen(shell.viewModel(entry) { viewModels.libraryView.create(it, route.view) })
        is Route.Item ->
            DetailScreen(shell.viewModel(entry) { viewModels.detail.create(it, route.itemId) }, onBack = shell::back)
        Route.Search -> SearchScreen(shell.viewModel(entry) { viewModels.search.create(it) })
        Route.Settings -> SettingsScreen(shell.viewModel(entry) { viewModels.settings.create(it) })
    }
}

private val TabSize = HotaruDimens.hitTarget
private val TabBarOpenDelay = 350.milliseconds

@Composable
private fun TabBar(views: List<LibraryView>, selected: Tab?, onOpen: (Route) -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var expanded by remember { mutableStateOf(false) }
    LaunchedEffect(hovered) {
        if (hovered) delay(TabBarOpenDelay)
        expanded = hovered
    }
    Box(
        Modifier.zIndex(1f)
            .fillMaxHeight()
            .padding(vertical = HotaruDimens.lg)
            .width(TabSize + HotaruDimens.sm * 2 + HotaruDimens.lg * 2),
        contentAlignment = Alignment.CenterStart,
    ) {
        Column(
            Modifier.padding(start = HotaruDimens.lg)
                .wrapContentWidth(Alignment.Start, unbounded = true)
                .hoverable(interaction)
                .glass(RoundedCornerShape(TabSize / 2 + HotaruDimens.sm))
                .animateContentSize(tween(HotaruMotion.quickMs))
                .padding(HotaruDimens.sm)
                .width(IntrinsicSize.Max)
                .selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(HotaruDimens.xs),
        ) {
            @Composable
            fun Item(icon: ImageVector, label: String, route: Route) {
                Row(
                    Modifier.fillMaxWidth()
                        .height(TabSize)
                        .selectableFill(selected == route.tab, HotaruShapes.pill, Role.Tab) { onOpen(route) }
                        .padding(horizontal = (TabSize - HotaruDimens.icon) / 2),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(HotaruDimens.md),
                ) {
                    Icon(
                        icon,
                        contentDescription = label.takeIf { !expanded },
                        modifier = Modifier.size(HotaruDimens.icon),
                    )
                    if (expanded)
                        Text(
                            label,
                            style = SpatialTheme.typography.body1Strong,
                            maxLines = 1,
                            modifier = Modifier.padding(end = HotaruDimens.sm),
                        )
                }
            }
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(HotaruDimens.xs),
            ) {
                Item(SpatialIcons.Regular.Home, "Home", Route.Home)
                Item(SpatialIcons.Regular.Search, "Search", Route.Search)
                views.forEach { view -> Item(libraryIcon(view.collectionType), view.name, Route.View(view)) }
            }
            Item(SpatialIcons.Regular.Settings, "Settings", Route.Settings)
        }
    }
}

@Composable
internal fun NoticeStack(
    notices: List<ShellNotice>,
    modifier: Modifier = Modifier,
    leading: @Composable () -> Unit = {},
) {
    Column(
        modifier.fillMaxWidth().padding(top = HotaruDimens.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(HotaruDimens.sm),
    ) {
        leading()
        notices.forEach { n ->
            Column(
                Modifier.widthIn(max = 640.dp).glass().padding(horizontal = HotaruDimens.xl, vertical = HotaruDimens.lg)
            ) {
                n.header?.let { Text(it, style = SpatialTheme.typography.body1Strong) }
                Text(n.text, style = SpatialTheme.typography.body2, color = HotaruColors.TextSecondary)
            }
        }
    }
}

@Composable
internal fun StartingCard(title: String, onCancel: () -> Unit) {
    Row(
        Modifier.widthIn(max = 640.dp).glass().padding(horizontal = HotaruDimens.xl, vertical = HotaruDimens.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(HotaruDimens.md),
    ) {
        Spinner()
        Text(
            "Starting $title",
            style = SpatialTheme.typography.body1Strong,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        SecondaryButton("Cancel", onCancel)
    }
}
