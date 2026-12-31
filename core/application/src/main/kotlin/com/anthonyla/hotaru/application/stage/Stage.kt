package com.anthonyla.hotaru.application.stage

import com.anthonyla.hotaru.application.ports.MediaPlayer
import com.anthonyla.hotaru.application.ports.ScreenPlacement
import com.anthonyla.hotaru.application.ports.Settings
import com.anthonyla.hotaru.application.ports.SettingsStore
import com.anthonyla.hotaru.application.ports.VideoRenderTarget
import com.anthonyla.hotaru.domain.PlaybackPlan
import com.anthonyla.hotaru.domain.Playing
import com.anthonyla.hotaru.domain.ScreenGeometry
import com.anthonyla.hotaru.domain.StageState
import com.anthonyla.hotaru.domain.StereoRules
import jakarta.inject.Inject
import jakarta.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Singleton
class Stage @Inject constructor(private val settings: SettingsStore, scope: CoroutineScope) {
    private val _state =
        MutableStateFlow(
            settings.settings.value.let {
                StageState(playing = null, screenFor(it, StereoRules.DEFAULT_ASPECT), it.cinemaEnvironment)
            }
        )
    val state: StateFlow<StageState> = _state.asStateFlow()

    val screenPlacement: ScreenPlacement?
        get() = settings.settings.value.cinemaScreenPlacement

    private var player: MediaPlayer? = null
    private var surface: VideoRenderTarget? = null

    init {
        scope.launch {
            settings.settings.collect { s ->
                _state.update {
                    it.copy(screen = screenFor(s, it.screen.aspectRatio), environment = s.cinemaEnvironment)
                }
            }
        }
    }

    fun show(plan: PlaybackPlan, player: MediaPlayer) {
        val immersive = plan.needsImmersive || _state.value.isImmersive
        this.player = player
        player.renderTo(surface)
        _state.update {
            it.copy(playing = Playing(plan, immersive), screen = screenFor(settings.settings.value, plan.perEyeAspect))
        }
    }

    fun detachPlayer() {
        player = null
    }

    fun close() {
        _state.update { it.copy(playing = null) }
    }

    fun setImmersive(immersive: Boolean) {
        _state.update { it.copy(playing = it.playing?.copy(isImmersive = immersive)) }
    }

    fun surfaceChanged(target: VideoRenderTarget) {
        surface = target
        player?.renderTo(target)
    }

    fun surfaceDestroyed(target: VideoRenderTarget) {
        if (surface != target) return
        surface = null
        player?.renderTo(null)
    }

    private fun screenFor(s: Settings, aspectRatio: Float) = ScreenGeometry(s.cinemaScreenWidthMeters, aspectRatio)
}
