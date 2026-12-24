package com.example.vr180.vrui

import com.example.vr180.render.M3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt

class YawPitchToFrontTest {
    @Test fun bringsAnyDirectionToTheFrontWithoutTurningThePictureOver() {
        for (x in -2..2) for (y in -2..2) for (z in -2..2) {
            if (y == 0 && z == 0) continue   // Straight to the side: pitch is undefined
            val n = sqrt((x * x + y * y + z * z).toFloat())
            val c = floatArrayOf(x / n, y / n, z / n)
            val (yaw, pitch) = yawPitchToFront(c)
            val m = M3.mul(M3.rotY(yaw), M3.rotX(pitch))
            val f = M3.apply(m, c[0], c[1], c[2])
            val at = "$x $y $z"
            assertEquals(at, 0f, f[0], 1e-5f)
            assertEquals(at, 0f, f[1], 1e-5f)
            assertEquals(at, -1f, f[2], 1e-5f)
            assertTrue(at, abs(pitch) <= PI / 2 + 1e-5)
            assertTrue(at, M3.apply(m, 0f, 1f, 0f)[1] >= -1e-5f)   // The video's up still points up
        }
    }
}
