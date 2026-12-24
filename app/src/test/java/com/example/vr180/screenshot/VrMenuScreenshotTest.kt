package com.example.vr180.screenshot

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.Surface
import com.example.vr180.R
import com.example.vr180.model.LensProfile
import com.example.vr180.model.SceneCalib
import com.example.vr180.render.M3
import com.example.vr180.render.VrRenderer
import com.example.vr180.tracking.HeadTracker
import com.example.vr180.vrui.CalibrationHost
import com.example.vr180.vrui.CalibrationPages
import com.example.vr180.vrui.MenuPage
import com.example.vr180.vrui.PlayerPages
import com.example.vr180.vrui.PlayerPagesHost
import com.example.vr180.vrui.VrMenu
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Saves the VR menu panels as PNGs, next to the phone screenshots. VrMenu draws each page on a bitmap before OpenGL places it in space, so the real
 * pages can be checked for cut-off text without a headset. Size in space, sharpness and gaze control still need a device.
 */
abstract class VrMenuScreenshotTest(private val lang: String) {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val head = M3.identity()
    private val menu = VrMenu()
    private val renderer = VrRenderer(HeadTracker(context, Surface.ROTATION_90)) {}

    private var title = "Iceland trip vr"
    private var message = ""
    private var failed = false

    private val calib = CalibrationPages(context, object : CalibrationHost {
        override val renderer get() = this@VrMenuScreenshotTest.renderer
        override val menu get() = this@VrMenuScreenshotTest.menu
        override val lastHead get() = head
        override fun editScene(edit: () -> Unit) = edit()
        override fun postMessage(text: String) {}
        override fun saveScene(s: SceneCalib) {}
        override fun saveLens(l: LensProfile) {}
        override fun backToMain() {}
    })

    private val pages = PlayerPages(context, object : PlayerPagesHost {
        override val renderer get() = this@VrMenuScreenshotTest.renderer
        override val menu get() = this@VrMenuScreenshotTest.menu
        override val calib get() = this@VrMenuScreenshotTest.calib
        override val videoTitle get() = title
        override val message get() = this@VrMenuScreenshotTest.message
        override val deviceInfo get() = context.getString(R.string.player_status_decoder, "c2.qti.hevc.decoder") + " · " +
            context.getString(R.string.player_status_controller, context.getString(R.string.player_not_connected))
        override val posMs = 754_000L
        override val durMs = 2_535_000L
        override val playing = true
        override val playerFailed get() = failed
        override val playerEnded = false
        override val fullRecenter = false
        override fun hasNeighbor(d: Int) = d > 0
        override fun startPlayback() {}
        override fun playButton() {}
        override fun seekBy(ms: Long) {}
        override fun seekTo(ms: Long) {}
        override fun switchVideo(d: Int) {}
        override fun recenter() {}
        override fun toggleFullRecenter() {}
        override fun cycleLayout() {}
        override fun closeMenu() {}
        override fun finish() {}
    })

    /** Same order as the player's status line: the message, then what is playing. */
    private fun status() = listOf(
        message,
        listOf(context.getString(R.string.player_status_variant, "8K", 1, 2), "7680×3840").joinToString(" · "),
    ).filter { it.isNotBlank() }.joinToString("\n")

    private fun capture(name: String) {
        menu.status = status()
        menu.invalidate()
        assertTrue(menu.onFrame(head))
        // The panel is partly transparent: put it on a mid-gray "video"
        val image = Bitmap.createBitmap(menu.bitmap.width, menu.bitmap.height, Bitmap.Config.ARGB_8888)
        Canvas(image).apply { drawColor(Color.rgb(110, 120, 130)); drawBitmap(menu.bitmap, 0f, 0f, null) }
        val file = File("build/outputs/roborazzi/${lang}_vr_$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    private fun capture(name: String, page: MenuPage) {
        menu.show(page, head)
        capture(name)
    }

    @Test fun startWithLongTitle() {
        title = "2025-08-14 Iceland south coast waterfalls and black sand beach full day tour vr180"
        capture("start", pages.startPage)
    }

    @Test fun controlBar() = capture("bar", pages.mainPage)

    @Test fun controlBarWithError() {
        failed = true
        message = context.getString(R.string.player_error_retry_hint, context.getString(R.string.ui_error_logon_failure))
        capture("bar_error", pages.mainPage)
    }

    @Test fun settings() = capture("settings", pages.settingsPage)

    @Test fun settingsWithResult() {
        message = context.getString(R.string.player_scene_saved_phone_only)
        capture("settings_result", pages.settingsPage)
    }

    @Test fun videoCalibration() {
        menu.show(pages.settingsPage, head)
        calib.openScene()
        capture("video_calibration")
        capture("video_calibration_advanced", calib.sceneAdvancedPage)
    }

    @Test fun lensCalibration() {
        menu.show(pages.settingsPage, head)
        calib.openLens()
        capture("lens_center")
        renderer.mode = VrRenderer.Mode.NONIUS
        capture("lens_ipd")
        renderer.mode = VrRenderer.Mode.GRID
        capture("lens_grid")
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VrMenuScreenshotTestEn : VrMenuScreenshotTest("en")

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW")
class VrMenuScreenshotTestZh : VrMenuScreenshotTest("zh")
