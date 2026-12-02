package com.anthonyla.hotaru.platform.quest

import com.meta.spatial.core.Pose
import com.meta.spatial.core.Quaternion
import com.meta.spatial.core.Vector3

private const val HEAD_TILT_TOLERANCE_DEG = 20f  // a head this close to upright, or to level across the gaze, counts as that
private const val VERTICAL_GAZE_DEG = 30f        // a gaze this close to straight up or down has no horizon to level against

/**
 * Where a cinema is placed from. An upright head gets it level at eye height, as a room's screen; one leaning back or looking
 * up or down, along the gaze and level across it; one on its side or facing the ceiling or floor, as the head is held.
 */
internal fun cinemaAnchor(viewer: Pose): Pose {
    val up = viewer.up()
    if (up.angleBetweenDegrees(Vector3.Up) < HEAD_TILT_TOLERANCE_DEG) return viewer.removePitchAndRoll()
    val gaze = viewer.forward()
    val fromVertical = gaze.angleBetweenDegrees(Vector3.Up)
    if (fromVertical < VERTICAL_GAZE_DEG || fromVertical > 180f - VERTICAL_GAZE_DEG) return viewer
    val levelUp = (Vector3.Up - gaze * gaze.dot(Vector3.Up)).normalize()
    return if (up.angleBetweenDegrees(levelUp) < HEAD_TILT_TOLERANCE_DEG) Pose(viewer.t, Quaternion.fromDirection(gaze, levelUp)) else viewer
}
