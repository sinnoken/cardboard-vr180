package com.example.vr180.model

import android.content.Context
import androidx.annotation.StringRes
import com.example.vr180.R

/**
 * Display name of a profile on screen. Built-in profiles look up a translated name by id (following the system language);
 * a user's own profile uses its saved name.
 */
fun LensProfile.displayName(context: Context): String {
    if (!isPreset) return name
    val res = when (id) {
        LensProfile.CARDBOARD_DEFAULT_ID -> R.string.ui_preset_cardboard_default
        LensProfile.CARDBOARD_V2_ID -> R.string.ui_preset_cardboard_v2
        LensProfile.GENERIC_CENTER_ID -> R.string.ui_preset_generic_center
        else -> return name           // Built-in profiles added later that are not translated yet fall back to name
    }
    return context.getString(res)
}

/** Display name of a video type: shared by the VR menu and the phone list. */
@get:StringRes
val VideoLayout.labelRes: Int
    get() = when (this) {
        VideoLayout.AUTO -> R.string.player_layout_auto
        VideoLayout.VR180 -> R.string.player_layout_vr180
        VideoLayout.FLAT -> R.string.player_layout_flat
        VideoLayout.FLAT_SBS -> R.string.player_layout_flat_sbs
    }
