package com.example.vr180.vrui

import android.content.Context
import com.example.vr180.R
import com.example.vr180.model.LensProfile
import com.example.vr180.model.SceneCalib
import com.example.vr180.model.VerticalAlignment
import com.example.vr180.model.displayName
import com.example.vr180.player.changeLensAlignment
import com.example.vr180.player.moveLensVertical
import com.example.vr180.player.wrap180
import com.example.vr180.render.M3
import com.example.vr180.render.VrRenderer
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Yaw and pitch (radians) with rotY(yaw)·rotX(pitch)·c = (0, 0, -1). There are two solutions; this is the one with the pitch within ±90°.
 * The other one gives an upside-down picture when c points behind the video's own forward.
 */
internal fun yawPitchToFront(c: FloatArray): Pair<Float, Float> {
    val r = sqrt(c[1] * c[1] + c[2] * c[2])
    return if (c[2] <= 0f) atan2(c[0], r) to atan2(-c[1], -c[2])
    else atan2(c[0], -r) to atan2(c[1], c[2])
}

/** What the calibration page needs from the playback view. All calls are on the GL thread only. */
internal interface CalibrationHost {
    val renderer: VrRenderer
    val menu: VrMenu
    /** Head direction of the most recent frame. */
    val lastHead: FloatArray
    /** Runs [edit] once this video's scene calibration is known; shows a message while it is still being read. */
    fun editScene(edit: () -> Unit)
    /** Show a message in the status line (the status line is redrawn on the main thread). */
    fun postMessage(text: String)
    fun saveScene(s: SceneCalib)
    /** Saves in the background and shows the result. */
    fun saveLens(l: LensProfile)
    fun backToMain()
}

/**
 * Menu pages for lens calibration and this video's calibration (scene calibration).
 * All members are accessed on the GL thread only.
 */
internal class CalibrationPages(private val context: Context, private val host: CalibrationHost) {

    companion object {
        const val CALIB_PANEL_PITCH = -36f
    }

    private val renderer get() = host.renderer
    private val menu get() = host.menu

    private var lensBeforeEdit: LensProfile? = null
    private var sceneBeforeEdit: SceneCalib? = null
    var aiming = false                      // waiting for the user to press a key to set the forward direction

    fun isCalibPage(p: MenuPage?) =
        p === lensPage || p === scenePage || p === sceneAdvancedPage || p === aimPage

    /** Leaving the calibration page without pressing "Save": revert changes and show a notice. */
    private fun discardCalibration() {
        when (menu.page) {
            lensPage -> lensBeforeEdit?.let { renderer.lens = it }
            scenePage, sceneAdvancedPage, aimPage -> sceneBeforeEdit?.let { renderer.scene = it }
            else -> return
        }
        host.postMessage(context.getString(R.string.player_calib_discarded))
    }

    // ---- This video's calibration (scene calibration) ----

    fun openScene() = host.editScene {
        sceneBeforeEdit = renderer.scene
        renderer.guide = true
        menu.open(scenePage)
        menu.placeInFront(host.lastHead, CALIB_PANEL_PITCH)
    }

    private fun sceneStep(
        label: String, step: Float, get: (SceneCalib) -> Float, set: (SceneCalib, Float) -> SceneCalib,
    ) = MenuItem.Stepper(
        label,
        value = { "%+.2f°".format(get(renderer.scene)) },
        dec = { renderer.scene = set(renderer.scene, wrap180(get(renderer.scene) - step)) },
        inc = { renderer.scene = set(renderer.scene, wrap180(get(renderer.scene) + step)) },
    )

    val scenePage: MenuPage by lazy {
        MenuPage(
            title = { context.getString(R.string.player_video_calibration) },
            hint = { context.getString(R.string.player_scene_hint) },
            rows = listOf(
                listOf(MenuItem.Button({ context.getString(R.string.player_set_forward_aim) }) {
                    aiming = true
                    menu.open(aimPage)
                }),
                listOf(sceneStep(context.getString(R.string.player_horizon), 0.2f, { it.rollDeg }) { s, v -> s.copy(rollDeg = v) }),
                listOf(
                    MenuItem.Button({ context.getString(R.string.player_advanced) }) { menu.open(sceneAdvancedPage) },
                    MenuItem.Button({ context.getString(if (renderer.guide) R.string.player_guide_on else R.string.player_guide_off) }) {
                        renderer.guide = !renderer.guide
                    },
                ),
                listOf(
                    MenuItem.Button({ context.getString(R.string.player_cancel) }) { discardCalibration(); host.backToMain() },
                    MenuItem.Button({ context.getString(R.string.player_reset_all) }) { renderer.scene = SceneCalib(layout = renderer.scene.layout) },
                    MenuItem.Button({ context.getString(R.string.player_save) }) {
                        host.saveScene(renderer.scene)
                        host.backToMain()
                    },
                ),
            ),
            onBack = { discardCalibration(); host.backToMain() },
        )
    }

    /** Aim mode: the user looks at the desired forward direction and presses A or taps the screen. */
    val aimPage: MenuPage by lazy {
        MenuPage(
            title = { context.getString(R.string.player_set_forward) },
            hint = { context.getString(R.string.player_aim_hint) },
            rows = listOf(listOf(MenuItem.Button({ context.getString(R.string.player_cancel) }) { aiming = false; menu.open(scenePage) })),
            onBack = { aiming = false; menu.open(scenePage) },
        )
    }

    /**
     * Set the video direction seen by the current gaze as forward (sets both the horizontal direction and pitch; the horizon stays the same).
     * Content direction c = Rs⁻¹·g; find the new Rs' = rotY(yaw')·rotX(pitch')·rotZ(roll) so that Rs'·c = (0,0,-1).
     */
    fun captureFront() {
        val s = renderer.scene
        val rs = M3.mul(M3.rotY(rad(s.yawDeg)), M3.rotX(rad(s.pitchDeg)), M3.rotZ(rad(s.rollDeg)))
        val g = M3.apply(host.lastHead, 0f, 0f, -1f)
        val c = M3.apply(M3.transpose(rs), g[0], g[1], g[2])
        val c1 = M3.apply(M3.rotZ(rad(s.rollDeg)), c[0], c[1], c[2])
        val (yaw, pitch) = yawPitchToFront(c1)
        renderer.scene = s.copy(yawDeg = deg(yaw), pitchDeg = deg(pitch))
        aiming = false
        menu.open(scenePage)
        menu.placeInFront(host.lastHead, CALIB_PANEL_PITCH)
    }

    private val sceneAdvancedPage: MenuPage by lazy {
        MenuPage(
            title = { context.getString(R.string.player_scene_advanced_title) },
            hint = { context.getString(R.string.player_scene_advanced_hint) },
            rows = listOf(
                listOf(sceneStep(context.getString(R.string.player_yaw), 1f, { it.yawDeg }) { s, v -> s.copy(yawDeg = v) }),
                listOf(sceneStep(context.getString(R.string.player_pitch), 0.5f, { it.pitchDeg }) { s, v -> s.copy(pitchDeg = v) }),
                listOf(sceneStep(context.getString(R.string.player_eye_vertical), 0.05f, { it.eyeVerticalDeg }) { s, v -> s.copy(eyeVerticalDeg = v) }),
                listOf(sceneStep(context.getString(R.string.player_convergence), 0.1f, { it.convergenceDeg }) { s, v -> s.copy(convergenceDeg = v) }),
                listOf(
                    MenuItem.Button({ context.getString(if (renderer.scene.swapEyes) R.string.player_eyes_swapped else R.string.player_eyes_normal) }) {
                        renderer.scene = renderer.scene.copy(swapEyes = !renderer.scene.swapEyes)
                    },
                    MenuItem.Button({ context.getString(R.string.player_back) }) { menu.open(scenePage) },
                ),
            ),
            onBack = { menu.open(scenePage) },
        )
    }

    // ---- Lens calibration ----

    fun openLens() {
        lensBeforeEdit = renderer.lens
        renderer.mode = VrRenderer.Mode.CENTER
        menu.open(lensPage)
        menu.placeInFront(host.lastHead, CALIB_PANEL_PITCH)
    }

    private fun lensStep(
        label: String, step: Float, fmt: String, min: Float, max: Float,
        get: (LensProfile) -> Float, set: (LensProfile, Float) -> LensProfile,
    ) = MenuItem.Stepper(
        label,
        value = { fmt.format(get(renderer.lens)) },
        dec = { renderer.lens = set(renderer.lens, (get(renderer.lens) - step).coerceIn(min, max)) },
        inc = { renderer.lens = set(renderer.lens, (get(renderer.lens) + step).coerceIn(min, max)) },
    )

    val lensPage: MenuPage by lazy {
        MenuPage(
            title = { context.getString(R.string.player_lens_calibration) },
            hint = {
                context.getString(R.string.player_lens_profile, renderer.lens.displayName(context)) + "\n" + context.getString(
                    when (renderer.mode) {
                        VrRenderer.Mode.CENTER -> R.string.player_lens_hint_center
                        VrRenderer.Mode.NONIUS -> R.string.player_lens_hint_nonius
                        else -> R.string.player_lens_hint_grid
                    }
                )
            },
            rows = listOf(
                listOf(
                    MenuItem.Button({ mark(renderer.mode == VrRenderer.Mode.CENTER) + context.getString(R.string.player_pattern_center) }) {
                        renderer.mode = VrRenderer.Mode.CENTER
                    },
                    MenuItem.Button({ mark(renderer.mode == VrRenderer.Mode.NONIUS) + context.getString(R.string.player_pattern_nonius) }) {
                        renderer.mode = VrRenderer.Mode.NONIUS
                    },
                    MenuItem.Button({ mark(renderer.mode == VrRenderer.Mode.GRID) + context.getString(R.string.player_pattern_grid) }) {
                        renderer.mode = VrRenderer.Mode.GRID
                    },
                ),
                listOf(
                    lensStep(context.getString(R.string.player_offset_x), 0.5f, "%+.1f mm", -30f, 30f, { it.offsetXMm }) { l, v -> l.copy(offsetXMm = v) },
                    lensStep(context.getString(R.string.player_tilt), 0.2f, "%+.1f°", -10f, 10f, { it.tiltDeg }) { l, v -> l.copy(tiltDeg = v) },
                ),
                listOf(
                    MenuItem.Stepper(
                        context.getString(R.string.player_vertical_position),
                        value = {
                            if (renderer.lens.alignment == VerticalAlignment.CENTER) "%+.1f mm".format(renderer.lens.lensHeightMm)
                            else "%.1f mm".format(renderer.lens.lensHeightMm)
                        },
                        // The − / + for "up/down position" always mean the picture moves down / up; when anchored to the top edge, the numeric direction is reversed
                        dec = { renderer.lens = moveLensVertical(renderer.lens, -0.5f) },
                        inc = { renderer.lens = moveLensVertical(renderer.lens, +0.5f) },
                    ),
                    MenuItem.Button({
                        context.getString(
                            when (renderer.lens.alignment) {
                                VerticalAlignment.BOTTOM -> R.string.player_reference_bottom
                                VerticalAlignment.CENTER -> R.string.player_reference_center
                                VerticalAlignment.TOP -> R.string.player_reference_top
                            }
                        )
                    }) {
                        // Only changes the display format: the value is converted by screen height; the picture does not jump
                        val all = VerticalAlignment.entries
                        val next = all[(renderer.lens.alignment.ordinal + 1) % all.size]
                        renderer.lens = changeLensAlignment(renderer.lens, next, renderer.screenHeightMm)
                    },
                ),
                listOf(lensStep(context.getString(R.string.player_lens_separation), 0.2f, "%.1f mm", 45f, 80f, { it.interLensMm }) { l, v -> l.copy(interLensMm = v) }),
                listOf(lensStep(context.getString(R.string.player_screen_to_lens), 0.2f, "%.1f mm", 20f, 70f, { it.screenToLensMm }) { l, v -> l.copy(screenToLensMm = v) }),
                listOf(
                    lensStep("k1", 0.01f, "%.2f", -0.5f, 1.5f, { it.k1 }) { l, v -> l.copy(k1 = v) },
                    lensStep("k2", 0.01f, "%.2f", -0.5f, 1.5f, { it.k2 }) { l, v -> l.copy(k2 = v) },
                ),
                listOf(lensStep(context.getString(R.string.player_half_fov), 1f, "%.0f°", 30f, 75f, { it.halfFovDeg }) { l, v -> l.copy(halfFovDeg = v) }),
                listOf(
                    MenuItem.Button({ context.getString(R.string.player_cancel) }) { discardCalibration(); host.backToMain() },
                    MenuItem.Button({ context.getString(R.string.player_cardboard_defaults) }) {
                        // Only changes the value and keeps the current profile name; it is written only when "Save" is pressed
                        val cur = renderer.lens
                        renderer.lens = LensProfile.cardboardDefault().copy(id = cur.id, name = cur.name)
                    },
                    MenuItem.Button({ context.getString(R.string.player_save) }) {
                        val l = renderer.lens
                        // The default profile is never modified: calibration results made from the default are saved as a new profile
                        val toSave = if (l.isPreset) l.copy(
                            id = java.util.UUID.randomUUID().toString(),
                            name = context.getString(R.string.player_my_viewer_name, l.displayName(context)),
                        ) else l
                        renderer.lens = toSave
                        host.saveLens(toSave)
                        host.backToMain()
                    },
                ),
            ),
            onBack = { discardCalibration(); host.backToMain() },
        )
    }

    private fun mark(on: Boolean) = if (on) "● " else "○ "
    private fun rad(deg: Float) = Math.toRadians(deg.toDouble()).toFloat()
    private fun deg(rad: Float) = Math.toDegrees(rad.toDouble()).toFloat()
}
