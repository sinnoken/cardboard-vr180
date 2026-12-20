package com.example.vr180.tracking

import com.example.vr180.render.M3

/**
 * Head direction after recentering (world ← screen).
 *
 * - Horizontal only (full = false): cancels only the horizontal yaw0 at recenter time; pitch and roll stay locked to gravity, so the horizon stays aligned with the real world.
 * - Full (full = true): uses the full orientation ref at recenter time as the base; lying down or on your side and pressing recenter makes the video appear upright in front of you;
 *   the cost is that the horizon is no longer aligned with gravity, so recenter again after changing posture.
 *
 * Both first apply the horizontal drift compensation drift (rotation about the world vertical axis).
 *
 * @param g current head direction (GL world ← screen)
 * @param ref g at recenter time (used only by full)
 * @param yaw0 horizontal direction at recenter time (used only by horizontal-only)
 * @param drift compensation angle accumulated after recentering (radians)
 */
fun recenteredHead(g: FloatArray, ref: FloatArray, yaw0: Float, drift: Float, full: Boolean): FloatArray =
    if (full) M3.mul(M3.transpose(ref), M3.mul(M3.rotY(drift), g))
    else M3.mul(M3.rotY(yaw0 + drift), g)
