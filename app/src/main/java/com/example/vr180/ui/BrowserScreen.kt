package com.example.vr180.ui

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

/** 影片類型標記：自動判斷是外框淡色；手動設定是實心加 ✎。 */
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

/** NAS 與本機資料夾共用的瀏覽畫面。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BrowserScreen(source: FileSource, store: ProfileStore) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scenes = remember { SceneRepository(store, SidecarIo(context)) }
    var layoutMenuFor by remember { mutableStateOf<ListRow.Video?>(null) }   // 長按叫出「影片類型」選單的那一列
    // 播放時記下的類型與手動設定的副本；從播放器回來（onResume）時重新讀
    var types by remember { mutableStateOf<VideoTypes?>(null) }
    LaunchedEffect(ResumeSignal.count) { types = withContext(Dispatchers.IO) { store.loadVideoTypes() } }

    /** 類型標記：手動 > 播放時的判斷 > 只看檔名；都沒有就 null（不標）。 */
    fun typeOf(row: ListRow.Video): VideoTypeEntry? =
        types?.get(source.sidecar(row.dirId, row.base).key)
            ?: VideoTypeRules.fromName(row.base)?.let { VideoTypeEntry(it, manual = false) }

    /** 只改這支影片的類型，其他校正照舊；讀寫影片旁的校正檔在背景執行。 */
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
            }
            Toast.makeText(context, context.getString(msg, label), Toast.LENGTH_LONG).show()
        }
    }
    val smb = source as? SmbFileSource
    var bookmarks by remember(source) { mutableStateOf(smb?.profile?.bookmarks.orEmpty()) }
    // 目前位置的堆疊：(顯示名稱, 資料夾 id)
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

    // 系統返回鍵／手勢：先退回上一層資料夾，到最上層才回首頁
    BackHandler(enabled = stack.size > 1) { stack = stack.dropLast(1) }

    val listing = remember(scanResult, opt.sort, opt.descending, opt.hideSmall, opt.typeFilter, types) {
        scanResult.toListing(opt) { typeOf(it) }
    }

    // 只有「包含子資料夾」會改變要讀哪些資料夾；排序與隱藏小檔不重新掃描
    LaunchedEffect(source, dirId, reload, flat) {
        loading = true; error = null; scanned = 0
        // 掃描中換資料夾或改選項時，舊的掃描會被取消：取消要往外丟，不能當成讀取失敗顯示
        try {
            scanResult = withContext(Dispatchers.IO) { scan(source, dirId, flat) { scanned = it } }
            loadedDirId = dirId
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 舊的掃描已被取消、卻以一般例外結束時，不能把錯誤寫到新資料夾的畫面上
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
            TextButton(
                modifier = Modifier.padding(horizontal = 8.dp),
                enabled = saved || (!loading && error == null && loadedDirId == dirId),
                onClick = {
                    try {
                        bookmarks = store.setSmbBookmark(smb.profile.id, dirId, saved = !saved).bookmarks
                        bookmarkError = null
                    } catch (e: IOException) {
                        bookmarkError = context.getString(R.string.ui_bookmark_update_failed, friendlyError(context, e))
                    }
                },
            ) {
                Text(stringResource(if (saved) R.string.ui_bookmark_remove else R.string.ui_bookmark_add))
            }
            bookmarkError?.let {
                Text(it, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
            }
        }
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
                // 再點一次已選的排序就切換升降；換排序時用那種排序的預設方向
                FilterChip(
                    selected = selected,
                    onClick = {
                        update(if (selected) opt.copy(descending = !opt.descending)
                            else opt.copy(sort = s, descending = s.defaultDescending))
                    },
                    label = { Text(if (selected) "$label ${if (opt.descending) "↓" else "↑"}" else label) },
                )
            }
        }
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = flat,
                onClick = { update(opt.withFlat(folder, !flat)) },
                label = { Text(stringResource(R.string.ui_browser_include_subfolders)) },
            )
            FilterChip(
                selected = opt.hideSmall,
                onClick = { update(opt.copy(hideSmall = !opt.hideSmall)) },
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
                    onClick = { update(opt.copy(typeFilter = f)) },
                    label = { Text(stringResource(labelRes)) },
                )
            }
        }
        when {
            loading -> Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator()
                if (flat && scanned > 0) Text(stringResource(R.string.ui_browser_scanned, scanned))
            }
            error != null -> Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.ui_browser_load_failed, error.orEmpty()), color = MaterialTheme.colorScheme.error)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { reload++ }) { Text(stringResource(R.string.ui_retry)) }
                    if (stack.size > 1) OutlinedButton(onClick = { stack = stack.dropLast(1) }) { Text(stringResource(R.string.ui_browser_up)) }
                }
            }
            else -> LazyColumn(Modifier.fillMaxSize()) {
                if (stack.size > 1) item {
                    ListItem(headlineContent = { Text(stringResource(R.string.ui_browser_up_row)) },
                        modifier = Modifier.fillMaxWidth().clickable { stack = stack.dropLast(1) })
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
                            headlineContent = { Text("📁 ${row.entry.name}") },
                            modifier = Modifier.clickable { stack = stack + (row.entry.name to row.entry.id) },
                        )
                        is ListRow.Video -> Box {
                            ListItem(
                                headlineContent = {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        typeOf(row)?.let { TypeBadge(it) }
                                        Text(row.base)
                                    }
                                },
                                supportingContent = {
                                    // ORIGINAL_LABEL 是內部排序用的鍵，顯示時換成依語言的字串
                                    val original = stringResource(R.string.ui_variant_original)
                                    val info = listOfNotNull(
                                        row.variants.joinToString(" · ") { if (it.first == ORIGINAL_LABEL) original else it.first },
                                        formatDate(row.modifiedMs),
                                        formatSize(row.size),
                                    ).joinToString("　")
                                    Text(if (row.dirPath.isEmpty()) info else "$info\n📁 ${row.dirPath}")
                                },
                                modifier = Modifier.combinedClickable(onLongClick = { layoutMenuFor = row }) {
                                    // 連點兩下只開一個播放器
                                    val now = SystemClock.uptimeMillis()
                                    if (now - lastOpen < 1500) return@combinedClickable
                                    lastOpen = now
                                    // 整份清單照畫面上的順序交給播放器，搖桿上下可以切到上一支／下一支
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
                                },
                            )
                            DropdownMenu(expanded = layoutMenuFor == row, onDismissRequest = { layoutMenuFor = null }) {
                                Text(stringResource(R.string.ui_layout_title), Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                    style = MaterialTheme.typography.labelLarge)
                                // 目前的設定打勾：手動設過的那一種，沒設過就是「自動」
                                val current = typeOf(row)?.takeIf { it.manual }?.layout ?: VideoLayout.AUTO
                                VideoLayout.entries.forEach { l ->
                                    DropdownMenuItem(
                                        text = { Text(stringResource(l.labelRes)) },
                                        leadingIcon = { Text(if (l == current) "✓" else "") },
                                        onClick = { layoutMenuFor = null; setLayout(row, l) },
                                    )
                                }
                            }
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}
