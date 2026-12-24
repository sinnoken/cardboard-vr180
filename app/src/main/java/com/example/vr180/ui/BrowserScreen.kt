package com.example.vr180.ui

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.vr180.PlayerActivity
import com.example.vr180.R
import com.example.vr180.data.ProfileStore
import com.example.vr180.data.SceneRepository
import com.example.vr180.model.VideoLayout
import com.example.vr180.model.labelRes
import com.example.vr180.player.Playlist
import com.example.vr180.data.ProfileStore.BrowseOptions
import com.example.vr180.data.ProfileStore.BrowseSort
import com.example.vr180.data.ProfileStore.TypeFilter
import com.example.vr180.data.ProfileStore.VideoTypeEntry
import com.example.vr180.data.ProfileStore.VideoTypes
import com.example.vr180.source.FileSource
import com.example.vr180.source.ORIGINAL_LABEL
import com.example.vr180.source.SidecarIo
import com.example.vr180.source.VideoTypeRules
import com.example.vr180.source.SmbFileSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** Video type badge: auto-detected is a muted outline; manually set is solid with ✎. */
@Composable
private fun TypeBadge(t: VideoTypeEntry) {
    val label = stringResource(
        when (t.layout) {
            VideoLayout.FLAT -> R.string.ui_badge_flat
            VideoLayout.FLAT_SBS -> R.string.ui_badge_flat_sbs
            else -> R.string.ui_badge_vr180
        },
    )
    val c = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (t.manual) c.primary else Color.Transparent,
        contentColor = if (t.manual) c.onPrimary else c.onSurfaceVariant,
        border = if (t.manual) null else BorderStroke(1.dp, c.outline),
    ) {
        Text(if (t.manual) "$label ✎" else label, Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
            style = MaterialTheme.typography.labelSmall)
    }
}

/** Browse screen shared by NAS and local folders. */
@Composable
fun BrowserScreen(source: FileSource, store: ProfileStore) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scenes = remember { SceneRepository(store, SidecarIo(context)) }
    var layoutMenuFor by remember { mutableStateOf<ListRow.Video?>(null) }   // The row whose long press opens the video type menu
    // Copies of the type recorded during playback and of the manual setting; re-read when returning from the player (onResume).
    var types by remember { mutableStateOf<VideoTypes?>(null) }
    LaunchedEffect(ResumeSignal.count) { types = withContext(Dispatchers.IO) { store.loadVideoTypes() } }

    /** Type badge: manual > detected during playback > filename only; null (no badge) if none. */
    fun typeOf(row: ListRow.Video): VideoTypeEntry? =
        types?.get(source.sidecar(row.dirId, row.base).key)
            ?: VideoTypeRules.fromName(row.base)?.let { VideoTypeEntry(it, manual = false) }

    /** Changes only this video's type; other calibrations stay as they are. Reads and writes the calibration file next to the video in the background. */
    fun setLayout(row: ListRow.Video, layout: VideoLayout) {
        val sidecar = source.sidecar(row.dirId, row.base)
        val label = context.getString(layout.labelRes)
        scope.launch {
            val result = withContext(Dispatchers.IO) { scenes.setLayout(sidecar.key, sidecar, layout) }
            types = withContext(Dispatchers.IO) { store.loadVideoTypes() }
            val msg = when (result) {
                SceneRepository.LayoutResult.SAVED -> R.string.ui_layout_set
                SceneRepository.LayoutResult.PHONE_ONLY -> R.string.ui_layout_set_phone_only
                SceneRepository.LayoutResult.READ_ONLY -> R.string.ui_layout_read_only
                SceneRepository.LayoutResult.READ_FAILED -> R.string.ui_layout_read_failed
                SceneRepository.LayoutResult.FAILED -> R.string.ui_save_failed
            }
            Toast.makeText(context, context.getString(msg, label), Toast.LENGTH_LONG).show()
        }
    }
    val smb = source as? SmbFileSource
    var bookmarks by remember(source) { mutableStateOf(smb?.profile?.bookmarks.orEmpty()) }
    // Stack of current locations: (display name, folder id)
    var stack by remember(source) { mutableStateOf(smb?.initialStack() ?: listOf("" to source.rootId)) }
    var opt by remember { mutableStateOf(store.loadBrowseOptions()) }
    var scanResult by remember { mutableStateOf(Scan(emptyList(), emptyList(), 0)) }
    var loading by remember { mutableStateOf(true) }
    var scanned by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var loadedDirId by remember(source) { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var lastOpen by remember { mutableLongStateOf(0L) }
    val dirId = stack.last().second
    var bookmarkError by remember(source, dirId) { mutableStateOf<String?>(null) }
    val folder = remember(source, dirId) { source.folderKey(dirId) }
    val flat = opt.isFlat(folder)

    fun update(o: BrowseOptions) { opt = o; store.saveBrowseOptions(o) }

    // System Back / gesture: go up one folder first; only at the top level go Home.
    BackHandler(enabled = stack.size > 1) { stack = stack.dropLast(1) }

    val listing = remember(scanResult, opt.sort, opt.descending, opt.hideSmall, opt.typeFilter, types) {
        scanResult.toListing(opt) { typeOf(it) }
    }

    // Only "include subfolders" changes which folders are read; sorting and hiding small files do not rescan.
    LaunchedEffect(source, dirId, reload, flat) {
        loading = true; error = null; scanned = 0
        // When the folder or options change mid-scan, the old scan is cancelled: rethrow the cancellation instead of showing it as a read failure.
        try {
            scanResult = withContext(Dispatchers.IO) { scan(source, dirId, flat) { scanned = it } }
            loadedDirId = dirId
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // If a cancelled old scan ends with a regular exception, do not show that error on the new folder's screen.
            ensureActive()
            error = friendlyError(context, e)
        }
        loading = false
    }

    Column(Modifier.fillMaxSize()) {
        Text(
            (listOf(source.label) + stack.drop(1).map { it.first }).joinToString(" / "),
            Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp), style = MaterialTheme.typography.bodySmall,
        )
        if (smb != null && dirId != source.rootId) {
            val saved = dirId in bookmarks
            BookmarkButton(
                saved = saved,
                enabled = saved || (!loading && error == null && loadedDirId == dirId),
                error = bookmarkError,
                onToggle = {
                    try {
                        bookmarks = store.setSmbBookmark(smb.profile.id, dirId, saved = !saved).bookmarks
                        bookmarkError = null
                    } catch (e: IOException) {
                        bookmarkError = context.getString(R.string.ui_bookmark_update_failed, friendlyError(context, e))
                    }
                },
            )
        }
        OptionChips(opt, flat, onChange = ::update, onToggleFlat = { update(opt.withFlat(folder, !flat)) })
        when {
            loading -> LoadingState(showCount = flat && scanned > 0, scanned = scanned)
            error != null -> ErrorState(
                message = error.orEmpty(),
                canGoUp = stack.size > 1,
                onRetry = { reload++ },
                onUp = { stack = stack.dropLast(1) },
            )
            else -> LazyColumn(Modifier.fillMaxSize()) {
                if (stack.size > 1) item {
                    ListItem(modifier = Modifier.fillMaxWidth().clickable { stack = stack.dropLast(1) }) {
                        Text(stringResource(R.string.ui_browser_up_row))
                    }
                    HorizontalDivider()
                }
                if (listing.skippedDirs > 0) item {
                    Text(stringResource(R.string.ui_browser_skipped, listing.skippedDirs), Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                if (listing.rows.none { it is ListRow.Video }) item {
                    Text(
                        stringResource(if (opt.hideSmall) R.string.ui_browser_empty_hidden else R.string.ui_browser_empty),
                        Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium,
                    )
                }
                items(listing.rows) { row ->
                    when (row) {
                        is ListRow.Dir -> ListItem(
                            modifier = Modifier.clickable { stack = stack + (row.entry.name to row.entry.id) },
                        ) { Text("📁 ${row.entry.name}") }
                        is ListRow.Video -> VideoRow(
                            row = row,
                            type = typeOf(row),
                            menuOpen = layoutMenuFor == row,
                            onOpen = {
                                // A double tap opens only one player.
                                val now = SystemClock.uptimeMillis()
                                if (now - lastOpen >= 1500) {
                                    lastOpen = now
                                    openPlayer(context, source, listing, row)
                                }
                            },
                            onLongPress = { layoutMenuFor = row },
                            onDismissMenu = { layoutMenuFor = null },
                            onSetLayout = { l -> layoutMenuFor = null; setLayout(row, l) },
                        )
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

/** "Bookmark this folder" / "Remove bookmark" for NAS subfolders, with the last error under it. */
@Composable
private fun BookmarkButton(saved: Boolean, enabled: Boolean, error: String?, onToggle: () -> Unit) {
    TextButton(modifier = Modifier.padding(horizontal = 8.dp), enabled = enabled, onClick = onToggle) {
        Text(stringResource(if (saved) R.string.ui_bookmark_remove else R.string.ui_bookmark_add))
    }
    error?.let {
        Text(it, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
    }
}

/** Sort, include-subfolders / hide-small and type filter chips. */
@Composable
private fun OptionChips(opt: BrowseOptions, flat: Boolean, onChange: (BrowseOptions) -> Unit, onToggleFlat: () -> Unit) {
    Row(
        Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.ui_browser_sort), style = MaterialTheme.typography.bodyMedium)
        listOf(
            BrowseSort.NAME to R.string.ui_sort_name,
            BrowseSort.DATE to R.string.ui_sort_date,
            BrowseSort.SIZE to R.string.ui_sort_size,
        ).forEach { (s, labelRes) ->
            val label = stringResource(labelRes)
            val selected = opt.sort == s
            // Tapping the selected sort again toggles ascending/descending; switching sort uses that sort's default direction.
            FilterChip(
                selected = selected,
                onClick = {
                    onChange(if (selected) opt.copy(descending = !opt.descending)
                        else opt.copy(sort = s, descending = s.defaultDescending))
                },
                label = { Text(if (selected) "$label ${if (opt.descending) "↓" else "↑"}" else label) },
            )
        }
    }
    Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = flat,
            onClick = onToggleFlat,
            label = { Text(stringResource(R.string.ui_browser_include_subfolders)) },
        )
        FilterChip(
            selected = opt.hideSmall,
            onClick = { onChange(opt.copy(hideSmall = !opt.hideSmall)) },
            label = { Text(stringResource(R.string.ui_browser_hide_small)) },
        )
    }
    Row(
        Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.ui_browser_type), style = MaterialTheme.typography.bodyMedium)
        listOf(
            TypeFilter.ALL to R.string.ui_type_all,
            TypeFilter.VR to R.string.ui_type_vr,
            TypeFilter.FLAT to R.string.ui_type_flat,
        ).forEach { (f, labelRes) ->
            FilterChip(
                selected = opt.typeFilter == f,
                onClick = { onChange(opt.copy(typeFilter = f)) },
                label = { Text(stringResource(labelRes)) },
            )
        }
    }
}

@Composable
private fun LoadingState(showCount: Boolean, scanned: Int) {
    Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator()
        if (showCount) Text(stringResource(R.string.ui_browser_scanned, scanned))
    }
}

@Composable
private fun ErrorState(message: String, canGoUp: Boolean, onRetry: () -> Unit, onUp: () -> Unit) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.ui_browser_load_failed, message), color = MaterialTheme.colorScheme.error)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onRetry) { Text(stringResource(R.string.ui_retry)) }
            if (canGoUp) OutlinedButton(onClick = onUp) { Text(stringResource(R.string.ui_browser_up)) }
        }
    }
}

/** One video: type badge, title, variants/date/size; tap plays, long-press opens the video type menu. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VideoRow(
    row: ListRow.Video,
    type: VideoTypeEntry?,
    menuOpen: Boolean,
    onOpen: () -> Unit,
    onLongPress: () -> Unit,
    onDismissMenu: () -> Unit,
    onSetLayout: (VideoLayout) -> Unit,
) {
    Box {
        ListItem(
            supportingContent = {
                // ORIGINAL_LABEL is an internal sort key; it is replaced with a localized string when displayed.
                val original = stringResource(R.string.ui_variant_original)
                val info = listOfNotNull(
                    row.variants.joinToString(" · ") { if (it.first == ORIGINAL_LABEL) original else it.first },
                    formatDate(row.modifiedMs),
                    formatSize(row.size),
                ).joinToString("　")
                Text(if (row.dirPath.isEmpty()) info else "$info\n📁 ${row.dirPath}")
            },
            modifier = Modifier.combinedClickable(onLongClick = onLongPress, onClick = onOpen),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                type?.let { TypeBadge(it) }
                Text(row.base)
            }
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = onDismissMenu) {
            Text(stringResource(R.string.ui_layout_title), Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.labelLarge)
            // Check the current setting: the manually set one; if none is set, it is "Auto".
            val current = type?.takeIf { it.manual }?.layout ?: VideoLayout.AUTO
            VideoLayout.entries.forEach { l ->
                DropdownMenuItem(
                    text = { Text(stringResource(l.labelRes)) },
                    leadingIcon = { Text(if (l == current) "✓" else "") },
                    onClick = { onSetLayout(l) },
                )
            }
        }
    }
}

/** Starts the player on [row], handing it the whole list in on-screen order so gamepad up/down can switch videos. */
private fun openPlayer(context: Context, source: FileSource, listing: Listing, row: ListRow.Video) {
    val videos = listing.rows.filterIsInstance<ListRow.Video>()
    Playlist.items = videos.map { it.toPlaylistItem(source) }
    val item = row.toPlaylistItem(source)
    context.startActivity(Intent(context, PlayerActivity::class.java).apply {
        putStringArrayListExtra(PlayerActivity.EXTRA_URIS, ArrayList(item.uris))
        putStringArrayListExtra(PlayerActivity.EXTRA_LABELS, ArrayList(item.labels))
        putExtra(PlayerActivity.EXTRA_SIDECAR, item.sidecar)
        putExtra(PlayerActivity.EXTRA_TITLE, item.title)
        putExtra(PlayerActivity.EXTRA_PLAYLIST_INDEX, videos.indexOf(row))
    })
}
