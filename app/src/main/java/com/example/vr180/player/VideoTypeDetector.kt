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

/** Video info from the playback view that type detection needs. */
internal interface VideoTypeHost {
    val videoTitle: String
    /** Whether this video's scene calibration has finished loading. */
    val sceneLoaded: Boolean
    val sceneKey: String
    /** Main thread: redraw the status bar. */
    fun refreshStatus()
}

/** Automatic video type detection (rules in VideoTypeRules): uses the filename first, then does a full check once the file header is available. */
internal class VideoTypeDetector(
    private val store: ProfileStore,
    private val io: Executor,
    private val renderer: VrRenderer,
    private val host: VideoTypeHost,
) {

    /** Result of the full check; cleared on a track change, and nothing is recorded before the header is available. */
    @Volatile private var detectedLayout: VideoLayout? = null

    /**
     * Main thread: called when playback starts or the video changes. The first video uses a provisional type from its filename, so the picture is mostly right before the header arrives.
     * On a change the screen still shows the last frame of the previous video, so the type is not changed first; otherwise that frame would be drawn with the new type (e.g. a 2D picture split in half and wrapped as a dome);
     * the new video's header is always judged before its first frame (autoFromFormat also includes the filename rules).
     */
    fun autoFromName() {
        detectedLayout = null
        if (!renderer.hasVideo) renderer.autoLayout = VideoTypeRules.fromName(host.videoTitle) ?: VideoLayout.VR180
    }

    /** Main thread: called on a track change; if a video track is selected (Media3 has parsed the header), do a full check. */
    fun onTracksChanged(tracks: Tracks) {
        selectedVideoFormat(tracks)?.let(::autoFromFormat)
    }

    private fun selectedVideoFormat(tracks: Tracks): Format? =
        tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
            ?.let { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let(g::getTrackFormat) }

    /** Main thread: called after the video track is selected (Media3 has parsed the header); do a full check and remember the result. */
    private fun autoFromFormat(f: Format) {
        val info = MediaInfo(width = f.width, height = f.height, hasProjection = f.projectionData != null)
        val l = VideoTypeRules.detect(host.videoTitle, info)
        renderer.autoLayout = l
        detectedLayout = l
        rememberAutoType()
        host.refreshStatus()
    }

    /**
     * Keeps the list's type records consistent with the settings actually read this time: a manual setting (possibly set before an upgrade or on another phone) is recorded as manual;
     * when automatic, clears any old manual record and records the result. If calibration has not been read yet, it is recorded once it is.
     * The value is taken at call time, so a call that runs after a video change does not write to the new video. Returns null if it cannot be recorded yet.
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

    /** Main thread: posts the write to the io thread. */
    private fun rememberAutoType() {
        typeRecord()?.let { write -> io.execute { write() } }
    }

    /**
     * io thread: writes directly (used when calibration has finished reading). Does not queue another io task: after the player closes, io is already shut down,
     * and a late read that queues work would throw RejectedExecutionException, crashing the whole app when nothing catches it.
     */
    fun rememberAutoTypeNow() {
        typeRecord()?.invoke()
    }
}
