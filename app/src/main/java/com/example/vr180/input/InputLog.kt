package com.example.vr180.input

import android.content.res.Resources
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.vr180.R
import kotlin.math.abs

/**
 * Records for the key test page: only sent in by MainActivity while the test page is open (active = true).
 * Each controller and mode sends different signals; this page lets the user see exactly what is received.
 */
object InputLog {
    @Volatile var active = false
    val lines = mutableStateListOf<String>()

    /** String resources for the log text, passed in when the test page opens; nothing is logged if absent. */
    @Volatile var resources: Resources? = null

    /** The profile currently selected on the test page; the log shows what the app would do under it. */
    @Volatile var choice = ControllerChoice.AUTO

    /** Name of the controller that last sent a signal, so the test page can show which profile "auto" resolved to. */
    var lastDevice by mutableStateOf<String?>(null)

    private val lastBucket = HashMap<Int, Int>()
    private var lastMouseMs = 0L
    private var lastTriggerAt = -ControllerInput.TRIGGER_DEDUP_MS

    fun clear() { lines.clear(); lastBucket.clear() }

    private fun add(s: String) {
        lines.add(0, s)
        if (lines.size > 60) lines.removeAt(lines.size - 1)
    }

    fun onKey(e: KeyEvent) {
        if (e.action != KeyEvent.ACTION_DOWN || e.repeatCount > 0) return
        val res = resources ?: return
        e.device?.name?.let { lastDevice = it }
        val name = KeyEvent.keyCodeToString(e.keyCode).removePrefix("KEYCODE_")
        val action = choice.resolve(e.device?.name).map(e.keyCode)
        val mapped = "→ " + res.getString(
            action?.let { ControllerInput.label(it) }
                ?: if (e.keyCode == KeyEvent.KEYCODE_VOLUME_UP || e.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)
                    R.string.ui_log_volume_system else R.string.ui_log_unknown_key,
        )
        val line = res.getString(R.string.ui_log_key, name, e.keyCode, mapped, e.device?.name ?: "?")
        // Same rule as ControllerInput: in the one-handed profile, the A + R2 from one trigger press counts once
        if (action == VrAction.TRIGGER && e.keyCode in ControllerInput.TRIGGER_KEYS) {
            if (e.eventTime - lastTriggerAt < ControllerInput.TRIGGER_DEDUP_MS) {
                add(res.getString(R.string.ui_log_trigger_dedup, line))
                return
            }
            lastTriggerAt = e.eventTime
        }
        add(line)
    }

    fun onMotion(e: MotionEvent) {
        val res = resources ?: return
        val src = e.source
        fun has(s: Int) = (src and s) == s
        if (has(InputDevice.SOURCE_MOUSE) || has(InputDevice.SOURCE_TOUCHPAD)) {
            val now = e.eventTime
            if (now - lastMouseMs > 800) {
                lastMouseMs = now
                add(res.getString(R.string.ui_log_mouse, e.device?.name ?: "?"))
            }
            return
        }
        if (e.action != MotionEvent.ACTION_MOVE) return
        val dev = e.device ?: return
        lastDevice = dev.name
        // Only log when an axis is pushed to its end or released, to avoid flooding the log
        for (r in dev.motionRanges) {
            val axis = r.axis
            val v = e.getAxisValue(axis)
            val bucket = when { v > 0.6f -> 1; v < -0.6f -> -1; abs(v) < 0.3f -> 0; else -> lastBucket[axis] ?: 0 }
            if (bucket != (lastBucket[axis] ?: 0)) {
                lastBucket[axis] = bucket
                if (bucket != 0) {
                    val name = MotionEvent.axisToString(axis).removePrefix("AXIS_")
                    // The player only reads the left stick (X/Y) and the D-pad (HAT_X/HAT_Y)
                    val use = "→ " + res.getString(when (axis) {
                        MotionEvent.AXIS_X, MotionEvent.AXIS_HAT_X ->
                            if (bucket > 0) R.string.ui_action_right else R.string.ui_action_left
                        MotionEvent.AXIS_Y, MotionEvent.AXIS_HAT_Y ->
                            if (bucket > 0) R.string.ui_action_down else R.string.ui_action_up
                        MotionEvent.AXIS_GAS, MotionEvent.AXIS_RTRIGGER,
                        MotionEvent.AXIS_BRAKE, MotionEvent.AXIS_LTRIGGER -> R.string.ui_log_axis_trigger
                        else -> R.string.ui_log_axis_unused
                    })
                    add(res.getString(R.string.ui_log_axis, name, if (bucket > 0) "+" else "−", use, dev.name))
                }
            }
        }
    }
}
