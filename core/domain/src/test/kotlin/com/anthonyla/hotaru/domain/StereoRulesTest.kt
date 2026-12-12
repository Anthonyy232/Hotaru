package com.anthonyla.hotaru.domain

import kotlin.test.Test
import kotlin.test.assertEquals

class StereoRulesTest {
    @Test
    fun `mvc is mono and full-frame formats halve the per-eye aspect`() {
        assertEquals(StereoLayout.Mono, StereoRules.layoutFor(Video3DFormat.MVC))
        assertEquals(16f / 9f, StereoRules.perEyeAspect(Video3DFormat.HalfSideBySide, 1920, 1080))
        assertEquals(16f / 9f, StereoRules.perEyeAspect(Video3DFormat.FullSideBySide, 3840, 1080))
        assertEquals(16f / 9f, StereoRules.perEyeAspect(Video3DFormat.FullTopAndBottom, 1920, 2160))
        assertEquals(16f / 9f, StereoRules.perEyeAspect(null, null, null))
        assertEquals(16f / 9f, StereoRules.perEyeAspect(null, 1920, 0))
        assertEquals(16f / 9f, StereoRules.perEyeAspect(Video3DFormat.FullSideBySide, -1, 1080))
    }

    @Test
    fun `a vr marker or a 180 or 360 beside a layout tag names the projection whatever the frame`() {
        fun projection(name: String) = StereoRules.projectionFor(name, 1920, 1080)
        assertEquals(Projection.Equirect360, projection("Trip_360_SBS.mp4"))
        assertEquals(Projection.Equirect180, projection("Concert VR180.mkv"))
        assertEquals(Projection.Equirect180, projection("Concert vr-180"))
        assertEquals(Projection.Equirect360, projection("Dive 360°"))
        assertEquals(Projection.Equirect180, projection("Reef_LR_180"))
        assertEquals(Projection.Equirect180, projection("Reef_180x180_3dh"))
        assertEquals(Projection.Equirect360, projection("Lagoon MONO_360"))
    }

    @Test
    fun `a bare 180 or 360 is equirect only in a square or 2 to 1 frame`() {
        assertEquals(Projection.Rectilinear, StereoRules.projectionFor("One Piece - 180 - The Rumbling", 1920, 1080))
        assertEquals(Projection.Rectilinear, StereoRules.projectionFor("360", 3840, 1608))
        assertEquals(Projection.Rectilinear, StereoRules.projectionFor("360", null, null))
        assertEquals(Projection.Equirect360, StereoRules.projectionFor("Beach 360", 3840, 1920))
        assertEquals(Projection.Equirect180, StereoRules.projectionFor("Canyon 180", 4096, 4096))
        assertEquals(Projection.Rectilinear, StereoRules.projectionFor("Aurora Drift (2024).mp4", 3840, 1920))
        assertEquals(Projection.Rectilinear, StereoRules.projectionFor("Room 1800.mkv", 3840, 1920))
        assertEquals(Projection.Rectilinear, StereoRules.projectionFor("clip_x360p.mp4", 3840, 1920))
    }
}
