package com.example.vr180.tracking

import com.example.vr180.render.M3
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.atan2

class RecenterTest {
    private val eps = 1e-5f

    /** Lying on the back: head tilted up 80° (looking at the ceiling), then turned 30° left. */
    private val lyingHead = M3.mul(M3.rotY(0.52f), M3.rotX(1.4f))

    private fun forward(m: FloatArray) = M3.apply(m, 0f, 0f, -1f)
    private fun up(m: FloatArray) = M3.apply(m, 0f, 1f, 0f)

    @Test fun fullRecenterMakesCurrentHeadTheFront() {
        val r = recenteredHead(lyingHead, ref = lyingHead, yaw0 = 0f, drift = 0f, full = true)
        assertArrayEquals(M3.identity(), r, eps)
    }

    @Test fun fullRecenterTracksMovementRelativeToReference() {
        // After centering, turn the head 10° right: the result should be "10° right", regardless of posture.
        val turn = M3.rotY(-0.1745f)
        val r = recenteredHead(M3.mul(lyingHead, turn), ref = lyingHead, yaw0 = 0f, drift = 0f, full = true)
        assertArrayEquals(turn, r, eps)
    }

    @Test fun horizontalRecenterKeepsGravityLocked() {
        val yaw0 = atan2(-lyingHead[2], lyingHead[8])
        val r = recenteredHead(lyingHead, ref = M3.identity(), yaw0 = yaw0, drift = 0f, full = false)
        // Cancel only the horizontal direction: the pitch remains, the gaze still points up, and the screen's "up" does not turn level with the head.
        assertEquals(forward(lyingHead)[1], forward(r)[1], eps)
        assertEquals(up(lyingHead)[1], up(r)[1], eps)
    }

    @Test fun driftRotatesAroundWorldVertical() {
        val g = M3.identity()
        val r = recenteredHead(g, ref = g, yaw0 = 0f, drift = 0.1f, full = true)
        assertArrayEquals(M3.rotY(0.1f), r, eps)
    }
}
