package com.example.vr180.tracking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DriftFitTest {
    /** 15 s at 50 Hz, like the gyro check; headingDeg maps seconds to degrees. */
    private fun fit(headingDeg: (Double) -> Double): DriftFit {
        val t = List(750) { it / 50.0 }
        return fitDrift(t, t.map { Math.toRadians(headingDeg(it)) })!!
    }

    @Test fun steadyDriftIsMeasured() {
        val f = fit { it * 5 / 60 }   // 5°/min
        assertEquals(5.0, f.degPerSec * 60, 1e-6)
        assertTrue(f.steady)
    }

    @Test fun driftThatSettlesDuringTheCheckIsAccepted() {
        assertTrue(fit { 0.1 * it - 0.1 * it * it / 30 }.steady)   // 6°/min at the start, 0 at the end
    }

    @Test fun nudgeIsRejectedWheneverItHappens() {
        for (at in listOf(1.0, 4.0, 7.5, 11.0, 14.0)) assertFalse("at $at s", fit { if (it < at) 0.0 else 1.0 }.steady)
    }

    @Test fun tooFewSamples() {
        assertNull(fitDrift(List(49) { it * 0.02 }, List(49) { 0.0 }))
    }
}
