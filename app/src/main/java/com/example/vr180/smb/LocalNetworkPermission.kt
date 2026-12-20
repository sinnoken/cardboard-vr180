package com.example.vr180.smb

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Starting with Android 17 (API 37), apps with targetSdk ≥ 37 are blocked from local network access by default,
 * and must obtain ACCESS_LOCAL_NETWORK at runtime (part of the "Nearby devices" permission group).
 * Older Android versions do not have this permission and are treated as allowed.
 */
object LocalNetworkPermission {
    const val NAME = "android.permission.ACCESS_LOCAL_NETWORK"

    val required: Boolean get() = Build.VERSION.SDK_INT >= 37

    fun granted(context: Context): Boolean =
        !required || ContextCompat.checkSelfPermission(context, NAME) == PackageManager.PERMISSION_GRANTED
}
