package com.example.vr180.input

import android.content.Context
import android.view.KeyEvent
import androidx.annotation.StringRes
import com.example.vr180.R

/**
 * Button profile. The same keycode sits at different physical positions on different controllers, so the action is chosen by profile.
 * The mapping table is also listed in the "Controls" section of the README.
 */
enum class ControllerProfile(@StringRes val labelRes: Int) {
    /** Regular two-handed gamepad, remote, and keyboard. */
    STANDARD(R.string.ui_profile_standard),

    /**
     * One-handed controller (e.g. MOCUTE-052): top row B and SELECT, diamond below with X at 12 o'clock, Y at 3, R1 at 6, START at 9,
     * the back trigger sends A + R2 at once. Ordered by physical position: the left and right pair is volume down and up, the bottom and trigger confirm, and the top one toggles the menu.
     * Rewind, fast-forward, and previous or next are handled by the stick (when the menu is closed).
     */
    ONE_HAND(R.string.ui_profile_one_hand);

    fun map(keyCode: Int): VrAction? = when (this) {
        STANDARD -> standard(keyCode)
        ONE_HAND -> when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_X -> VrAction.MENU
            KeyEvent.KEYCODE_BUTTON_Y -> VrAction.VOL_UP
            KeyEvent.KEYCODE_BUTTON_START -> VrAction.VOL_DOWN
            KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_R2 -> VrAction.TRIGGER
            else -> standard(keyCode)
        }
    }

    /** Mapping table shown on the key test page: (physical key, action), with strings in the context's language. */
    fun legend(context: Context): List<Pair<String, String>> {
        fun s(@StringRes id: Int) = context.getString(id)
        return when (this) {
            STANDARD -> listOf(
                s(R.string.ui_legend_dpad_stick) to s(R.string.ui_legend_move),
                "A" to s(R.string.ui_action_select),
                "B" to s(R.string.ui_action_back),
                s(R.string.ui_legend_start_y) to s(R.string.ui_action_menu),
                s(R.string.ui_legend_x_select) to s(R.string.ui_action_recenter),
                s(R.string.ui_legend_l1_r1) to s(R.string.ui_legend_seek),
                "R2" to s(R.string.ui_legend_play_pause),
            )
            ONE_HAND -> listOf(
                s(R.string.ui_legend_stick) to s(R.string.ui_legend_move),
                s(R.string.ui_legend_trigger_r1) to s(R.string.ui_legend_trigger_action),
                s(R.string.ui_legend_x_12) to s(R.string.ui_action_menu),
                s(R.string.ui_legend_start_y_one_hand) to s(R.string.ui_legend_volume),
                "B" to s(R.string.ui_action_back),
                "SELECT" to s(R.string.ui_action_recenter),
            )
        }
    }

    private companion object {
        fun standard(keyCode: Int): VrAction? = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> VrAction.UP
            KeyEvent.KEYCODE_DPAD_DOWN -> VrAction.DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> VrAction.LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> VrAction.RIGHT
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> VrAction.SELECT
            KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> VrAction.BACK
            KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_MENU -> VrAction.MENU
            KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_SELECT,
            KeyEvent.KEYCODE_BUTTON_THUMBL -> VrAction.RECENTER
            KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_MEDIA_REWIND,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> VrAction.SEEK_BACK
            KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_MEDIA_NEXT -> VrAction.SEEK_FWD
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_SPACE,
            KeyEvent.KEYCODE_BUTTON_R2 -> VrAction.PLAY_PAUSE
            else -> null
        }
    }
}

/** The user's choice: chosen automatically by controller name, or always use one fixed profile. Stored in controller.json. */
enum class ControllerChoice(@StringRes val labelRes: Int) {
    AUTO(R.string.ui_choice_auto),
    STANDARD(R.string.ui_profile_standard),
    ONE_HAND(R.string.ui_profile_one_hand);

    fun resolve(deviceName: String?): ControllerProfile = when (this) {
        STANDARD -> ControllerProfile.STANDARD
        ONE_HAND -> ControllerProfile.ONE_HAND
        AUTO -> if (ONE_HAND_NAMES.any { deviceName.orEmpty().contains(it, ignoreCase = true) })
            ControllerProfile.ONE_HAND else ControllerProfile.STANDARD
    }

    companion object {
        /** Known name fragments of one-handed controllers. */
        private val ONE_HAND_NAMES = listOf("MOCUTE")

        fun parse(s: String?): ControllerChoice = entries.firstOrNull { it.name == s } ?: AUTO
    }
}
