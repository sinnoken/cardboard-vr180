package com.example.vr180.ui

import com.example.vr180.data.ProfileStore.BrowseOptions
import com.example.vr180.data.ProfileStore.BrowseSort
import com.example.vr180.data.ProfileStore.TypeFilter
import com.example.vr180.data.ProfileStore.VideoTypeEntry
import com.example.vr180.model.VideoLayout
import com.example.vr180.source.FileSource
import com.example.vr180.source.FsEntry
import com.example.vr180.source.ORIGINAL_LABEL
import com.example.vr180.source.SidecarRef
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.net.ConnectException

/** Robolectric only for android.util.Log (skipped folders are logged). */
@RunWith(RobolectricTestRunner::class)
class BrowserListingTest {
    private val big = SMALL_BYTES * 2

    private fun video(name: String, dir: String = "d", path: String = "", size: Long = big, modified: Long = 0) =
        Found(FsEntry(name, isDir = false, id = "$dir/$name", size = size, modifiedMs = modified), dir, path)

    private fun folder(name: String) = FsEntry(name, isDir = true, id = name)

    private fun bases(rows: List<ListRow>) = rows.filterIsInstance<ListRow.Video>().map { it.base }

    @Test fun groupsResolutionVariantsInSameFolder() {
        val rows = group(
            listOf(
                video("trip_4K.mp4", size = 300, modified = 10),
                video("trip.mp4", size = 100, modified = 30),
                video("trip_8K.mkv", size = 200, modified = 20),
                video("other.mp4"),
            ),
            BrowseSort.NAME, descending = false,
        )
        assertEquals(listOf("other", "trip"), rows.map { it.base })
        val trip = rows[1]
        // Original file first, the rest from highest to lowest resolution
        assertEquals(listOf(ORIGINAL_LABEL, "8K", "4K"), trip.variants.map { it.first })
        assertEquals(listOf("trip.mp4", "trip_8K.mkv", "trip_4K.mp4"), trip.variants.map { it.second.name })
        // Size and date take the maximum across versions
        assertEquals(300L, trip.size)
        assertEquals(30L, trip.modifiedMs)
    }

    @Test fun sameNameInDifferentFoldersStaysSeparate() {
        val rows = group(
            listOf(video("trip.mp4", dir = "a", path = "Beta"), video("trip.mp4", dir = "b", path = "alpha")),
            BrowseSort.NAME, descending = false,
        )
        // Same names sorted by folder path (case-insensitive)
        assertEquals(listOf("alpha", "Beta"), rows.map { it.dirPath })
        assertEquals(listOf("b", "a"), rows.map { it.dirId })
        assertTrue(rows.all { it.variants.size == 1 })
    }

    @Test fun sortsByNameIgnoringCase() {
        val found = listOf(video("banana.mp4"), video("Apple.mp4"), video("cherry.mp4"))
        assertEquals(listOf("Apple", "banana", "cherry"), group(found, BrowseSort.NAME, false).map { it.base })
        assertEquals(listOf("cherry", "banana", "Apple"), group(found, BrowseSort.NAME, true).map { it.base })
    }

    @Test fun sortsByDate() {
        val found = listOf(video("a.mp4", modified = 300), video("b.mp4", modified = 100), video("c.mp4", modified = 200))
        assertEquals(listOf("b", "c", "a"), group(found, BrowseSort.DATE, false).map { it.base })
        assertEquals(listOf("a", "c", "b"), group(found, BrowseSort.DATE, true).map { it.base })
    }

    @Test fun sortsBySize() {
        val found = listOf(video("a.mp4", size = 5), video("b.mp4", size = 9), video("c.mp4", size = 1))
        assertEquals(listOf("c", "a", "b"), group(found, BrowseSort.SIZE, false).map { it.base })
        assertEquals(listOf("b", "a", "c"), group(found, BrowseSort.SIZE, true).map { it.base })
    }

    @Test fun hideSmallKeepsUnknownSizes() {
        val scan = Scan(
            dirs = emptyList(),
            videos = listOf(
                video("small.mp4", size = SMALL_BYTES - 1),
                video("exact.mp4", size = SMALL_BYTES),
                video("unknown.mp4", size = -1),
                video("zero.mp4", size = 0),
            ),
            skippedDirs = 0,
        )
        assertEquals(listOf("exact", "unknown"), bases(scan.toListing(BrowseOptions(hideSmall = true)) { null }.rows))
        assertEquals(listOf("exact", "small", "unknown", "zero"),
            bases(scan.toListing(BrowseOptions(hideSmall = false)) { null }.rows))
    }

    @Test fun foldersComeFirstSortedByName() {
        val scan = Scan(listOf(folder("b"), folder("A")), listOf(video("v.mp4")), skippedDirs = 2)
        val listing = scan.toListing(BrowseOptions()) { null }
        assertEquals(listOf("A", "b"), listing.rows.take(2).map { (it as ListRow.Dir).entry.name })
        assertEquals(listOf("v"), bases(listing.rows))
        assertEquals(3, listing.rows.size)
        assertEquals(2, listing.skippedDirs)
    }

    @Test fun typeFilterShowsUnknownTypesOnBothSides() {
        val scan = Scan(emptyList(), listOf("vr", "flat", "sbs", "unknown").map { video("$it.mp4") }, 0)
        val types = mapOf("vr" to VideoLayout.VR180, "flat" to VideoLayout.FLAT, "sbs" to VideoLayout.FLAT_SBS)
        fun shown(f: TypeFilter) = bases(
            scan.toListing(BrowseOptions(typeFilter = f)) { row -> types[row.base]?.let { VideoTypeEntry(it, manual = false) } }.rows,
        )
        assertEquals(listOf("flat", "sbs", "unknown", "vr"), shown(TypeFilter.ALL))
        assertEquals(listOf("unknown", "vr"), shown(TypeFilter.VR))
        assertEquals(listOf("flat", "sbs", "unknown"), shown(TypeFilter.FLAT))
    }

    @Test fun recognizesVideoExtensions() {
        for (name in listOf("a.mp4", "a.MKV", "a.mov", "a.m4v", "a.ts", "a.webm")) {
            assertTrue(name, isVideo(FsEntry(name, isDir = false, id = name)))
        }
        for (name in listOf("a.txt", "noext", "a.mp4.part", "a.vr180.json")) {
            assertFalse(name, isVideo(FsEntry(name, isDir = false, id = name)))
        }
        assertFalse(isVideo(FsEntry("clips.mp4", isDir = true, id = "clips.mp4")))
    }

    /** Fake source: list() throws IOException for folders not in dirs. */
    private class FakeSource(private val dirs: Map<String, List<FsEntry>>) : FileSource {
        val listed = ArrayList<String>()
        override val label = "fake"
        override val rootId = "root"
        override fun list(dirId: String): List<FsEntry> {
            listed += dirId
            return dirs[dirId] ?: throw IOException("unreadable: $dirId")
        }
        override fun playUri(entry: FsEntry) = "play:${entry.id}"
        override fun sidecar(dirId: String, baseName: String) = SidecarRef.Smb("smb://$dirId/$baseName.vr180.json")
        override fun folderKey(dirId: String) = "key:$dirId"
    }

    private fun file(id: String) = FsEntry(id.substringAfterLast('/'), isDir = false, id = id)
    private fun dir(id: String) = FsEntry(id.substringAfterLast('/'), isDir = true, id = id)

    // root → A → A/B → A/B/C → A/B/C/D; Bad is unreadable
    private val tree = FakeSource(
        mapOf(
            "root" to listOf(dir("A"), dir("Bad"), file("top.mp4"), file("note.txt")),
            "A" to listOf(dir("A/B"), file("A/a.mkv")),
            "A/B" to listOf(dir("A/B/C"), file("A/B/b.mp4")),
            "A/B/C" to listOf(dir("A/B/C/D"), file("A/B/C/c.mp4")),
            "A/B/C/D" to listOf(file("A/B/C/D/d.mp4")),
        ),
    )

    @Test fun scanListsOnlyCurrentFolderWithoutSubfolders() {
        val progress = ArrayList<Int>()
        val result = runBlocking { scan(tree, "root", includeSubfolders = false) { progress += it } }
        assertEquals(listOf("A", "Bad"), result.dirs.map { it.name })
        assertEquals(listOf("top.mp4"), result.videos.map { it.entry.name })
        assertEquals(0, result.skippedDirs)
        assertEquals(listOf(1), progress)
        assertEquals(listOf("root"), tree.listed)
    }

    @Test fun scanWalksSubfoldersUpToMaxDepthAndSkipsUnreadable() {
        val progress = ArrayList<Int>()
        val result = runBlocking { scan(tree, "root", includeSubfolders = true) { progress += it } }
        assertTrue(result.dirs.isEmpty())
        assertEquals(listOf("top.mp4", "a.mkv", "b.mp4", "c.mp4"), result.videos.map { it.entry.name })
        assertEquals(listOf("", "A", "A/B", "A/B/C"), result.videos.map { it.dirPath })
        assertEquals(listOf("root", "A", "A/B", "A/B/C"), result.videos.map { it.dirId })
        assertEquals(1, result.skippedDirs)
        assertEquals(listOf(1, 2, 3, 4), progress)
        // Level 4 (beyond MAX_DEPTH = 3) is not read
        assertEquals(listOf("root", "A", "Bad", "A/B", "A/B/C"), tree.listed)
    }

    @Test fun scanStopsWhenTheNasGoesAway() {
        var calls = 0
        val source = object : FileSource by tree {
            override fun list(dirId: String): List<FsEntry> {
                calls++
                if (dirId != "root") throw ConnectException("NAS off")
                return listOf(folder("a"), folder("b"), folder("c"))
            }
        }
        assertThrows(ConnectException::class.java) {
            runBlocking { scan(source, "root", includeSubfolders = true) {} }
        }
        assertEquals(2, calls)   // Does not try the other folders
    }

    @Test fun scanFailsWhenCurrentFolderIsUnreadable() {
        assertThrows(IOException::class.java) {
            runBlocking { scan(tree, "missing", includeSubfolders = true) {} }
        }
    }

    @Test fun playlistItemKeepsVariantOrder() {
        val row = group(listOf(video("trip_4K.mp4"), video("trip.mp4")), BrowseSort.NAME, false).single()
        val item = row.toPlaylistItem(tree)
        assertEquals(listOf("play:d/trip.mp4", "play:d/trip_4K.mp4"), item.uris)
        assertEquals(listOf(ORIGINAL_LABEL, "4K"), item.labels)
        assertEquals(SidecarRef.Smb("smb://d/trip.vr180.json").encode(), item.sidecar)
        assertEquals("trip", item.title)
    }

    @Test fun formatsSizeAndDate() {
        assertNull(formatSize(-1))
        assertEquals("0 MB", formatSize(0))
        assertEquals("50 MB", formatSize(SMALL_BYTES))
        assertEquals("1023 MB", formatSize(1023L shl 20))
        // From 1 GiB up, GB is used; the decimal separator depends on the system locale, so compare with the same formatting
        assertEquals("%.1f GB".format(1.5), formatSize(3L shl 29))
        assertNull(formatDate(0))
        assertNull(formatDate(-1))
        assertTrue(formatDate(1_800_000_000_000L)!!.matches(Regex("""\d{4}-\d{2}-\d{2}""")))
    }
}
