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
    }

    @Test
    fun `infers projection from 360 and 180 name tags only`() {
        assertEquals(Projection.Equirect360, StereoRules.projectionFor("Trip_360_SBS.mp4"))
        assertEquals(Projection.Equirect180, StereoRules.projectionFor("Concert VR180.mkv"))
        assertEquals(Projection.Rectilinear, StereoRules.projectionFor("Aurora Drift (2024).mp4"))
        assertEquals(Projection.Rectilinear, StereoRules.projectionFor("Room 1800.mkv"))
        assertEquals(Projection.Rectilinear, StereoRules.projectionFor("clip_x360p.mp4"))
    }
}
