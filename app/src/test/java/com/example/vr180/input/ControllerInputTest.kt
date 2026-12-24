package com.example.vr180.input

import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/** Stick auto-repeat must stop when the stick is released, the event is cancelled, or the controller goes away. */
@RunWith(RobolectricTestRunner::class)
class ControllerInputTest {
    private val actions = mutableListOf<Pair<VrAction, Long>>()
    private val input = ControllerInput({ ControllerChoice.AUTO }) { a, held -> actions += a to held }

    private fun stick(x: Float, action: Int = MotionEvent.ACTION_MOVE): MotionEvent {
        val props = MotionEvent.PointerProperties().apply { id = 0 }
        val coords = MotionEvent.PointerCoords().apply { setAxisValue(MotionEvent.AXIS_X, x) }
        val t = SystemClock.uptimeMillis()
        return MotionEvent.obtain(
            t, t, action, 1, arrayOf(props), arrayOf(coords),
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_JOYSTICK, 0,
        )
    }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test fun cancelStopsRepeatAndNextPushIsANewPress() {
        input.onGenericMotion(stick(1f))
        idle(1000)
        assertTrue(actions.size > 1)
        input.cancel()
        val count = actions.size
        idle(1000)
        assertEquals(count, actions.size)
        // The stick direction was forgotten, so pushing the same way again is a fresh press
        input.onGenericMotion(stick(1f))
        assertEquals(VrAction.RIGHT to 0L, actions.last())
    }

    @Test fun cancelEventActsAsRelease() {
        input.onGenericMotion(stick(1f))
        assertTrue(input.onGenericMotion(stick(1f, MotionEvent.ACTION_CANCEL)))
        val count = actions.size
        idle(1000)
        assertEquals(count, actions.size)
    }

    @Test fun jitterAroundThePressThresholdIsOnePress() {
        for (x in listOf(0.65f, 0.55f, 0.65f, 0.45f, 0.7f)) input.onGenericMotion(stick(x))
        assertEquals(listOf(VrAction.RIGHT to 0L), actions)
        input.onGenericMotion(stick(0.35f))
        input.onGenericMotion(stick(0.65f))
        assertEquals(2, actions.size)
    }

    @Test fun centeringStopsRepeat() {
        input.onGenericMotion(stick(-1f))
        input.onGenericMotion(stick(0f))
        idle(1000)
        assertEquals(listOf(VrAction.LEFT to 0L), actions)
    }
}
