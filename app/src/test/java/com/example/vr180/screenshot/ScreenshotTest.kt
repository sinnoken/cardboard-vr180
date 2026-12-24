package com.example.vr180.screenshot

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.vr180.R
import com.example.vr180.data.ProfileStore
import com.example.vr180.model.SmbConnection
import com.example.vr180.model.SmbProfile
import com.example.vr180.model.VideoLayout
import com.example.vr180.source.FileSource
import com.example.vr180.source.FsEntry
import com.example.vr180.source.SidecarRef
import com.example.vr180.ui.BrowserScreen
import com.example.vr180.ui.HomeScreen
import com.example.vr180.ui.ScreenCalibScreen
import com.example.vr180.ui.SettingsScreen
import com.example.vr180.ui.SmbEditScreen
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the phone screens with demo data and saves PNGs (recorded in CI with -Proborazzi.test.record=true).
 * The images are used to check layouts before a device test and in the README. VR playback (OpenGL) cannot
 * be rendered here and still needs a device.
 */
abstract class ScreenshotTest(private val lang: String) {
    @get:Rule val compose = createComposeRule()

    private val store by lazy { ProfileStore(RuntimeEnvironment.getApplication()) }

    /** waitForTexts: content loaded off the main thread (Dispatchers.IO), which the compose test does not wait for. */
    private fun show(vararg waitForTexts: String, content: @Composable () -> Unit) {
        compose.setContent { MaterialTheme(colorScheme = lightColorScheme()) { Surface { content() } } }
        for (text in waitForTexts) {
            compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        }
        compose.waitForIdle()
    }

    private fun capture(name: String, vararg waitForTexts: String, content: @Composable () -> Unit) {
        show(*waitForTexts, content = content)
        compose.onRoot().captureRoboImage(path(name))
    }

    /** The whole screen: menus and dialogs are separate windows, which onRoot() does not cover. */
    @OptIn(ExperimentalRoborazziApi::class)
    private fun captureScreen(name: String) {
        compose.waitForIdle()
        captureScreenRoboImage(path(name))
    }

    private fun path(name: String) = "build/outputs/roborazzi/${lang}_$name.png"

    private fun text(id: Int) = RuntimeEnvironment.getApplication().getString(id)

    private val livingRoom = SmbProfile("demo-1", "Living room NAS", SmbConnection("192.168.1.20", "video", "me", "secret"))

    @Test fun home() {
        store.saveSmbProfiles(listOf(livingRoom, SmbProfile("demo-2", conn = SmbConnection("192.168.1.20", "kids"))))
        store.saveFolders(listOf(ProfileStore.LocalFolder("content://demo/tree/movies", "Movies")))
        capture("home") { HomeScreen(store, editNas = {}, openSource = {}) }
    }

    @Test fun browser() {
        // One hand-set type, so the list shows both badge styles
        store.saveManualType(DemoSource.sidecar("", "Family dinner").key, VideoLayout.FLAT)
        // The scan and the type records load separately; wait for both so the hand-set badge is in the image
        capture("browser", "Iceland trip vr", "2D ✎") { BrowserScreen(DemoSource, store) }
    }

    @Test fun browserMenus() {
        show("Iceland trip vr") { BrowserScreen(DemoSource, store) }
        compose.onNodeWithText(text(R.string.ui_sort_name), substring = true).performClick()
        captureScreen("browser_sort")
        // The open menu shows the direction too, so pick a sort that is only in the menu; the menu closes and the chip follows
        compose.onNodeWithText(text(R.string.ui_sort_size)).performClick()
        val size = text(R.string.ui_sort_size)
        compose.onNodeWithText("$size ↓", substring = true).performClick()   // Largest first by default
        compose.onNodeWithText("$size ↓").performClick()                      // The same sort again flips the direction
        compose.onNodeWithText("$size ↑", substring = true).assertExists()

        compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.ui_browser_filter_count, 1)).performClick()
        captureScreen("browser_filter")
        compose.onNodeWithText(text(R.string.ui_type_vr)).assertIsOff().performClick()
        compose.onNodeWithText(text(R.string.ui_type_vr)).assertIsOn()   // Still open after a change
        compose.onNodeWithText("Family dinner").assertExists()   // Its type is not known, so every filter keeps it
        compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.ui_browser_filter_count, 2)).assertExists()
    }

    @Test fun browserTypeMenu() {
        show("Iceland trip vr") { BrowserScreen(DemoSource, store) }
        compose.onAllNodesWithContentDescription(text(R.string.ui_layout_title))[0].performClick()
        compose.onNodeWithText(text(R.string.player_layout_auto)).assertIsOn()
        captureScreen("browser_type")
    }

    @Test fun nasDelete() {
        store.saveSmbProfiles(listOf(livingRoom))
        show { SmbEditScreen(store, profileId = livingRoom.id, onDone = {}) }
        compose.onNodeWithText(text(R.string.ui_delete)).performScrollTo().performClick()
        captureScreen("nas_delete")
    }

    @Test fun nasConnection() {
        store.saveSmbProfiles(listOf(livingRoom))
        capture("nas_connection") { SmbEditScreen(store, profileId = livingRoom.id, onDone = {}) }
    }

    @Test fun settings() {
        capture("settings") { SettingsScreen(store, navigate = {}) }
    }

    @Test fun screenCalibration() {
        capture("screen_calibration") { ScreenCalibScreen(store) }
    }
}

/** A NAS folder with VR180 resolution variants, a 2D video and a subfolder. */
private object DemoSource : FileSource {
    private const val GB = 1L shl 30
    private const val DAY = 86_400_000L
    override val label = "\\\\192.168.1.20\\video"
    override val rootId = ""
    override fun list(dirId: String): List<FsEntry> = listOf(
        FsEntry("2025 Japan", isDir = true, id = "2025 Japan"),
        FsEntry("Iceland trip vr_8K.mp4", isDir = false, id = "a", size = 18 * GB, modifiedMs = 1_790_000_000_000),
        FsEntry("Iceland trip vr_5.7K.mp4", isDir = false, id = "b", size = 9 * GB, modifiedMs = 1_790_000_000_000),
        FsEntry("Concert_180_SBS.mp4", isDir = false, id = "c", size = 6 * GB, modifiedMs = 1_790_000_000_000 - 30 * DAY),
        FsEntry("Family dinner.mp4", isDir = false, id = "d", size = 2 * GB, modifiedMs = 1_790_000_000_000 - 60 * DAY),
    )
    override fun playUri(entry: FsEntry) = "smb://192.168.1.20/video/${entry.name}"
    override fun sidecar(dirId: String, baseName: String) = SidecarRef.Smb("smb://192.168.1.20/video/$baseName.vr180.json")
    override fun folderKey(dirId: String) = "smb://192.168.1.20/video/$dirId"
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel5)
class ScreenshotTestEn : ScreenshotTest("en")

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "zh-rTW-" + RobolectricDeviceQualifiers.Pixel5)
class ScreenshotTestZh : ScreenshotTest("zh")
