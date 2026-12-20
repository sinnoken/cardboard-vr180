package com.example.vr180.player

import com.example.vr180.model.LensProfile
import com.example.vr180.model.VerticalAlignment
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerMathTest {
    @Test fun seekStepGrowsWhileHeld() {
        assertEquals(10_000L, seekStepMs(0))
        assertEquals(10_000L, seekStepMs(499))
        assertEquals(30_000L, seekStepMs(500))
        assertEquals(60_000L, seekStepMs(1_000))
        assertEquals(120_000L, seekStepMs(1_500))
        assertEquals(300_000L, seekStepMs(2_000))
        assertEquals(600_000L, seekStepMs(2_500))
        assertEquals(600_000L, seekStepMs(60_000))
    }

    @Test fun theaterScreenKeepsVideoAspect() {
        val (w, h) = theaterScreenHalf(16f / 9f, sideBySide = false, zoom = 1f)
        assertEquals(1f, w, 1e-6f)                     // full width 90°
        assertEquals(9f / 16f, h, 1e-6f)
        val (w3, h3) = theaterScreenHalf(32f / 9f, sideBySide = true, zoom = 1f)   // full-width side-by-side: each eye's half is 16:9
        assertEquals(1f, w3, 1e-6f)
        assertEquals(9f / 16f, h3, 1e-6f)
        val (wh, hh) = theaterScreenHalf(16f / 9f, sideBySide = true, zoom = 1f)   // half-width side-by-side (HSBS): pulled back to 16:9
        assertEquals(1f, wh, 1e-6f)
        assertEquals(9f / 16f, hh, 1e-6f)
        val (wz, hz) = theaterScreenHalf(2f, sideBySide = false, zoom = 1.5f)
        assertEquals(1.5f, wz, 1e-6f)
        assertEquals(0.75f, hz, 1e-6f)
        assertEquals(9f / 16f, theaterScreenHalf(0f, false, 1f).second, 1e-6f)   // use 16:9 when the size is unknown
    }

    @Test fun resumesOnlyMeaningfulPositions() {
        assertEquals(false, worthResuming(4_999, 3_600_000))      // just started
        assertEquals(true, worthResuming(5_000, 3_600_000))
        assertEquals(true, worthResuming(3_569_999, 3_600_000))   // more than 30 seconds before the end
        assertEquals(false, worthResuming(3_570_000, 3_600_000))  // last 30 seconds: counted as watched
        assertEquals(true, worthResuming(600_000, -1))            // duration unknown
    }

    @Test fun stepperAccelerates() {
        assertEquals(listOf(1, 3, 6, 12), listOf(0L, 1_000L, 2_000L, 3_000L).map(::stepsFor))
    }

    @Test fun formatsTime() {
        assertEquals("0:00", fmtTime(0))
        assertEquals("0:05", fmtTime(5_999))
        assertEquals("44:17", fmtTime((44 * 60 + 17) * 1000L))
        assertEquals("1:02:03", fmtTime((3600 + 2 * 60 + 3) * 1000L))
    }

    @Test fun wrapsAngles() {
        assertEquals(-170f, wrap180(190f), 1e-4f)
        assertEquals(170f, wrap180(-190f), 1e-4f)
        assertEquals(180f, wrap180(180f), 1e-4f)
        assertEquals(0f, wrap180(720f), 1e-4f)
    }

    @Test fun changingAlignmentKeepsLensCenterInPlace() {
        // Screen height 66 mm; lens center 35 mm from the bottom edge = 31 mm from the top edge = 2 mm above center
        val bottom = LensProfile.cardboardDefault().copy(alignment = VerticalAlignment.BOTTOM, lensHeightMm = 35f)
        val center = changeLensAlignment(bottom, VerticalAlignment.CENTER, 66f)
        assertEquals(VerticalAlignment.CENTER, center.alignment)
        assertEquals(2f, center.lensHeightMm, 1e-4f)
        val top = changeLensAlignment(center, VerticalAlignment.TOP, 66f)
        assertEquals(31f, top.lensHeightMm, 1e-4f)
        assertEquals(35f, changeLensAlignment(top, VerticalAlignment.BOTTOM, 66f).lensHeightMm, 1e-4f)
        // screen height unknown: only the reference changes
        assertEquals(35f, changeLensAlignment(bottom, VerticalAlignment.CENTER, 0f).lensHeightMm, 1e-4f)
    }

    @Test fun movesLensUpRegardlessOfAlignment() {
        val base = LensProfile.cardboardDefault()
        // "Up" increases the distance with a bottom-edge reference and decreases it with a top-edge reference.
        val bottom = base.copy(alignment = VerticalAlignment.BOTTOM, lensHeightMm = 35f)
        assertEquals(35.5f, moveLensVertical(bottom, 0.5f).lensHeightMm, 1e-4f)
        val top = base.copy(alignment = VerticalAlignment.TOP, lensHeightMm = 35f)
        assertEquals(34.5f, moveLensVertical(top, 0.5f).lensHeightMm, 1e-4f)
        val center = base.copy(alignment = VerticalAlignment.CENTER, lensHeightMm = 29.8f)
        assertEquals(30f, moveLensVertical(center, 0.5f).lensHeightMm, 1e-4f)   // centered reference limit ±30
        assertEquals(0f, moveLensVertical(bottom.copy(lensHeightMm = 0.2f), -0.5f).lensHeightMm, 1e-4f)
    }
}
