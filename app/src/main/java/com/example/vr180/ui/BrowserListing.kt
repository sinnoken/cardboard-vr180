package com.example.vr180.ui

import com.example.vr180.data.ProfileStore.BrowseOptions
import com.example.vr180.data.ProfileStore.BrowseSort
import com.example.vr180.data.ProfileStore.VideoTypeEntry
import com.example.vr180.player.Playlist
import com.example.vr180.source.FileSource
import com.example.vr180.source.FsEntry
import com.example.vr180.source.parseVariant
import com.example.vr180.source.variantRank
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ensureActive
import java.time.Instant
import java.time.ZoneId

internal val VIDEO_EXT = setOf("mp4", "mkv", "mov", "m4v", "ts", "webm")

/** 「包含子資料夾」往下最多幾層：NAS 每層都要一次網路請求，太深會很慢。 */
internal const val MAX_DEPTH = 3

/** 「隱藏小檔」的門檻：VR180 正片幾乎都大於這個大小，小檔多半是預覽或片段。 */
internal const val SMALL_BYTES = 50L * 1024 * 1024

/** 掃到的一個影片檔，以及它所在的資料夾。dirPath 是相對於目前位置的路徑，空字串代表就在這一層。 */
internal class Found(val entry: FsEntry, val dirId: String, val dirPath: String)

internal sealed class ListRow {
    data class Dir(val entry: FsEntry) : ListRow()

    /** variants：(標籤, 檔案)，解析度高→低。 */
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

/** 掃描結果（還沒排序、還沒過濾）：排序與「隱藏小檔」在記憶體裡套用，改選項不必重新掃 NAS。 */
internal class Scan(val dirs: List<FsEntry>, val videos: List<Found>, val skippedDirs: Int)

internal class Listing(val rows: List<ListRow>, val skippedDirs: Int)

/** typeOf：每支影片目前知道的類型（還不知道回傳 null），用來套用類型篩選。 */
internal fun Scan.toListing(opt: BrowseOptions, typeOf: (ListRow.Video) -> VideoTypeEntry?): Listing {
    val shown = if (opt.hideSmall) videos.filter { it.entry.size !in 0 until SMALL_BYTES } else videos
    val dirRows = dirs.sortedBy { it.name.lowercase() }.map { ListRow.Dir(it) }
    val videoRows = group(shown, opt.sort, opt.descending).filter { opt.typeFilter.accepts(typeOf(it)?.layout) }
    return Listing(dirRows + videoRows, skippedDirs)
}

internal fun isVideo(e: FsEntry) = !e.isDir && e.name.substringAfterLast('.', "").lowercase() in VIDEO_EXT

/** 列出目前資料夾；包含子資料夾時往下掃 MAX_DEPTH 層，讀不到的子資料夾略過並計數。 */
internal fun CoroutineScope.scan(
    source: FileSource, dirId: String, includeSubfolders: Boolean, onProgress: (Int) -> Unit,
): Scan {
    val found = ArrayList<Found>()
    val dirs = ArrayList<FsEntry>()
    var skipped = 0
    var scanned = 0
    val queue = ArrayDeque<Triple<String, String, Int>>()   // (資料夾 id, 相對路徑, 深度)
    queue.add(Triple(dirId, "", 0))
    while (queue.isNotEmpty()) {
        ensureActive()
        val (id, path, depth) = queue.removeFirst()
        // 目前這一層讀不到要報錯；子資料夾讀不到（權限、斷線）就略過，不讓整份清單失敗
        val entries = if (depth == 0) source.list(id) else runCatching { source.list(id) }.getOrNull()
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
        // 不同資料夾的同名影片是不同影片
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
