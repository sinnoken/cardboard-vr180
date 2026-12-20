package com.example.vr180.source

import com.example.vr180.model.VideoLayout
import org.junit.Assert.assertEquals
import org.junit.Test

/** Rules for automatic video type detection (README "Video type and theater mode"). */
class VideoTypeRulesTest {
    private val flat = MediaInfo(1920, 1080, hasProjection = false)
    private val vrShape = MediaInfo(5760, 2880, hasProjection = false)

    @Test fun vrWordsInFileName() {
        listOf(
            "trip vr 8k", "Trip_VR_4K", "beach-vr180", "trip_180x180_3dh_LR", "Concert_180_SBS",
            "clip.180.lr", "show_MKX200", "cam fisheye190", "trip_3dh",
        ).forEach { assertEquals(it, VideoLayout.VR180, VideoTypeRules.fromName(it)) }
    }

    @Test fun wordsMustStandAlone() {
        listOf("Episode 180", "Survey", "vrchat_notes", "180days", "3d animation", "sbsnews", "trip 8k")
            .forEach { assertEquals(it, null, VideoTypeRules.fromName(it)) }
    }

    @Test fun neverDetects3d() {
        // 3D movies can only be set manually: a filename with 3D SBS is not auto-detected as 3D.
        assertEquals(null, VideoTypeRules.fromName("Movie.2024.3D.HSBS"))
        assertEquals(VideoLayout.FLAT, VideoTypeRules.detect("Movie.2024.3D.HSBS", flat))
    }

    @Test fun projectionThenNameThenShapeThenFlat() {
        assertEquals(VideoLayout.VR180, VideoTypeRules.detect("family dinner", flat.copy(hasProjection = true)))
        assertEquals(VideoLayout.VR180, VideoTypeRules.detect("trip vr 8k", flat))
        assertEquals(VideoLayout.VR180, VideoTypeRules.detect("untitled", vrShape))
        assertEquals(VideoLayout.FLAT, VideoTypeRules.detect("untitled", flat))
        assertEquals(VideoLayout.FLAT, VideoTypeRules.detect("untitled", MediaInfo(1920, 960, false)))   // 2:1 but under 4K
        assertEquals(VideoLayout.FLAT, VideoTypeRules.detect("untitled", MediaInfo(-1, -1, false)))     // size unknown
    }
}
