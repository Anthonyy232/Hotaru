package com.anthonyla.hotaru.platform.quest

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.os.Bundle
import android.view.View
import android.window.OnBackInvokedDispatcher
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.DpSize
import com.anthonyla.hotaru.application.ports.Logger
import com.anthonyla.hotaru.application.ports.VideoRenderTarget
import com.anthonyla.hotaru.application.stage.Stage
import com.anthonyla.hotaru.application.stage.ViewerPresence
import com.anthonyla.hotaru.domain.Environment
import com.anthonyla.hotaru.domain.PlaybackPlan
import com.anthonyla.hotaru.domain.Projection
import com.anthonyla.hotaru.domain.ScreenGeometry
import com.anthonyla.hotaru.domain.StageState
import com.anthonyla.hotaru.domain.StereoLayout
import com.anthonyla.hotaru.presentation.AppShellModel
import com.anthonyla.hotaru.presentation.ShellState
import com.anthonyla.hotaru.presentation.player.PlayerIntent
import com.anthonyla.hotaru.presentation.player.PlayerUiState
import com.anthonyla.hotaru.presentation.player.PlayerViewModel
import com.meta.spatial.compose.ComposeFeature
import com.meta.spatial.compose.ComposeViewPanelRegistration
import com.meta.spatial.core.Entity
import com.meta.spatial.core.Lut
import com.meta.spatial.core.Pose
import com.meta.spatial.core.SpatialFeature
import com.meta.spatial.core.SystemBase
import com.meta.spatial.core.Vector2
import com.meta.spatial.core.Vector3
import com.meta.spatial.core.Vector4
import com.meta.spatial.isdk.IsdkGrabMovementType
import com.meta.spatial.isdk.IsdkGrabState
import com.meta.spatial.isdk.IsdkGrabbable
import com.meta.spatial.isdk.IsdkPanelGrabHandle
import com.meta.spatial.isdk.IsdkPanelResize
import com.meta.spatial.isdk.IsdkSystem
import com.meta.spatial.isdk.ResizeCornerState
import com.meta.spatial.isdk.ResizeMode
import com.meta.spatial.runtime.HitInfo
import com.meta.spatial.runtime.InputListener
import com.meta.spatial.runtime.PanelSceneObject
import com.meta.spatial.runtime.SceneObject
import com.meta.spatial.runtime.StereoMode
import com.meta.spatial.toolkit.AppSystemActivity
import com.meta.spatial.toolkit.DpPerMeterDisplayOptions
import com.meta.spatial.toolkit.Equirect180ShapeOptions
import com.meta.spatial.toolkit.Equirect360ShapeOptions
import com.meta.spatial.toolkit.MediaPanelRenderOptions
import com.meta.spatial.toolkit.MediaPanelSettings
import com.meta.spatial.toolkit.Panel
import com.meta.spatial.toolkit.PanelRegistration
import com.meta.spatial.toolkit.PanelStyleOptions
import com.meta.spatial.toolkit.PixelDisplayOptions
import com.meta.spatial.toolkit.QuadShapeOptions
import com.meta.spatial.toolkit.Scale
import com.meta.spatial.toolkit.Transform
import com.meta.spatial.toolkit.UIPanelSettings
import com.meta.spatial.toolkit.VideoSurfacePanelRegistration
import com.meta.spatial.toolkit.Visible
import com.meta.spatial.vr.LocomotionSystem
import com.meta.spatial.vr.VRFeature
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch

private const val UNTRACKED_POSE_TOLERANCE = 1e-4f
private const val SCREEN_CENTER_ABOVE_EYE_PER_HEIGHT = 0.05f
private const val PANEL_DESIGN_DISTANCE_M = 1.1f
private const val PANEL_DP_PER_METER = 833f
private const val CONTROLS_BELOW_SCREEN_GAP_M = 0.04f
private const val STATUS_IN_FRONT_OF_SCREEN_M = 0.05f
private const val VIRTUAL_SCREEN_DISTANCE_M = 2f
private const val VIRTUAL_SCREEN_HALF_HEIGHT_M = 0.35f
private const val EQUIRECT_180_RADIUS_M = 50f
private const val EQUIRECT_360_RADIUS_M = 300f
private const val DEFAULT_VIDEO_WIDTH_PX = 1920
private const val DEFAULT_VIDEO_HEIGHT_PX = 1080
private const val MIN_VIDEO_WIDTH_PX = 640
private const val MIN_VIDEO_HEIGHT_PX = 360
private const val MAX_VIDEO_SIDE_PX = 4096
private const val HANDLE_RESCALE_DISTANCE_DRIFT = 0.1f
private const val PANEL_MOVE_TOLERANCE_M = 0.002f
private const val PANEL_TURN_TOLERANCE = 0.2f
private const val PANEL_SCALE_TOLERANCE = 0.01f
// ISDK's rays stop at 5 m by default, short of a big screen and of 180/360 video.
private const val POINTER_REACH_M = 2 * EQUIRECT_360_RADIUS_M
private const val AMBIENT_LIGHT = 0.22f
private const val DIMMED_LEVEL = 0.3f
private const val FADE_MS = 250L
private const val TAG = "QuestScene"

internal fun PlayerUiState.hasVisiblePanels(shell: ShellState): Boolean =
    showControls ||
        isBuffering ||
        activeSegment != null ||
        upNext != null ||
        shell.starting != null ||
        shell.notices.isNotEmpty()

abstract class QuestSceneHost : AppSystemActivity() {

    protected abstract val stage: Stage
    protected abstract val viewer: ViewerPresence
    protected abstract val player: PlayerViewModel
    protected abstract val shell: AppShellModel
    protected abstract val logger: Logger
    protected abstract val controlsPanelSize: DpSize

    @Composable protected abstract fun ControlsPanel(recenter: () -> Unit)

    protected abstract val statusPanelSize: DpSize

    @Composable protected abstract fun StatusPanel()

    protected abstract fun returnToWindow()

    private val controlsHeightMeters
        get() = controlsPanelSize.height.value / PANEL_DP_PER_METER

    private var controlsView: View? = null
    private val devBridge =
        DevBridge(this, "controls", { controlsView }, mapOf("recenter" to ::recenter, "back" to ::onBack))

    private val scope = MainScope()
    private lateinit var anchor: Pose
    private val anchored = CompletableDeferred<Unit>()
    private lateinit var controlsPanel: Entity
    private lateinit var statusPanel: Entity
    private var controlsObject: PanelSceneObject? = null
    private var statusObject: PanelSceneObject? = null
    private var cinema: Cinema? = null
    private var environment: Environment? = null
    private var passthroughLevel = 0f
    private var environmentFade: Animator? = null
    private var presence = 0f
    private var presenceFade: Animator? = null
    private var screenFade = 0f
    private var screenFadeIn: Animator? = null
    private var isLeaving = false
    private var needsPanelPlacement = false
    private var isPlacing = true

    override fun registerFeatures(): List<SpatialFeature> =
        listOf(VRFeature(this, handMicrogestureLocomotion = false), ComposeFeature())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // VrActivity has no OnBackPressedDispatcher.
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { onBack() }
        devBridge.register()
    }

    private fun onBack() {
        if (!isLeaving) shell.back()
    }

    override fun onDestroy() {
        devBridge.unregister()
        presenceFade?.let { if (isLeaving && it.isStarted) it.end() else it.cancel() }
        if (!isLeaving) shell.immersiveClosed()
        environmentFade?.cancel()
        screenFadeIn?.cancel()
        cinema?.surface?.let(stage::surfaceDestroyed)
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        viewer.cinemaShown(true)
    }

    override fun onStop() {
        viewer.cinemaShown(false)
        super.onStop()
    }

    override fun onHMDMounted() {
        super.onHMDMounted()
        viewer.headsetWorn(true)
    }

    override fun onHMDUnmounted() {
        super.onHMDUnmounted()
        viewer.headsetWorn(false)
    }

    override fun onSceneReady() {
        super.onSceneReady()
        systemManager.findSystem<LocomotionSystem>().enableLocomotion(false)
        systemManager.findSystem<IsdkSystem>().setScenePointerDistance(POINTER_REACH_M)
        scene.setLightingEnvironment(
            ambientColor = Vector3(AMBIENT_LIGHT),
            sunColor = Vector3(0.0f),
            sunDirection = -Vector3(1f, 3f, 2f),
        )
        scene.enablePassthrough(true)
        tintPassthrough(0f)
        controlsPanel = Entity.create(Panel(R.id.hotaru_controls_panel), Transform(), Scale(Vector3(1f)), Visible(true))
        statusPanel = Entity.create(Panel(R.id.hotaru_status_panel), Transform(), Scale(Vector3(1f)), Visible(true))
        systemManager.registerSystem(PlacementSystem())
        systemManager.registerSystem(FollowAndGrabSystem())
        scope.launch {
            anchored.await()
            fadePresence(1f)
            stage.state
                .transformWhile { s ->
                    val playing = s.playing?.takeIf { it.isImmersive } ?: return@transformWhile false
                    emit(s to playing.plan)
                    true
                }
                .collect { (state, plan) -> render(state, plan) }
            isLeaving = true
            fadePresence(0f) {
                destroyCinema()
                returnToWindow()
            }
        }
    }

    /**
     * The scene stays in the SDK's default STAGE space, fixed to the room, so a recenter the system makes itself
     * (tracking lost in the dark, the headset back on) moves nothing. The viewer pose is identity until tracking
     * delivers a frame.
     */
    private inner class PlacementSystem : SystemBase() {
        override fun execute() {
            if (!isPlacing) return
            val viewer = scene.getViewerPose()
            if (viewer.isApproximatelyEqual(Pose(), UNTRACKED_POSE_TOLERANCE, UNTRACKED_POSE_TOLERANCE)) return
            anchor = cinemaAnchor(viewer)
            cinema?.let { it.entity.setComponent(Transform(cinemaPose(it.plan, it.geometry))) }
            isPlacing = false
            needsPanelPlacement = true
            anchored.complete(Unit)
            logger.info(TAG) { "anchored at ${anchor.t}" }
        }
    }

    override fun onRecenter(isUserInitiated: Boolean) {
        super.onRecenter(isUserInitiated)
        if (isUserInitiated) recenter()
    }

    private fun recenter() {
        isPlacing = true
        player.onIntent(PlayerIntent.Recentered)
    }

    override fun registerPanels(): List<PanelRegistration> =
        listOf(
            ComposeViewPanelRegistration(
                R.id.hotaru_controls_panel,
                composeViewCreator = { _, ctx ->
                    ComposeView(ctx).apply {
                        setContent { ControlsPanel(::recenter) }
                        controlsView = this
                    }
                },
                settingsCreator = { uiPanelSettings(controlsPanelSize) },
                panelSetupWithComposeView = { _, panel, _ ->
                    controlsObject = panel
                    applyAlpha()
                },
            ),
            ComposeViewPanelRegistration(
                R.id.hotaru_status_panel,
                composeViewCreator = { _, ctx -> ComposeView(ctx).apply { setContent { StatusPanel() } } },
                settingsCreator = { uiPanelSettings(statusPanelSize) },
                panelSetupWithComposeView = { _, panel, _ ->
                    statusObject = panel
                    applyAlpha()
                },
            ),
        )

    private fun uiPanelSettings(size: DpSize) =
        UIPanelSettings(
            shape =
                QuadShapeOptions(
                    width = size.width.value / PANEL_DP_PER_METER,
                    height = size.height.value / PANEL_DP_PER_METER,
                ),
            display = DpPerMeterDisplayOptions(dpPerMeter = PANEL_DP_PER_METER),
            style = PanelStyleOptions(themeResourceId = R.style.HotaruPanelTransparent),
        )

    private fun render(state: StageState, plan: PlaybackPlan) {
        if (state.environment != environment) showEnvironment(state.environment)
        val screen = cinema
        when {
            screen == null || plan != screen.plan -> showCinema(plan, state.screen)
            screen.plan.isFlat && state.screen != screen.geometry -> resizeCinema(screen, state.screen)
        }
    }

    private fun showCinema(plan: PlaybackPlan, geometry: ScreenGeometry) {
        destroyCinema()
        // The panel callbacks fire on a later frame, once the entity below exists.
        lateinit var screen: Cinema
        val id = R.id.hotaru_cinema_panel
        val stereo =
            when (plan.stereo) {
                StereoLayout.SideBySide -> StereoMode.LeftRight
                StereoLayout.TopBottom -> StereoMode.UpDown
                StereoLayout.Mono -> StereoMode.None
            }
        val video = plan.source.videoStream
        val px =
            PixelDisplayOptions(
                width = (video?.width ?: DEFAULT_VIDEO_WIDTH_PX).coerceIn(MIN_VIDEO_WIDTH_PX, MAX_VIDEO_SIDE_PX),
                height = (video?.height ?: DEFAULT_VIDEO_HEIGHT_PX).coerceIn(MIN_VIDEO_HEIGHT_PX, MAX_VIDEO_SIDE_PX),
            )
        registerPanel(
            VideoSurfacePanelRegistration(
                id,
                surfaceConsumer = { _, surface ->
                    VideoRenderTarget(surface, px.width, px.height).also {
                        screen.surface = it
                        stage.surfaceChanged(it)
                    }
                },
                settingsCreator = {
                    MediaPanelSettings(
                        shape =
                            when (plan.projection) {
                                Projection.Equirect180 -> Equirect180ShapeOptions(radius = EQUIRECT_180_RADIUS_M)
                                Projection.Equirect360 -> Equirect360ShapeOptions(radius = EQUIRECT_360_RADIUS_M)
                                Projection.Rectilinear ->
                                    QuadShapeOptions(width = geometry.widthMeters, height = geometry.heightMeters)
                            },
                        display = px,
                        rendering = MediaPanelRenderOptions(stereoMode = stereo, zIndex = if (plan.isFlat) 0 else -1),
                    )
                },
                panelSetup = { panel, _ ->
                    screen.panel = panel
                    panel.addInputListener(
                        object : InputListener {
                            override fun onClick(receiver: SceneObject, hitInfo: HitInfo, sourceOfInput: Entity) =
                                player.onIntent(PlayerIntent.ToggleControls)
                        }
                    )
                    screenFadeIn?.cancel()
                    screenFadeIn =
                        fade(
                            0f,
                            1f,
                            {
                                screenFade = it
                                applyAlpha()
                            },
                        )
                },
            )
        )
        val pose =
            stage.screenPlacement?.takeIf { plan.isFlat }?.let { anchor * it.toPose() } ?: cinemaPose(plan, geometry)
        screen = Cinema(plan, geometry, Entity.create(Panel(id), Transform(pose), Scale(Vector3(1f)), Visible(true)))
        if (plan.isFlat) {
            val showControls = player.state.value.showControls
            val min = geometry.copy(widthMeters = ScreenGeometry.MIN_WIDTH_METERS)
            val max = geometry.copy(widthMeters = ScreenGeometry.MAX_WIDTH_METERS)
            screen.handleScale = pose.t.distanceTo(scene.getViewerPose().t)
            screen.entity.setComponents(
                listOf(
                    // Billboard, not AxialBillboard, which would stand a tilted screen up.
                    IsdkGrabbable(enabled = showControls, movementType = IsdkGrabMovementType.Billboard),
                    IsdkPanelResize(
                        enabled = showControls,
                        resizeMode = ResizeMode.Simple,
                        minDimensions = Vector2(min.widthMeters, min.heightMeters),
                        maxDimensions = Vector2(max.widthMeters, max.heightMeters),
                    ),
                    grabHandles(screen.handleScale),
                )
            )
        }
        cinema = screen
        logger.info(TAG) {
            "cinema: ${geometry.widthMeters}m @ ${geometry.distanceMeters}m stereo=$stereo proj=${plan.projection}"
        }
    }

    private fun resizeCinema(screen: Cinema, geometry: ScreenGeometry) {
        screen.geometry = geometry
        screen.panelsIdle = false
        screen.entity.setComponent(Scale(Vector3(geometry.widthMeters / screen.baseWidth)))
    }

    private fun destroyCinema() {
        val screen = cinema ?: return
        screen.surface?.let(stage::surfaceDestroyed)
        if (screen.isHeld) {
            rememberPlacement(screen)
            player.onIntent(PlayerIntent.ScreenHeld(false))
        }
        screen.entity.destroy()
        cinema = null
    }

    private fun rememberPlacement(screen: Cinema) {
        if (screen.plan.isFlat)
            player.onIntent(
                PlayerIntent.ScreenMoved(
                    (anchor.inverse() * screen.entity.getComponent<Transform>().transform).toPlacement()
                )
            )
    }

    private class Cinema(val plan: PlaybackPlan, var geometry: ScreenGeometry, val entity: Entity) {
        val baseWidth = geometry.widthMeters
        var panel: PanelSceneObject? = null
        var surface: VideoRenderTarget? = null
        var handleScale = 1f
        var isResizing = false
        var isHeld = false
        var panelsIdle = false
    }

    /** ISDK assumes a one-meter viewing distance. Scale handles to preserve their angular size. */
    private fun grabHandles(scale: Float) =
        IsdkPanelGrabHandle().apply {
            grabHandleCollisionWidths = grabHandleCollisionWidths * scale
            resizeCornerCollisionSizes = resizeCornerCollisionSizes * scale
            resizeCornerCollisionInset *= scale
            scaleFactor = Vector2(scale)
        }

    private inner class FollowAndGrabSystem : SystemBase() {
        override fun execute() {
            val screen = cinema ?: return
            val ui = player.state.value
            val visible = ui.hasVisiblePanels(shell.state.value)
            if (!visible && screen.panelsIdle && !screen.isHeld && !needsPanelPlacement) return
            screen.panelsIdle = !visible

            val flat = screen.plan.isFlat
            val face =
                if (flat) screen.entity.getComponent<Transform>().transform
                else ahead(VIRTUAL_SCREEN_DISTANCE_M, rise = 0f)
            val width = if (flat) screen.baseWidth * screen.entity.getComponent<Scale>().scale.x else 0f
            val halfHeight = if (flat) width / screen.geometry.aspectRatio / 2 else VIRTUAL_SCREEN_HALF_HEIGHT_M
            val distance = face.t.distanceTo(scene.getViewerPose().t)
            if (!ui.showCinemaSettings || needsPanelPlacement) {
                val size = distance / PANEL_DESIGN_DISTANCE_M
                place(
                    controlsPanel,
                    face *
                        Pose(
                            Vector3(
                                0f,
                                -halfHeight - (CONTROLS_BELOW_SCREEN_GAP_M + controlsHeightMeters / 2) * size,
                                0f,
                            )
                        ),
                    size,
                )
                place(statusPanel, face * Pose(Vector3(0f, 0f, -STATUS_IN_FRONT_OF_SCREEN_M * size)), size)
            }
            needsPanelPlacement = false

            if (!flat) return
            val grab = screen.entity.getComponent<IsdkGrabbable>()
            val resize = screen.entity.getComponent<IsdkPanelResize>()
            val grabbed = grab.grabState != IsdkGrabState.NotGrabbed
            val resizing = resize.activeResizeCorner != ResizeCornerState.NONE
            val unlocked = ui.showControls || grabbed || resizing
            if (grab.enabled != unlocked) {
                grab.enabled = unlocked
                resize.enabled = unlocked
                screen.entity.setComponents(listOf(grab, resize))
            }
            if (screen.isResizing && !resizing) player.onIntent(PlayerIntent.ScreenResized(width))
            screen.isResizing = resizing
            val held = grabbed || resizing
            if (screen.isHeld != held) {
                screen.isHeld = held
                if (!held) rememberPlacement(screen)
                player.onIntent(PlayerIntent.ScreenHeld(held))
            }
            if (!resizing && !grabbed && abs(distance / screen.handleScale - 1f) > HANDLE_RESCALE_DISTANCE_DRIFT) {
                screen.handleScale = distance
                screen.entity.setComponent(grabHandles(distance))
            }
        }

        private fun place(panel: Entity, target: Pose, size: Float) {
            if (
                !panel
                    .getComponent<Transform>()
                    .transform
                    .isApproximatelyEqual(target, PANEL_MOVE_TOLERANCE_M, PANEL_TURN_TOLERANCE)
            )
                panel.setComponent(Transform(target))
            if (abs(panel.getComponent<Scale>().scale.x / size - 1f) > PANEL_SCALE_TOLERANCE)
                panel.setComponent(Scale(Vector3(size)))
        }
    }

    /** Sideloaded builds need active passthrough for boundaryless mode, even when Dark maps every color to black. */
    private fun showEnvironment(target: Environment) {
        environment = target
        environmentFade?.cancel()
        val level =
            when (target) {
                Environment.Passthrough -> 1f
                Environment.Dimmed -> DIMMED_LEVEL
                Environment.Dark -> 0f
            }
        environmentFade =
            fade(passthroughLevel, level, ::tintPassthrough) {
                if (target == Environment.Passthrough) scene.setPassthroughLUT(null)
            }
    }

    private fun tintPassthrough(level: Float) {
        passthroughLevel = level
        fun shade(step: Int) = (step * 17 * level).roundToInt()
        scene.setPassthroughLUT(
            Lut().apply {
                for (r in 0..15) for (g in 0..15) for (b in 0..15) setMapping(r, g, b, shade(r), shade(g), shade(b))
            }
        )
    }

    private fun fadePresence(to: Float, then: () -> Unit = {}) {
        presenceFade?.cancel()
        presenceFade =
            fade(
                presence,
                to,
                {
                    presence = it
                    applyAlpha()
                },
                then,
            )
    }

    /** Cancellation also calls onAnimationEnd, but only a completed fade should run [then]. */
    private fun fade(from: Float, to: Float, step: (Float) -> Unit, then: () -> Unit = {}): Animator =
        ValueAnimator.ofFloat(from, to).apply {
            setDuration(FADE_MS)
            addUpdateListener { step(it.animatedValue as Float) }
            addListener(
                object : AnimatorListenerAdapter() {
                    private var isCancelled = false

                    override fun onAnimationCancel(animation: Animator) {
                        isCancelled = true
                    }

                    override fun onAnimationEnd(animation: Animator) {
                        if (!isCancelled) then()
                    }
                }
            )
            start()
        }

    private fun applyAlpha() {
        controlsObject?.let { layerAlpha(it, presence) }
        statusObject?.let { layerAlpha(it, presence) }
        cinema?.panel?.let { layerAlpha(it, presence * screenFade) }
    }

    private fun layerAlpha(panel: PanelSceneObject, alpha: Float) =
        checkNotNull(panel.layer).setColorScaleBias(Vector4(alpha), Vector4(0f))

    /**
     * [forward] meters along the anchor's gaze (+Z), [rise] meters above it. A panel shows its -Z face, so the anchor's
     * own orientation faces the viewer.
     */
    private fun ahead(forward: Float, rise: Float): Pose = anchor * Pose(Vector3(0f, rise, forward))

    private fun cinemaPose(plan: PlaybackPlan, g: ScreenGeometry): Pose =
        if (plan.isFlat) ahead(g.distanceMeters, rise = g.heightMeters * SCREEN_CENTER_ABOVE_EYE_PER_HEIGHT)
        else ahead(0f, rise = 0f)

    override fun onSpatialShutdown() {
        scope.cancel()
        super.onSpatialShutdown()
    }
}
