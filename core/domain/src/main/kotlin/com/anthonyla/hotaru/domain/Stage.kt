package com.anthonyla.hotaru.domain

data class ScreenGeometry(
    val widthMeters: Float,
    val aspectRatio: Float,
) {
    val heightMeters: Float get() = widthMeters / aspectRatio

    /**
     * How far ahead of the viewer the screen is put on entering and on recenter. It grows slower than width, so a bigger
     * screen also fills more of the view (~22° at 1 m, 49° at 4 m, 66° at 12 m).
     */
    val distanceMeters: Float get() = 2f + 0.6f * widthMeters

    companion object {
        const val MIN_WIDTH_METERS = 1.0f
        const val MAX_WIDTH_METERS = 12.0f
    }
}

enum class Environment { Passthrough, Dimmed, Dark }

/** Plays in the Spatial SDK cinema when [isImmersive], else in the panel window. */
data class Playing(val plan: PlaybackPlan, val isImmersive: Boolean)

data class StageState(
    /** Null while browsing. */
    val playing: Playing?,
    val screen: ScreenGeometry,
    val environment: Environment,
) {
    val isImmersive: Boolean get() = playing?.isImmersive == true
    val isInWindow: Boolean get() = playing?.isImmersive == false
}
