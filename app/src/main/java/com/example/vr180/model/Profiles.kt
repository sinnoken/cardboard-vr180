package com.example.vr180.model

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Vertical alignment of the lens center (matches the vertical_alignment in the Cardboard spec). */
enum class VerticalAlignment { BOTTOM, CENTER, TOP }

/**
 * Lens profile: properties of the "glasses", shared globally.
 * Distances are always in millimeters; distortion coefficients follow the Cardboard definition (radius in tan-angle units).
 */
data class LensProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val interLensMm: Float,        // Distance between the two lens centers (the "eye distance" in the app)
    val screenToLensMm: Float,     // Distance from the screen to the lens; sets the picture's aspect ratio
    val lensHeightMm: Float,       // Distance from the lens center to the bottom (BOTTOM) or top (TOP) edge of the screen; for CENTER, the vertical offset from the screen center (positive = up)
    val alignment: VerticalAlignment,
    val k1: Float,
    val k2: Float,
    val halfFovDeg: Float,         // Half angle of the view for one eye; anything beyond it is painted black
    val offsetXMm: Float = 0f,     // Shifts both eye images left/right together (positive = right); used when the phone is not centered in the glasses
    val tiltDeg: Float = 0f,       // Phone tilted in the glasses: angle of the line between the lens centers relative to the screen's horizontal (positive = right eye higher)
) {
    val isPreset: Boolean get() = id.startsWith("preset-")

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name)
        .put("interLensMm", interLensMm.toDouble())
        .put("screenToLensMm", screenToLensMm.toDouble())
        .put("lensHeightMm", lensHeightMm.toDouble())
        .put("alignment", alignment.name)
        .put("k1", k1.toDouble()).put("k2", k2.toDouble())
        .put("halfFovDeg", halfFovDeg.toDouble())
        .put("offsetXMm", offsetXMm.toDouble())
        .put("tiltDeg", tiltDeg.toDouble())

    companion object {
        fun fromJson(o: JSONObject) = LensProfile(
            id = o.optString("id", UUID.randomUUID().toString()),
            name = o.optString("name", "未命名"),
            interLensMm = o.optDouble("interLensMm", 63.0).toFloat(),
            screenToLensMm = o.optDouble("screenToLensMm", 40.0).toFloat(),
            lensHeightMm = o.optDouble("lensHeightMm", 31.0).toFloat(),
            alignment = runCatching { VerticalAlignment.valueOf(o.optString("alignment")) }
                .getOrDefault(VerticalAlignment.BOTTOM),
            k1 = o.optDouble("k1", 0.3).toFloat(),
            k2 = o.optDouble("k2", 0.2).toFloat(),
            halfFovDeg = o.optDouble("halfFovDeg", 50.0).toFloat(),
            offsetXMm = o.optDouble("offsetXMm", 0.0).toFloat(),
            tiltDeg = o.optDouble("tiltDeg", 0.0).toFloat(),
        )

        const val CARDBOARD_DEFAULT_ID = "preset-cardboard-v1"
        const val CARDBOARD_V2_ID = "preset-cardboard-v2"
        const val GENERIC_CENTER_ID = "preset-generic-center"

        /** Official Cardboard defaults (the same parameters the Cardboard SDK uses when no glasses are set). */
        fun cardboardDefault(): LensProfile = presets().first()

        /**
         * Built-in profiles are only a starting point; put on the glasses and fine-tune in the VR calibration mode.
         * Built-in profiles use a fixed id and are never modified; after calibration, the result is saved as a new profile.
         * name is only an English dev note; the on-screen name always comes from [displayName] for the current language.
         */
        fun presets(): List<LensProfile> = listOf(
            // Official Cardboard v1 parameters (tray 35 mm, minus about 4 mm for the phone's bottom bezel)
            LensProfile(id = CARDBOARD_DEFAULT_ID, name = "Cardboard defaults", interLensMm = 60f, screenToLensMm = 42f,
                lensHeightMm = 31f, alignment = VerticalAlignment.BOTTOM,
                k1 = 0.441f, k2 = 0.156f, halfFovDeg = 40f),
            LensProfile(id = CARDBOARD_V2_ID, name = "Cardboard v2 (approx.)", interLensMm = 63.9f, screenToLensMm = 39.3f,
                lensHeightMm = 31f, alignment = VerticalAlignment.BOTTOM,
                k1 = 0.34f, k2 = 0.55f, halfFovDeg = 50f),
            LensProfile(id = GENERIC_CENTER_ID, name = "Generic (screen-centered)", interLensMm = 63f, screenToLensMm = 40f,
                lensHeightMm = 0f, alignment = VerticalAlignment.CENTER,
                k1 = 0.30f, k2 = 0.20f, halfFovDeg = 50f),
        )
    }
}

/** Calibration of the phone itself: actual screen size, gyro drift, latency prediction. */
data class DeviceCalib(
    val pxPerMm: Float = 0f,            // 0 = not calibrated yet; use the DPI reported by the system
    val yawDriftDegPerSec: Float = 0f,  // Horizontal drift rate measured while at rest
    val predictionMs: Float = 25f,      // How far ahead to predict the head direction
    val fullRecenter: Boolean = false,  // Recenter method: false = horizontal turn only, true = all directions (for lying down)
) {
    fun toJson(): JSONObject = JSONObject()
        .put("pxPerMm", pxPerMm.toDouble())
        .put("yawDriftDegPerSec", yawDriftDegPerSec.toDouble())
        .put("predictionMs", predictionMs.toDouble())
        .put("fullRecenter", fullRecenter)

    companion object {
        fun fromJson(o: JSONObject) = DeviceCalib(
            pxPerMm = o.optDouble("pxPerMm", 0.0).toFloat(),
            yawDriftDegPerSec = o.optDouble("yawDriftDegPerSec", 0.0).toFloat(),
            predictionMs = o.optDouble("predictionMs", 25.0).toFloat(),
            fullRecenter = o.optBoolean("fullRecenter", false),
        )
    }
}

/** Scene calibration: properties of the "video", stored separately for each video (and written back to the NAS as a sidecar). */
data class SceneCalib(
    val yawDeg: Float = 0f,           // Straight ahead in the video
    val pitchDeg: Float = 0f,         // Camera pitch at the time of shooting
    val rollDeg: Float = 0f,          // Horizon tilt
    val eyeVerticalDeg: Float = 0f,   // Vertical offset between the eyes (the dual lenses are not aligned)
    val convergenceDeg: Float = 0f,   // Horizontal offset between the eyes (depth comfort)
    val swapEyes: Boolean = false,
    val layout: VideoLayout = VideoLayout.AUTO,   // Video type: set manually; AUTO leaves it to automatic detection
) {
    /** Whether any calibration other than the video type has been adjusted (used for the status bar "video calibration applied"). */
    val isCalibrated: Boolean get() = copy(layout = VideoLayout.AUTO) != SceneCalib()

    fun toJson(): JSONObject = JSONObject()
        .put("version", 1)
        .put("yawDeg", yawDeg.toDouble()).put("pitchDeg", pitchDeg.toDouble())
        .put("rollDeg", rollDeg.toDouble())
        .put("eyeVerticalDeg", eyeVerticalDeg.toDouble())
        .put("convergenceDeg", convergenceDeg.toDouble())
        .put("swapEyes", swapEyes)
        .put("layout", layout.name)

    companion object {
        fun fromJson(o: JSONObject) = SceneCalib(
            yawDeg = o.optDouble("yawDeg", 0.0).toFloat(),
            pitchDeg = o.optDouble("pitchDeg", 0.0).toFloat(),
            rollDeg = o.optDouble("rollDeg", 0.0).toFloat(),
            eyeVerticalDeg = o.optDouble("eyeVerticalDeg", 0.0).toFloat(),
            convergenceDeg = o.optDouble("convergenceDeg", 0.0).toFloat(),
            swapEyes = o.optBoolean("swapEyes", false),
            layout = VideoLayout.parse(o.optString("layout")),
        )
    }
}

/**
 * Video type: decides whether it is drawn as a hemisphere (VR180) or as a flat screen straight ahead (theater mode).
 * FLAT_SBS is a flat side-by-side 3D movie: each eye takes its own half.
 */
enum class VideoLayout {
    AUTO, VR180, FLAT, FLAT_SBS;

    /** How it is drawn: AUTO uses the automatic detection result (VideoTypeRules); the others follow the manual setting. */
    fun effective(auto: VideoLayout): VideoLayout = if (this == AUTO) auto else this

    /** Theater mode (flat screen). AUTO does not count here; first replace it with the actual type via effective. */
    val isTheater: Boolean get() = this == FLAT || this == FLAT_SBS

    /** The next option for the toggle button. */
    fun next(): VideoLayout = entries[(ordinal + 1) % entries.size]

    companion object {
        /** Unknown values (from a newer version, or hand-edited incorrectly) are treated as automatic detection. */
        fun parse(s: String?): VideoLayout = entries.firstOrNull { it.name == s } ?: AUTO
    }
}

data class SmbConnection(
    val host: String = "",
    val share: String = "",
    val user: String = "",
    val password: String = "",
    val domain: String = "",
) {
    fun toJson(): JSONObject = JSONObject().put("host", host).put("share", share)
        .put("user", user).put("password", password).put("domain", domain)

    companion object {
        fun fromJson(o: JSONObject) = SmbConnection(
            o.optString("host"), o.optString("share"), o.optString("user"),
            o.optString("password"), o.optString("domain"),
        )
    }
}

/** One NAS connection on the home screen. When name is blank, shows \\host\share. */
data class SmbProfile(
    val id: String,
    val name: String = "",
    val conn: SmbConnection = SmbConnection(),
    val bookmarks: List<String> = emptyList(),
) {
    val label: String get() = name.ifBlank { "\\\\${conn.host}\\${conn.share}" }

    fun withBookmark(path: String, saved: Boolean): SmbProfile {
        require(isBookmarkPath(path))
        if ((path in bookmarks) == saved) return this
        return copy(bookmarks = if (saved) bookmarks + path else bookmarks - path)
    }

    fun toJson(): JSONObject = conn.toJson().put("id", id).put("name", name)
        .put("bookmarks", JSONArray(bookmarks))

    companion object {
        /** Id used when upgrading the connection.json from version 0.1.16 or earlier into the first profile. */
        const val MIGRATED_ID = "migrated"

        fun isBookmarkPath(path: String): Boolean =
            '\\' !in path && '\u0000' !in path &&
                path.split('/').all { it.isNotEmpty() && it != "." && it != ".." }

        fun fromJson(o: JSONObject): SmbProfile {
            val paths = o.optJSONArray("bookmarks")
            return SmbProfile(
                o.optString("id"), o.optString("name"), SmbConnection.fromJson(o),
                (0 until (paths?.length() ?: 0)).mapNotNull { paths?.opt(it) as? String }
                    .filter(::isBookmarkPath).distinct(),
            )
        }

        fun listToJson(list: List<SmbProfile>): JSONObject =
            JSONObject().put("profiles", JSONArray().apply { list.forEach { put(it.toJson()) } })

        /** Items without an id (caused by hand editing) are skipped, so they cannot become impossible to edit or delete later. */
        fun listFromJson(o: JSONObject): List<SmbProfile> {
            val arr = o.optJSONArray("profiles") ?: return emptyList()
            return (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let(::fromJson)?.takeIf { it.id.isNotBlank() }
            }
        }

        /** The old format stored only one connection: it is upgraded to a profile only if a host is filled in. */
        fun migrate(old: SmbConnection?): List<SmbProfile> =
            if (old != null && old.host.isNotBlank()) listOf(SmbProfile(MIGRATED_ID, conn = old)) else emptyList()
    }
}
