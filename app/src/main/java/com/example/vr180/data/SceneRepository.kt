package com.example.vr180.data

import android.util.Log
import com.example.vr180.model.SceneCalib
import com.example.vr180.model.VideoLayout
import com.example.vr180.source.SidecarIo
import com.example.vr180.source.SidecarRef
import org.json.JSONObject

private const val TAG = "SceneRepository"

/**
 * Reads and writes a video's scene calibration (including its type): the sidecar file next to the video takes priority; the phone keeps a copy.
 * Shared by the player and the list screen; the rules live only here. Does I/O, so call it on a background thread.
 */
class SceneRepository(private val store: ProfileStore, private val sidecarIo: SidecarIo) {
    /** FAILED: saved nowhere (phone storage full and no writable sidecar). */
    enum class Saved { PHONE, BOTH, PHONE_ONLY, FAILED }

    /** scene is null when nothing is stored. sidecarUnread: a sidecar may exist but could not be read, so it must not be overwritten. */
    class Loaded(val scene: SceneCalib?, val sidecarUnread: Boolean)

    /** Result of setLayout. READ_ONLY: a readable sidecar file exists next to the video but cannot be written; playback still reads it, so the type did not change. */
    enum class LayoutResult { SAVED, PHONE_ONLY, READ_ONLY, READ_FAILED, FAILED }

    /**
     * key: location of the sidecar file next to the video (the playback URL if there is none); also the key for the phone's copy.
     * If the sidecar cannot be read, playback still starts with the phone's copy and the result says so.
     */
    fun load(key: String, sidecar: SidecarRef?): Loaded {
        var unread = false
        val remote = sidecar?.let { sc ->
            val text = try {
                sidecarIo.read(sc)
            } catch (e: Exception) {
                Log.w(TAG, "reading the sidecar failed; using the phone's copy", e)
                unread = true
                null
            }
            text?.let { runCatching { SceneCalib.fromJson(JSONObject(it)) }.getOrNull() }
        }
        return Loaded(remote ?: store.loadScene(key), unread)
    }

    /**
     * Always saved on the phone; returns PHONE_ONLY when the sidecar file next to the video cannot be written (read-only location, NAS gone)
     * or, with [sidecarUnread], is left alone because its content is unknown.
     */
    fun save(key: String, sidecar: SidecarRef?, s: SceneCalib, sidecarUnread: Boolean = false): Saved {
        val onPhone = store.saveScene(key, s)
        store.saveManualType(key, s.layout)
        if (sidecar != null && !sidecarUnread) {
            try {
                sidecarIo.write(sidecar, s.toJson().toString(2))
                return Saved.BOTH
            } catch (e: Exception) {
                Log.w(TAG, "writing the sidecar failed", e)
            }
        }
        return when {
            !onPhone -> Saved.FAILED
            sidecar == null -> Saved.PHONE
            else -> Saved.PHONE_ONLY
        }
    }

    /**
     * Changes only the video type and keeps the other calibration (used by the video type menu in the list; there is no user "Save" step, so it is stricter than load):
     * if reading the sidecar file fails (as opposed to not existing), do not write, so defaults do not overwrite the existing calibration.
     */
    fun setLayout(key: String, sidecar: SidecarRef, layout: VideoLayout): LayoutResult {
        val text = try {
            sidecarIo.read(sidecar)
        } catch (e: Exception) {
            Log.w(TAG, "reading the sidecar failed; the type is not changed", e)
            return LayoutResult.READ_FAILED
        }
        val remote = text?.let { runCatching { SceneCalib.fromJson(JSONObject(it)) }.getOrNull() }
        val base = remote ?: store.loadScene(key) ?: SceneCalib()
        return when (save(key, sidecar, base.copy(layout = layout))) {
            Saved.PHONE_ONLY -> if (remote != null) {
                // Playback still reads the sidecar copy, so the list's type record follows it and does not show a setting that is not in effect
                store.saveManualType(key, remote.layout)
                LayoutResult.READ_ONLY
            } else LayoutResult.PHONE_ONLY
            Saved.FAILED -> LayoutResult.FAILED
            else -> LayoutResult.SAVED
        }
    }
}
