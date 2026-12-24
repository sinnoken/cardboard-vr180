package com.example.vr180.data

import com.example.vr180.model.SmbProfile
import com.example.vr180.model.VideoLayout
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
import java.io.IOException

/** Rules of the stored per-video records and bookmarks (positions.json, video_types.json, connections.json). */
@RunWith(RobolectricTestRunner::class)
class ProfileStoreTest {
    private lateinit var store: ProfileStore

    @Before fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        File(app.filesDir, "vr180").deleteRecursively()
        store = ProfileStore(app)
    }

    @Test fun positionIsSavedAndClearedWhenNotWorthResuming() {
        store.savePosition("a", 60_000, 600_000)
        assertEquals(60_000L, store.loadPosition("a"))
        store.savePosition("a", 590_000, 600_000)   // Near the end: next time starts from the beginning
        assertNull(store.loadPosition("a"))
    }

    @Test fun positionsKeepNewestAndAreCapped() {
        for (i in 0..ProfileStore.MAX_POSITIONS) store.savePosition("v$i", 60_000L + i, -1)
        assertNull(store.loadPosition("v0"))   // Oldest dropped
        assertEquals(60_001L, store.loadPosition("v1"))
        store.savePosition("v1", 70_000, -1)   // Saving again moves it to the front
        store.savePosition("new", 60_000, -1)
        assertEquals(70_000L, store.loadPosition("v1"))
        assertNull(store.loadPosition("v2"))
    }

    @Test fun manualTypeWinsOverAutomatic() {
        store.saveAutoType("a", VideoLayout.FLAT)
        assertEquals(ProfileStore.VideoTypeEntry(VideoLayout.FLAT, manual = false), store.loadVideoTypes()["a"])
        store.saveManualType("a", VideoLayout.VR180)
        store.saveAutoType("a", VideoLayout.FLAT)
        assertEquals(ProfileStore.VideoTypeEntry(VideoLayout.VR180, manual = true), store.loadVideoTypes()["a"])
    }

    @Test fun autoClearsOnlyAManualType() {
        store.saveManualType("a", VideoLayout.FLAT_SBS)
        store.saveManualType("a", VideoLayout.AUTO)
        assertNull(store.loadVideoTypes()["a"])
        store.saveAutoType("b", VideoLayout.VR180)
        store.saveManualType("b", VideoLayout.AUTO)   // Nothing manual to clear: the automatic result stays
        assertEquals(VideoLayout.VR180, store.loadVideoTypes()["b"]?.layout)
    }

    @Test fun videoTypesAreCapped() {
        for (i in 0..ProfileStore.MAX_VIDEO_TYPES) store.saveAutoType("v$i", VideoLayout.FLAT)
        val types = store.loadVideoTypes()
        assertNull(types["v0"])
        assertEquals(VideoLayout.FLAT, types["v${ProfileStore.MAX_VIDEO_TYPES}"]?.layout)
    }

    @Test fun bookmarksArePersisted() {
        store.saveSmbProfiles(listOf(SmbProfile("p")))
        store.setSmbBookmark("p", "Videos/Trips", saved = true)
        assertEquals(listOf("Videos/Trips"), store.loadSmbProfiles().single().bookmarks)
        store.setSmbBookmark("p", "Videos/Trips", saved = false)
        assertTrue(store.loadSmbProfiles().single().bookmarks.isEmpty())
    }

    @Test fun failedWriteReturnsFalseAndKeepsTheOldFile() {
        val dir = File(RuntimeEnvironment.getApplication().filesDir, "vr180")
        assertTrue(store.saveSmbProfiles(listOf(SmbProfile("p"))))
        File(dir, "connections.json.tmp").mkdir()   // The temp file cannot be opened, like on a full disk
        assertFalse(store.saveSmbProfiles(emptyList()))
        assertEquals("p", store.loadSmbProfiles().single().id)
    }

    @Test fun corruptFileIsKeptAside() {
        val dir = File(RuntimeEnvironment.getApplication().filesDir, "vr180")
        File(dir, "connections.json").writeText("{ broken")
        assertTrue(store.loadSmbProfiles().isEmpty())
        store.saveSmbProfiles(listOf(SmbProfile("p")))
        assertEquals("{ broken", File(dir, "connections.json.corrupt").readText())
        assertEquals("p", store.loadSmbProfiles().single().id)
    }

    @Test fun bookmarkOnMissingProfileFails() {
        val failed = runCatching { store.setSmbBookmark("gone", "Videos", saved = true) }.exceptionOrNull()
        assertTrue(failed is IOException)
        assertFalse(store.loadSmbProfiles().any { it.id == "gone" })
    }
}
