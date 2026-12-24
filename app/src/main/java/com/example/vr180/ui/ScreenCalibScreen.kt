package com.example.vr180.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.rememberSliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.vr180.R
import com.example.vr180.data.ProfileStore

/** International standard size of ID-1 cards such as credit and transit cards (ISO/IEC 7810). */
private const val CARD_W_MM = 53.98f   // Portrait: short edge left/right
private const val CARD_H_MM = 85.60f

/**
 * Screen size calibration. The DPI the phone reports is often inaccurate, while eye distance and lens position are converted to pixels from millimeters,
 * so a physical card is held against the screen to measure pixels per millimeter directly.
 */
@Composable
fun ScreenCalibScreen(store: ProfileStore) {
    val dm = LocalContext.current.resources.displayMetrics
    val systemPxPerMm = (dm.xdpi + dm.ydpi) / 2f / 25.4f
    val device = remember { store.loadDevice() }
    // The slider state is the single source of truth: the slider and the +/- buttons both write it.
    // Auto-snap clamps every write to trackRange; turn it off so the +/- buttons can still go past ±15%
    // (phones whose reported density is further off, or values saved that way). Dragging still clamps.
    val scaleState = rememberSliderState(
        value = if (device.pxPerMm > 0f) device.pxPerMm / systemPxPerMm else 1f,
        trackRange = 0.85f..1.15f,
    ).also { it.shouldAutoSnap = false }
    val scale = scaleState.value
    var saved by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val accent = MaterialTheme.colorScheme.primary
    val pxPerMm = systemPxPerMm * scale

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.ui_calib_hint))
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val w = CARD_W_MM * pxPerMm
                val h = CARD_H_MM * pxPerMm
                val tl = Offset((size.width - w) / 2f, (size.height - h) / 2f)
                drawRoundRect(accent, tl, Size(w, h), CornerRadius(3.18f * pxPerMm), style = Stroke(2f))
                // Crosshair center lines for alignment
                drawLine(accent.copy(alpha = 0.4f), Offset(size.width / 2, tl.y), Offset(size.width / 2, tl.y + h))
                drawLine(accent.copy(alpha = 0.4f), Offset(tl.x, size.height / 2), Offset(tl.x + w, size.height / 2))
            }
        }
        Text(stringResource(R.string.ui_calib_value, pxPerMm, systemPxPerMm),
            style = MaterialTheme.typography.bodySmall)
        Slider(state = scaleState, onValueChange = { scaleState.value = it; saved = false })
        // Save gets its own row: with the English labels the three buttons do not fit on one row
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { scaleState.value -= 0.001f; saved = false }) { Text(stringResource(R.string.ui_calib_smaller)) }
            OutlinedButton(onClick = { scaleState.value += 0.001f; saved = false }) { Text(stringResource(R.string.ui_calib_larger)) }
        }
        Button(onClick = {
            saved = store.saveDevice(store.loadDevice().copy(pxPerMm = pxPerMm))
            failed = !saved
        }) { Text(stringResource(if (saved) R.string.ui_saved else R.string.ui_save)) }
        if (failed) Text(stringResource(R.string.ui_save_failed), color = MaterialTheme.colorScheme.error)
    }
}
