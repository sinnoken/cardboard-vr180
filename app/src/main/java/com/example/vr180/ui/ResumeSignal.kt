package com.example.vr180.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * Number of times the phone screen returned to the foreground (incremented in MainActivity.onResume). When returning from the player,
 * lists re-read data recorded during playback (e.g. video type) based on this, so no lifecycle-compose dependency is needed.
 */
object ResumeSignal {
    var count by mutableIntStateOf(0)
}
