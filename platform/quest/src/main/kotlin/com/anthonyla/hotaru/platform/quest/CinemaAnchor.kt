package com.anthonyla.hotaru.platform.quest

import com.anthonyla.hotaru.application.ports.ScreenPlacement
import com.meta.spatial.core.Pose
import com.meta.spatial.core.Quaternion
import com.meta.spatial.core.Vector3

private const val UPRIGHT_OR_LEVEL_TOLERANCE_DEG = 20f
private const val HORIZONLESS_GAZE_FROM_VERTICAL_DEG = 30f

internal fun cinemaAnchor(viewer: Pose): Pose {
    val up = viewer.up()
    if (up.angleBetweenDegrees(Vector3.Up) < UPRIGHT_OR_LEVEL_TOLERANCE_DEG) return viewer.removePitchAndRoll()
    val gaze = viewer.forward()
    val fromVertical = gaze.angleBetweenDegrees(Vector3.Up)
    if (fromVertical < HORIZONLESS_GAZE_FROM_VERTICAL_DEG || fromVertical > 180f - HORIZONLESS_GAZE_FROM_VERTICAL_DEG)
        return viewer
    val levelUp = (Vector3.Up - gaze * gaze.dot(Vector3.Up)).normalize()
    return if (up.angleBetweenDegrees(levelUp) < UPRIGHT_OR_LEVEL_TOLERANCE_DEG)
        Pose(viewer.t, Quaternion.fromDirection(gaze, levelUp))
    else viewer
}

internal fun Pose.toPlacement() = ScreenPlacement(t.x, t.y, t.z, q.w, q.x, q.y, q.z)

internal fun ScreenPlacement.toPose() = Pose(Vector3(x, y, z), Quaternion(qw, qx, qy, qz))
