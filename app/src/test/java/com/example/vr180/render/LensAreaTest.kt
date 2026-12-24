package com.example.vr180.render

import com.example.vr180.model.LensProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.tan

class LensAreaTest {
    /** The shader's "inside" test (render/Shaders.kt). */
    private fun visible(x: Float, y: Float, k1: Float, k2: Float, maxTan: Float): Boolean {
        val r2 = x * x + y * y
        val f = 1f + k1 * r2 + k2 * r2 * r2
        return max(abs(x * f), abs(y * f)) <= maxTan
    }

    @Test fun squareHoldsEveryVisiblePixelAndIsNoLargerThanNeeded() {
        for (l in LensProfile.presets()) {
            val maxTan = tan(Math.toRadians(l.halfFovDeg.toDouble())).toFloat()
            val half = visibleHalfTan(l.k1, l.k2, maxTan)!!
            assertTrue(half < maxTan)
            for (i in -200..200) for (j in -200..200) {
                val x = i / 100f; val y = j / 100f
                if (visible(x, y, l.k1, l.k2, maxTan)) assertTrue("$x, $y", max(abs(x), abs(y)) <= half)
            }
            assertTrue(visible(half * 0.999f, 0f, l.k1, l.k2, maxTan))
        }
    }

    @Test fun noDistortionKeepsTheFullAngle() = assertEquals(1f, visibleHalfTan(0f, 0f, 1f)!!, 1e-5f)

    @Test fun negativeCoefficientHasNoBound() {
        assertNull(visibleHalfTan(-0.1f, 0.2f, 1f))
        assertNull(visibleHalfTan(0.1f, -0.2f, 1f))
    }

    @Test fun spanIsRoundedOutwardAndClamped() {
        assertEquals(88 to 24, pixelSpan(100f, 10.5f, 0, 1000))
        assertEquals(0 to 12, pixelSpan(0f, 10.5f, 0, 1000))
        assertEquals(1000 to 0, pixelSpan(2000f, 10f, 0, 1000))
    }
}
