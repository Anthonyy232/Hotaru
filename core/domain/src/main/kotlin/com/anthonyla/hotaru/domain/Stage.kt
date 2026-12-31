package com.anthonyla.hotaru.domain

data class ScreenGeometry(
    val widthMeters: Float,
    val aspectRatio: Float,
) {
    val heightMeters: Float
        get() = widthMeters / aspectRatio

    val distanceMeters: Float
        get() = 2f + 0.6f * widthMeters

    companion object {
        const val MIN_WIDTH_METERS = 1.0f
        const val MAX_WIDTH_METERS = 12.0f
    }
}

enum class Environment {
    Passthrough,
    Dimmed,
    Dark,
}

data class Playing(val plan: PlaybackPlan, val isImmersive: Boolean)

data class StageState(
    val playing: Playing?,
    val screen: ScreenGeometry,
    val environment: Environment,
) {
    val isImmersive: Boolean
        get() = playing?.isImmersive == true

    val isInWindow: Boolean
        get() = playing?.isImmersive == false
}
