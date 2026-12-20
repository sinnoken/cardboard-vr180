package com.example.vr180.data

import com.example.vr180.data.ProfileStore.BrowseOptions
import com.example.vr180.data.ProfileStore.BrowseSort
import com.example.vr180.model.VideoLayout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** browse.json is a deployed data format (docs/data-formats.md). */
class BrowseOptionsTest {
    @Test fun roundTrips() {
        val o = BrowseOptions(BrowseSort.DATE, descending = false, hideSmall = false, flatFolders = listOf("a", "b"),
            typeFilter = ProfileStore.TypeFilter.VR)
        assertEquals(o, BrowseOptions.fromJson(JSONObject(o.toJson().toString())))
    }

    @Test fun typeFilterKeepsUnknownVideos() {
        val vr = ProfileStore.TypeFilter.VR
        val flat = ProfileStore.TypeFilter.FLAT
        assertTrue(vr.accepts(null) && flat.accepts(null))                     // Type unknown: shown in both
        assertTrue(vr.accepts(VideoLayout.VR180) && !vr.accepts(VideoLayout.FLAT))
        assertTrue(flat.accepts(VideoLayout.FLAT) && flat.accepts(VideoLayout.FLAT_SBS) && !flat.accepts(VideoLayout.VR180))
        assertTrue(ProfileStore.TypeFilter.ALL.accepts(VideoLayout.FLAT))
    }

    @Test fun videoTypeEntryJson() {
        val e = ProfileStore.VideoTypeEntry(VideoLayout.FLAT_SBS, manual = true)
        assertEquals(e, ProfileStore.VideoTypeEntry.fromJson(JSONObject(e.toJson("k").toString())))
        assertEquals(null, ProfileStore.VideoTypeEntry.fromJson(JSONObject().put("layout", "AUTO")))
        assertEquals(null, ProfileStore.VideoTypeEntry.fromJson(JSONObject().put("layout", "DOME")))
    }

    @Test fun missingFieldsUseDefaults() {
        assertEquals(BrowseOptions(), BrowseOptions.fromJson(JSONObject()))
        assertTrue(BrowseOptions.fromJson(JSONObject().put("sort", "SIZE")).descending)
    }

    @Test fun oldGlobalSubfolderFlagIsIgnored() {
        val o = BrowseOptions.fromJson(JSONObject().put("includeSubfolders", true))
        assertEquals(emptyList<String>(), o.flatFolders)
    }

    @Test fun subfoldersAreRememberedPerFolder() {
        val o = BrowseOptions().withFlat("smb://nas/v/A", true)
        assertTrue(o.isFlat("smb://nas/v/A"))
        assertFalse(o.isFlat("smb://nas/v/B"))
        assertFalse(o.withFlat("smb://nas/v/A", false).isFlat("smb://nas/v/A"))
    }

    @Test fun mostRecentFirstAndCapped() {
        var o = BrowseOptions()
        for (i in 0..BrowseOptions.MAX_FLAT_FOLDERS) o = o.withFlat("f$i", true)
        o = o.withFlat("f5", true)
        assertEquals("f5", o.flatFolders.first())
        assertEquals(BrowseOptions.MAX_FLAT_FOLDERS, o.flatFolders.size)
        assertEquals(1, o.flatFolders.count { it == "f5" })
    }
}
