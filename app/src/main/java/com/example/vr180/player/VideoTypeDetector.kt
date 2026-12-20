package com.example.vr180.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Tracks
import com.example.vr180.data.ProfileStore
import com.example.vr180.model.VideoLayout
import com.example.vr180.render.VrRenderer
import com.example.vr180.source.MediaInfo
import com.example.vr180.source.VideoTypeRules
import java.util.concurrent.Executor

/** 類型判斷需要播放畫面提供的目前影片資訊。 */
internal interface VideoTypeHost {
    val videoTitle: String
    /** 這支影片的場景校正是否已讀完。 */
    val sceneLoaded: Boolean
    val sceneKey: String
    /** 主執行緒：重畫狀態列。 */
    fun refreshStatus()
}

/** 影片類型自動判斷（規則在 VideoTypeRules）：先用檔名，拿到檔頭後再完整判斷。 */
internal class VideoTypeDetector(
    private val store: ProfileStore,
    private val io: Executor,
    private val renderer: VrRenderer,
    private val host: VideoTypeHost,
) {

    /** 完整判斷的結果；換片時清掉，還沒拿到檔頭就不記。 */
    @Volatile private var detectedLayout: VideoLayout? = null

    /**
     * 主執行緒：開始播放或換片時呼叫。第一支影片先用檔名暫定，檔頭出來前畫面也盡量是對的。
     * 換片時畫面還停在上一支的最後一格，類型不先改，否則那一格會被用新類型畫（例如 2D 畫面被切半貼成半球）；
     * 新影片的檔頭一定在第一格之前判斷完（autoFromFormat 也包含檔名規則）。
     */
    fun autoFromName() {
        detectedLayout = null
        if (!renderer.hasVideo) renderer.autoLayout = VideoTypeRules.fromName(host.videoTitle) ?: VideoLayout.VR180
    }

    /** 主執行緒：軌道變更時呼叫；有選中的影片軌（Media3 已解析檔頭）就完整判斷。 */
    fun onTracksChanged(tracks: Tracks) {
        selectedVideoFormat(tracks)?.let(::autoFromFormat)
    }

    private fun selectedVideoFormat(tracks: Tracks): Format? =
        tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
            ?.let { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let(g::getTrackFormat) }

    /** 主執行緒：影片軌選好後（Media3 已解析檔頭）完整判斷並記住。 */
    private fun autoFromFormat(f: Format) {
        val info = MediaInfo(width = f.width, height = f.height, hasProjection = f.projectionData != null)
        val l = VideoTypeRules.detect(host.videoTitle, info)
        renderer.autoLayout = l
        detectedLayout = l
        rememberAutoType()
        host.refreshStatus()
    }

    /**
     * 讓清單的類型紀錄跟這次實際讀到的設定一致：手動設定（可能是升級前或別支手機設的）記成手動；
     * 自動時清掉舊的手動紀錄，再記下判斷結果。校正還沒讀到時，等讀到再記。
     * 值在呼叫當下取，換片後才執行也不會寫到新影片。回傳 null 代表現在還不能記。
     */
    private fun typeRecord(): (() -> Unit)? {
        if (!host.sceneLoaded) return null
        val layout = renderer.scene.layout
        val detected = detectedLayout
        val key = host.sceneKey
        return {
            store.saveManualType(key, layout)
            if (layout == VideoLayout.AUTO && detected != null) store.saveAutoType(key, detected)
        }
    }

    /** 主執行緒：排到 io 執行緒寫。 */
    private fun rememberAutoType() {
        typeRecord()?.let { write -> io.execute { write() } }
    }

    /**
     * io 執行緒：直接寫（讀完校正時用）。不再排一個 io 工作：播放器關閉後 io 已經 shutdown，
     * 晚回來的讀取若再排工作會丟 RejectedExecutionException，沒人接就整個 App 閃退。
     */
    fun rememberAutoTypeNow() {
        typeRecord()?.invoke()
    }
}
