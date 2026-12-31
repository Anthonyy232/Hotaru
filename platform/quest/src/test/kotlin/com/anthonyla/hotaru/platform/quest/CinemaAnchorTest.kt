package com.anthonyla.hotaru.platform.quest

import com.meta.spatial.core.Pose
import com.meta.spatial.core.Quaternion
import com.meta.spatial.core.Vector3
import kotlin.math.abs
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class CinemaAnchorTest {
    private val eyes = Vector3(0.3f, 1.2f, -0.5f)

    private fun head(pitch: Float, yaw: Float, roll: Float) = Pose(eyes, Quaternion(pitch, yaw, roll))

    private fun assertSame(expected: Vector3, actual: Vector3) =
        assertTrue(expected.distanceTo(actual) < 1e-3f, "expected $expected, got $actual")

    @Test
    fun `an upright head gets a level cinema at its own height and yaw`() {
        val level = head(pitch = 0f, yaw = 40f, roll = 0f)
        for (viewer in listOf(head(pitch = 12f, yaw = 40f, roll = 0f), head(pitch = 0f, yaw = 40f, roll = -8f))) {
            val anchor = cinemaAnchor(viewer)
            assertSame(eyes, anchor.t)
            assertSame(Vector3.Up, anchor.up())
            assertSame(level.forward(), anchor.forward())
        }
    }

    @Test
    fun `leaning back puts it along the gaze and level across it`() {
        val viewer = head(pitch = -40f, yaw = 40f, roll = 10f)
        val anchor = cinemaAnchor(viewer)
        assertSame(viewer.forward(), anchor.forward())
        assertTrue(abs(anchor.right().y) < 1e-3f, "right ${anchor.right()} is not level")
        assertTrue(anchor.up().y > 0f)
    }

    @Test
    fun `lying on a side or facing the ceiling or floor keeps the head's own orientation`() {
        for (viewer in
            listOf(
                head(pitch = 0f, yaw = 40f, roll = 90f),
                head(pitch = -85f, yaw = 40f, roll = 0f),
                head(pitch = 85f, yaw = 0f, roll = 0f),
            )) {
            val anchor = cinemaAnchor(viewer)
            assertSame(viewer.forward(), anchor.forward())
            assertSame(viewer.up(), anchor.up())
        }
    }

    @Test
    fun `a screen placed off the anchor comes back at the same pose relative to a new anchor`() {
        val firstAnchor = cinemaAnchor(head(pitch = 0f, yaw = 10f, roll = 0f))
        val screen = Pose(Vector3(1.5f, 1.8f, -3f), Quaternion(5f, 30f, 0f))
        val placement = (firstAnchor.inverse() * screen).toPlacement()

        val laterAnchor = Pose(Vector3(-2f, 1.1f, 4f), Quaternion(0f, 120f, 0f))
        val restored = laterAnchor * placement.toPose()
        val expected = laterAnchor * (firstAnchor.inverse() * screen)
        assertSame(expected.t, restored.t)
        assertSame(expected.forward(), restored.forward())
        assertSame(expected.up(), restored.up())
    }
}
