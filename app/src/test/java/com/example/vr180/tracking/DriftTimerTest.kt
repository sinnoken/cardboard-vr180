package com.example.vr180.tracking

import org.junit.Assert.assertEquals
import org.junit.Test

class DriftTimerTest {
    private val s = 1_000_000_000L

    @Test fun countsWallTimeWhenNeverPaused() {
        assertEquals(10 * s, driftElapsedNanos(nowNanos = 15 * s, tRef = 5 * s, pausedSinceRef = 0L))
    }

    @Test fun leavesOutTimeWhileStopped() {
        // Recentered at 5 s, app in the background for 60 s, now 70 s: only 5 s of drift
        assertEquals(5 * s, driftElapsedNanos(nowNanos = 70 * s, tRef = 5 * s, pausedSinceRef = 60 * s))
    }

    @Test fun neverNegative() {
        assertEquals(0L, driftElapsedNanos(nowNanos = 5 * s, tRef = 5 * s, pausedSinceRef = s))
    }
}
