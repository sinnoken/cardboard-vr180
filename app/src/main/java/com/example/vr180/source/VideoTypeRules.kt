package com.example.vr180.source

import com.example.vr180.model.VideoLayout

/** Info taken from the file header that is used to decide the video type (the player's Media3 has already parsed it when opening the file, so there is no extra read). */
data class MediaInfo(
    val width: Int,
    val height: Int,
    val hasProjection: Boolean,      // Has a spherical projection marker (MP4 sv3d, MKV Projection)
)

/**
 * Automatic video type detection: only VR180 vs 2D. 3D movies are rare and a wrong guess would split a 2D video in half, so they can only be set manually.
 * Manual settings are handled by the caller first; the order here: header projection marker, then filename, then aspect ratio, then 2D.
 * The rules and keywords live only here; see the "Video type and theater mode" section of the README for details.
 */
object VideoTypeRules {
    /** Words that mean VR180 on their own. */
    private val VR_WORDS = setOf("vr", "vr180", "180x180", "3dh", "mkx200", "mkx220", "fisheye", "fisheye180", "fisheye190")

    /** Words that mean VR180 only together with "180" (a lone 180 could be an episode number or a runtime). */
    private val WITH_180 = setOf("sbs", "lr", "3d")

    /** VR180 side-by-side is two squares: aspect ratio about 2, and at least 4K wide. */
    private const val VR_ASPECT_MIN = 1.9f
    private const val VR_ASPECT_MAX = 2.1f
    private const val VR_MIN_WIDTH = 3840

    /** Lowercases the filename, splits it on characters other than letters and digits, and matches only whole words. */
    private fun words(name: String): Set<String> =
        name.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.toSet()

    /** Filename only: returns VR180 if a VR word is present, otherwise null (unknown). Used for videos not yet played in the list. */
    fun fromName(name: String): VideoLayout? {
        val w = words(name)
        val vr = w.any { it in VR_WORDS } || ("180" in w && w.any { it in WITH_180 })
        return if (vr) VideoLayout.VR180 else null
    }

    private fun isVrShape(info: MediaInfo): Boolean {
        if (info.height <= 0) return false
        val aspect = info.width.toFloat() / info.height
        return aspect in VR_ASPECT_MIN..VR_ASPECT_MAX && info.width >= VR_MIN_WIDTH
    }

    /** Full check (after the header is available): returns VR180 or FLAT. */
    fun detect(name: String, info: MediaInfo): VideoLayout = when {
        info.hasProjection -> VideoLayout.VR180
        fromName(name) != null -> VideoLayout.VR180
        isVrShape(info) -> VideoLayout.VR180
        else -> VideoLayout.FLAT
    }
}
