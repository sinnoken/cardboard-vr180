package com.example.vr180.ui

import android.util.Log
import com.example.vr180.data.ProfileStore.BrowseOptions
import com.example.vr180.data.ProfileStore.BrowseSort
import com.example.vr180.data.ProfileStore.VideoTypeEntry
import com.example.vr180.player.Playlist
import com.example.vr180.smb.isConnectionLost
import com.example.vr180.smb.isNasUnreachable
import com.example.vr180.source.FileSource
import com.example.vr180.source.FsEntry
import com.example.vr180.source.parseVariant
import com.example.vr180.source.variantRank
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ensureActive
import java.time.Instant
import java.time.ZoneId

private const val TAG = "BrowserListing"

internal val VIDEO_EXT = setOf("mp4", "mkv", "mov", "m4v", "ts", "webm")

/** Max depth for "include subfolders": each level is a network request to the NAS, so deep trees are slow. */
internal const val MAX_DEPTH = 3

/** Threshold for "hide small files": VR180 main videos are almost always larger; small files are usually previews or clips. */
internal const val SMALL_BYTES = 50L * 1024 * 1024

/** A scanned video file and its folder. dirPath is relative to the current location; empty means this level. */
internal class Found(val entry: FsEntry, val dirId: String, val dirPath: String)

internal sealed class ListRow {
    data class Dir(val entry: FsEntry) : ListRow()

    /** variants: (label, file), highest to lowest resolution. */
    data class Video(
        val base: String,
        val dirId: String,
        val dirPath: String,
        val variants: List<Pair<String, FsEntry>>,
    ) : ListRow() {
        val modifiedMs = variants.maxOf { it.second.modifiedMs }
        val size = variants.maxOf { it.second.size }
    }
}

/** Scan result (unsorted, unfiltered): sorting and "hide small files" are applied in memory, so changing options does not rescan the NAS. */
internal class Scan(val dirs: List<FsEntry>, val videos: List<Found>, val skippedDirs: Int)

internal class Listing(val rows: List<ListRow>, val skippedDirs: Int)

/** typeOf: the type known so far for each video (null if unknown), used for the type filter. */
internal fun Scan.toListing(opt: BrowseOptions, typeOf: (ListRow.Video) -> VideoTypeEntry?): Listing {
    val shown = if (opt.hideSmall) videos.filter { it.entry.size !in 0 until SMALL_BYTES } else videos
    val dirRows = dirs.sortedBy { it.name.lowercase() }.map { ListRow.Dir(it) }
    val videoRows = group(shown, opt.sort, opt.descending).filter { opt.typeFilter.accepts(typeOf(it)?.layout) }
    return Listing(dirRows + videoRows, skippedDirs)
}

internal fun isVideo(e: FsEntry) = !e.isDir && e.name.substringAfterLast('.', "").lowercase() in VIDEO_EXT

/** Lists the current folder; with subfolders included, scans down MAX_DEPTH levels, skipping and counting unreadable subfolders. */
internal fun CoroutineScope.scan(
    source: FileSource, dirId: String, includeSubfolders: Boolean, onProgress: (Int) -> Unit,
): Scan {
    val found = ArrayList<Found>()
    val dirs = ArrayList<FsEntry>()
    var skipped = 0
    var scanned = 0
    val queue = ArrayDeque<Triple<String, String, Int>>()   // (folder id, relative path, depth)
    queue.add(Triple(dirId, "", 0))
    while (queue.isNotEmpty()) {
        ensureActive()
        val (id, path, depth) = queue.removeFirst()
        // Failing to read the current level is an error, and so is losing the NAS: every remaining folder would fail too, after a timeout each.
        // A single unreadable subfolder (no permission) is skipped so the whole list does not fail.
        val entries = try {
            source.list(id)
        } catch (e: Exception) {
            if (depth == 0 || isConnectionLost(e) || isNasUnreachable(e)) throw e
            Log.w(TAG, "skipping unreadable folder $path", e)
            null
        }
        if (entries == null) { skipped++; continue }
        ensureActive()
        onProgress(++scanned)
        for (e in entries) {
            when {
                e.isDir && !includeSubfolders -> dirs += e
                e.isDir -> if (depth < MAX_DEPTH) {
                    queue.add(Triple(e.id, if (path.isEmpty()) e.name else "$path/${e.name}", depth + 1))
                }
                isVideo(e) -> found += Found(e, id, path)
            }
        }
    }
    return Scan(dirs, found, skipped)
}

internal fun group(found: List<Found>, sort: BrowseSort, descending: Boolean): List<ListRow.Video> {
    val videos = found
        .map { f ->
            val (base, label) = parseVariant(f.entry.name.substringBeforeLast('.'))
            Triple(base, label, f)
        }
        // Same-named videos in different folders are different videos.
        .groupBy { (base, _, f) -> f.dirId to base }
        .map { (key, list) ->
            val f = list.first().third
            ListRow.Video(
                base = key.second, dirId = f.dirId, dirPath = f.dirPath,
                variants = list.sortedByDescending { variantRank(it.second) }.map { it.second to it.third.entry },
            )
        }
    val ascending = when (sort) {
        BrowseSort.NAME -> videos.sortedWith(compareBy({ it.base.lowercase() }, { it.dirPath.lowercase() }))
        BrowseSort.DATE -> videos.sortedBy { it.modifiedMs }
        BrowseSort.SIZE -> videos.sortedBy { it.size }
    }
    return if (descending) ascending.reversed() else ascending
}

internal fun ListRow.Video.toPlaylistItem(source: FileSource) = Playlist.Item(
    uris = variants.map { source.playUri(it.second) },
    labels = variants.map { it.first },
    sidecar = source.sidecar(dirId, base).encode(),
    title = base,
)

internal fun formatDate(ms: Long): String? =
    if (ms <= 0) null else Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate().toString()

internal fun formatSize(bytes: Long): String? = when {
    bytes < 0 -> null
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
    else -> "%.0f MB".format(bytes / (1L shl 20).toDouble())
}
