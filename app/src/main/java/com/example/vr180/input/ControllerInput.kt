package com.example.vr180.input

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.annotation.StringRes
import com.example.vr180.R
import kotlin.math.abs

/** Player-level actions, independent of the physical buttons. */
enum class VrAction {
    UP, DOWN, LEFT, RIGHT, SELECT, BACK, MENU, RECENTER, PLAY_PAUSE, SEEK_BACK, SEEK_FWD,
    /** Menu open = select; closed = play/pause (the trigger and R1 on the one-handed controller). */
    TRIGGER,
    VOL_UP, VOL_DOWN,
}

/**
 * Bluetooth controller input: gamepads, D-pad remotes, media remotes, and keyboards are all treated by Android as HID input devices,
 * and events go straight to the Activity without needing Bluetooth permission. Key mapping follows [ControllerProfile]; volume keys are left to the system.
 */
class ControllerInput(
    /** The profile the user chose; resolved per key press from the controller name in the event. */
    private val choice: () -> ControllerChoice,
    /** heldMs = 0 means just pressed; during auto-repeat it is the milliseconds held so far, so the caller can decide whether to speed up or throttle. */
    private val onAction: (action: VrAction, heldMs: Long) -> Unit,
) {

    private val handler = Handler(Looper.getMainLooper())
    private var repeating: VrAction? = null
    private var pressedAt = 0L
    private val repeatRunnable = object : Runnable {
        override fun run() {
            repeating?.let {
                onAction(it, SystemClock.uptimeMillis() - pressedAt)
                handler.postDelayed(this, REPEAT_MS)
            }
        }
    }

    // Current direction of analog input (HAT, stick), used to detect a "new press"
    private var axisDirX = 0
    private var axisDirY = 0

    // The one-handed controller's trigger sends A + R2 at the same time (they cannot be separated), so in the one-handed profile both map to TRIGGER: one trigger press counts once.
    // In the standard profile, A and R2 are two separate keys sent on press, with no waiting.
    private var lastTriggerAt = -TRIGGER_DEDUP_MS

    fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val profile = choice().resolve(event.device?.name)
        val a = profile.map(keyCode) ?: return false
        if (event.repeatCount > 0) return true          // Auto-repeat is handled here, so ignore the system's
        if (a == VrAction.TRIGGER && keyCode in TRIGGER_KEYS) {
            if (event.eventTime - lastTriggerAt < TRIGGER_DEDUP_MS) return true
            lastTriggerAt = event.eventTime
        }
        onAction(a, 0L)
        if (a in REPEATABLE) startRepeat(a)
        return true
    }

    fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        val a = choice().resolve(event.device?.name).map(keyCode) ?: return false
        if (repeating == a) stopRepeat()
        return true
    }

    fun onGenericMotion(e: MotionEvent): Boolean {
        val src = e.source
        fun has(s: Int) = (src and s) == s
        val isJoy = has(InputDevice.SOURCE_JOYSTICK) || has(InputDevice.SOURCE_GAMEPAD) ||
            has(InputDevice.SOURCE_DPAD)
        if (!isJoy) return false
        // The gesture was aborted (e.g. the device went away): treat it as the stick returning to center
        if (e.action == MotionEvent.ACTION_CANCEL) { releaseAxes(); return true }
        if (e.action != MotionEvent.ACTION_MOVE) return false

        val hx = e.getAxisValue(MotionEvent.AXIS_HAT_X)
        val hy = e.getAxisValue(MotionEvent.AXIS_HAT_Y)
        val sx = e.getAxisValue(MotionEvent.AXIS_X)
        val sy = e.getAxisValue(MotionEvent.AXIS_Y)
        val x = if (abs(hx) > abs(sx)) hx else sx
        val y = if (abs(hy) > abs(sy)) hy else sy

        val dx = dir(x, axisDirX); val dy = dir(y, axisDirY)
        if (dx != axisDirX) {
            axisDirX = dx
            if (dx != 0) press(if (dx < 0) VrAction.LEFT else VrAction.RIGHT) else release(VrAction.LEFT, VrAction.RIGHT)
        }
        if (dy != axisDirY) {
            axisDirY = dy
            if (dy != 0) press(if (dy < 0) VrAction.UP else VrAction.DOWN) else release(VrAction.UP, VrAction.DOWN)
        }
        return true
    }

    /** Stop any repeat and forget the stick direction, so the next push counts as a new press. */
    fun cancel() {
        stopRepeat()
        axisDirX = 0
        axisDirY = 0
    }

    /** A held direction is let go well below the press threshold: a stick resting near one threshold would press again and again. */
    private fun dir(v: Float, held: Int) = when {
        v > AXIS_PRESS -> 1
        v < -AXIS_PRESS -> -1
        v * held > AXIS_RELEASE -> held
        else -> 0
    }

    private fun press(a: VrAction) { onAction(a, 0L); startRepeat(a) }
    private fun release(vararg a: VrAction) { repeating?.let { if (it in a) stopRepeat() } }

    private fun releaseAxes() {
        axisDirX = 0
        axisDirY = 0
        release(VrAction.LEFT, VrAction.RIGHT, VrAction.UP, VrAction.DOWN)
    }

    private fun startRepeat(a: VrAction) {
        stopRepeat()
        repeating = a
        pressedAt = SystemClock.uptimeMillis()
        handler.postDelayed(repeatRunnable, REPEAT_DELAY_MS)
    }

    private fun stopRepeat() {
        repeating = null
        handler.removeCallbacks(repeatRunnable)
    }

    companion object {
        private const val AXIS_PRESS = 0.6f
        private const val AXIS_RELEASE = 0.4f
        private const val REPEAT_DELAY_MS = 400L
        private const val REPEAT_MS = 90L
        /** Max time gap between the A and R2 that one trigger press sends on the one-handed controller. */
        const val TRIGGER_DEDUP_MS = 80L
        val TRIGGER_KEYS = setOf(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_R2)
        private val REPEATABLE = setOf(VrAction.UP, VrAction.DOWN, VrAction.LEFT, VrAction.RIGHT)

        /** Action name shown on the key test page (a string resource id; the screen looks up the localized string). */
        @StringRes
        fun label(a: VrAction): Int = when (a) {
            VrAction.UP -> R.string.ui_action_up; VrAction.DOWN -> R.string.ui_action_down
            VrAction.LEFT -> R.string.ui_action_left; VrAction.RIGHT -> R.string.ui_action_right
            VrAction.SELECT -> R.string.ui_action_select; VrAction.BACK -> R.string.ui_action_back
            VrAction.MENU -> R.string.ui_action_menu
            VrAction.RECENTER -> R.string.ui_action_recenter; VrAction.PLAY_PAUSE -> R.string.ui_action_play_pause
            VrAction.SEEK_BACK -> R.string.ui_action_seek_back; VrAction.SEEK_FWD -> R.string.ui_action_seek_fwd
            VrAction.TRIGGER -> R.string.ui_action_trigger
            VrAction.VOL_UP -> R.string.ui_action_vol_up; VrAction.VOL_DOWN -> R.string.ui_action_vol_down
        }
    }
}
