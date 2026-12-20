package com.example.vr180.player

import com.example.vr180.model.LensProfile
import com.example.vr180.model.VerticalAlignment

// Pure calculations used by the player, kept outside the Activity so they can be unit-tested on the JVM.

/** Half horizontal angle of the theater screen at zoom 1.0 (45 degrees gives a full 90-degree width). */
const val THEATER_HALF_WIDTH_TAN = 1f

/** A side-by-side frame whose aspect ratio reaches this value counts as full-width side-by-side (each eye keeps its half of the original ratio, e.g. 32:9);
 *  below it is half-width side-by-side (HSBS: each eye is squeezed to half the width in a 16:9 frame, so playback stretches it back to 16:9). */
private const val FULL_SBS_MIN_ASPECT = 2.5f

/**
 * Half width and half height (tan of the angle) of the theater screen. videoAspect is the aspect ratio of the whole frame.
 * zoom is the control bar's zoom (1.0 = full width 90 degrees).
 */
fun theaterScreenHalf(videoAspect: Float, sideBySide: Boolean, zoom: Float): Pair<Float, Float> {
    val fullSbs = sideBySide && videoAspect >= FULL_SBS_MIN_ASPECT
    val eyeAspect = (if (fullSbs) videoAspect / 2f else videoAspect).takeIf { it > 0f } ?: (16f / 9f)
    val halfW = THEATER_HALF_WIDTH_TAN * zoom
    return halfW to halfW / eyeAspect
}

/** Hold time on rewind or fast-forward → jump size: the step goes up one level every half second: 10 s, 30 s, 1 min, 2 min, 5 min, 10 min. */
fun seekStepMs(heldMs: Long): Long = when {
    heldMs < 500 -> 10_000L
    heldMs < 1_000 -> 30_000L
    heldMs < 1_500 -> 60_000L
    heldMs < 2_000 -> 120_000L
    heldMs < 2_500 -> 300_000L
    else -> 600_000L
}

/** Hold time on the left or right of a numeric item → how many steps each auto-repeat moves. */
fun stepsFor(heldMs: Long): Int = when {
    heldMs < 1_000 -> 1
    heldMs < 2_000 -> 3
    heldMs < 3_000 -> 6
    else -> 12
}

/** Milliseconds to "m:ss", or "h:mm:ss" beyond one hour. */
fun fmtTime(ms: Long): String {
    val t = ms / 1000
    val h = t / 3600; val m = (t % 3600) / 60; val sec = t % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

/** Moves the picture up (up > 0) or down by |up| mm, converted to lensHeightMm relative to the baseline. */
fun moveLensVertical(l: LensProfile, up: Float): LensProfile = when (l.alignment) {
    VerticalAlignment.BOTTOM -> l.copy(lensHeightMm = (l.lensHeightMm + up).coerceAtLeast(0f))
    VerticalAlignment.TOP -> l.copy(lensHeightMm = (l.lensHeightMm - up).coerceAtLeast(0f))
    VerticalAlignment.CENTER -> l.copy(lensHeightMm = (l.lensHeightMm + up).coerceIn(-30f, 30f))
}

/**
 * Changes the vertical baseline of the lens center and converts lensHeightMm at the same time, so the lens center's actual position on the screen stays the same.
 * When screenHeightMm is unknown (≤ 0), only the baseline can be changed directly.
 */
fun changeLensAlignment(l: LensProfile, to: VerticalAlignment, screenHeightMm: Float): LensProfile {
    if (screenHeightMm <= 0f) return l.copy(alignment = to)
    val h = screenHeightMm
    val fromBottom = when (l.alignment) {
        VerticalAlignment.BOTTOM -> l.lensHeightMm
        VerticalAlignment.TOP -> h - l.lensHeightMm
        VerticalAlignment.CENTER -> h / 2f + l.lensHeightMm
    }
    val value = when (to) {
        VerticalAlignment.BOTTOM -> fromBottom
        VerticalAlignment.TOP -> h - fromBottom
        VerticalAlignment.CENTER -> fromBottom - h / 2f
    }
    return l.copy(alignment = to, lensHeightMm = value)
}

/** Resume: a watch under 5 seconds is not recorded; watching the last 30 seconds counts as finished, so the next play starts from the beginning. If durMs ≤ 0 (unknown length), only the first rule applies. */
fun worthResuming(posMs: Long, durMs: Long): Boolean =
    posMs >= 5_000 && (durMs <= 0 || posMs < durMs - 30_000)

/** Normalizes an angle to (-180, 180]. */
fun wrap180(v: Float): Float {
    var x = v
    while (x > 180f) x -= 360f
    while (x < -180f) x += 360f
    return x
}
