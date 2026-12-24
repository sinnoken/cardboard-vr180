package com.example.vr180.data

import com.example.vr180.model.SceneCalib
import com.example.vr180.model.VideoLayout
import com.example.vr180.source.SidecarIo
import com.example.vr180.source.SidecarRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

/** What happens to the phone's copy and the reported result when the file next to the video is out of reach. */
@RunWith(RobolectricTestRunner::class)
class SceneRepositoryTest {
    private val app = RuntimeEnvironment.getApplication()
    private val settings = File(app.filesDir, "vr180")
    private lateinit var scenes: SceneRepository

    /** No provider answers for this folder, like a removed SD card. */
    private val unreadable = SidecarRef.Local("content://gone/tree/root", "root", "trip.vr180.json")
    private val tilted = SceneCalib(rollDeg = 2f, layout = VideoLayout.VR180)

    @Before fun setUp() {
        settings.deleteRecursively()
        scenes = SceneRepository(ProfileStore(app), SidecarIo(app))
    }

    @Test fun failedReadUsesThePhoneCopyAndIsReported() {
        assertEquals(SceneRepository.Saved.PHONE_ONLY, scenes.save("k", unreadable, tilted, sidecarUnread = true))
        val loaded = scenes.load("k", unreadable)
        assertEquals(tilted, loaded.scene)
        assertTrue(loaded.sidecarUnread)
    }

    @Test fun missingSidecarLocationIsNotAFailure() {
        val loaded = scenes.load("k", null)
        assertNull(loaded.scene)
        assertFalse(loaded.sidecarUnread)
        assertEquals(SceneRepository.Saved.PHONE, scenes.save("k", null, tilted))
    }

    @Test fun reportsWhenNothingCouldBeSaved() {
        settings.deleteRecursively()   // The settings folder is gone, so the phone copy cannot be written either
        assertEquals(SceneRepository.Saved.FAILED, scenes.save("k", null, tilted))
        assertEquals(SceneRepository.Saved.FAILED, scenes.save("k", unreadable, tilted))
    }

    @Test fun typeIsNotChangedWhenTheSidecarCannotBeRead() {
        assertEquals(SceneRepository.LayoutResult.READ_FAILED, scenes.setLayout("k", unreadable, VideoLayout.FLAT))
        assertNull(scenes.load("k", null).scene)
    }
}
