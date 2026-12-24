package com.example.vr180.render

import kotlin.math.ceil
import kotlin.math.floor

/**
 * Half side (tan angle on the screen) of the square around the lens center that contains every pixel the shader does not paint black, or null for no bound.
 * The shader shows a pixel when t·(1 + k1·r² + k2·r⁴) stays within maxTan on both axes. With k1, k2 ≥ 0 that grows with t and is smallest on the axes,
 * so solving it there gives the exact square. A negative coefficient can fold back, so there is no simple bound.
 */
internal fun visibleHalfTan(k1: Float, k2: Float, maxTan: Float): Float? {
    if (k1 < 0f || k2 < 0f) return null
    var lo = 0f
    var hi = maxTan
    repeat(24) {
        val t = (lo + hi) / 2f
        val t2 = t * t
        if (t * (1f + k1 * t2 + k2 * t2 * t2) <= maxTan) lo = t else hi = t
    }
    return hi
}

/** Pixels [start, start + size) covering center ± half, one pixel wider for rounding and clamped to [min, max). */
internal fun pixelSpan(center: Float, half: Float, min: Int, max: Int): Pair<Int, Int> {
    val from = (floor(center - half).toInt() - 1).coerceIn(min, max)
    val to = (ceil(center + half).toInt() + 1).coerceIn(min, max)
    return from to to - from
}
