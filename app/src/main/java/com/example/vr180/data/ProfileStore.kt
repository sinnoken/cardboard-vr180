package com.example.vr180.data

import android.content.Context
import com.example.vr180.input.ControllerChoice
import com.example.vr180.player.worthResuming
import com.example.vr180.model.DeviceCalib
import com.example.vr180.model.LensProfile
import com.example.vr180.model.SceneCalib
import com.example.vr180.model.SmbConnection
import com.example.vr180.model.SmbProfile
import com.example.vr180.model.VideoLayout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * All settings are stored as JSON in the app's private directory (filesDir/vr180).
 * The format is kept simple so a later PWA version can read the same JSON.
 * Note: SMB passwords are stored in plain text in the app's private directory (other apps cannot read them, but a rooted phone can).
 */
class ProfileStore(context: Context) {
    private val dir = File(context.filesDir, "vr180").apply { mkdirs() }
    private val sceneDir = File(dir, "scenes").apply { mkdirs() }

    @Synchronized fun loadDevice(): DeviceCalib =
        read("device.json")?.let(DeviceCalib::fromJson) ?: DeviceCalib()

    @Synchronized fun saveDevice(d: DeviceCalib) = write("device.json", d.toJson())

    @Synchronized fun loadControllerChoice(): ControllerChoice =
        ControllerChoice.parse(read("controller.json")?.optString("choice"))

    @Synchronized fun saveControllerChoice(c: ControllerChoice) =
        write("controller.json", JSONObject().put("choice", c.name))

    /** defaultDescending: default direction when switching to this sort (name A to Z; date and size: newest or largest first). */
    enum class BrowseSort(val defaultDescending: Boolean) { NAME(false), DATE(true), SIZE(true) }

    /** Type filter for the list. FLAT includes 2D and 3D (both are theater mode); videos whose type is unknown are shown in both. */
    enum class TypeFilter {
        ALL, VR, FLAT;

        fun accepts(layout: VideoLayout?): Boolean = when {
            layout == null || this == ALL -> true
            this == VR -> !layout.isTheater
            else -> layout.isTheater
        }
    }

    /**
     * How the video list is displayed. Sorting and hiding small files are shared by NAS and local folders;
     * "Include subfolders" is remembered per folder: flatFolders holds the open folder keys (FileSource.folderKey), most recently opened first.
     */
    data class BrowseOptions(
        val sort: BrowseSort = BrowseSort.NAME,
        val descending: Boolean = sort.defaultDescending,
        val hideSmall: Boolean = true,
        val flatFolders: List<String> = emptyList(),
        val typeFilter: TypeFilter = TypeFilter.ALL,
    ) {
        fun isFlat(folder: String) = folder in flatFolders

        fun withFlat(folder: String, on: Boolean): BrowseOptions {
            val rest = flatFolders.filter { it != folder }
            return copy(flatFolders = (if (on) listOf(folder) + rest else rest).take(MAX_FLAT_FOLDERS))
        }

        fun toJson(): JSONObject = JSONObject()
            .put("sort", sort.name).put("descending", descending).put("hideSmall", hideSmall)
            .put("flatFolders", JSONArray(flatFolders))
            .put("typeFilter", typeFilter.name)

        companion object {
            /** Remembers a few folders that have "include subfolders" turned on. */
            const val MAX_FLAT_FOLDERS = 200

            /** The old global includeSubfolders field is no longer read; after an upgrade, every folder starts with it off. */
            fun fromJson(o: JSONObject): BrowseOptions {
                val d = BrowseOptions()
                val sort = BrowseSort.entries.firstOrNull { it.name == o.optString("sort") } ?: d.sort
                val flat = o.optJSONArray("flatFolders")
                return BrowseOptions(
                    sort = sort,
                    descending = o.optBoolean("descending", sort.defaultDescending),
                    hideSmall = o.optBoolean("hideSmall", d.hideSmall),
                    flatFolders = if (flat == null) emptyList()
                        else (0 until flat.length()).mapNotNull { flat.optString(it).ifEmpty { null } },
                    typeFilter = TypeFilter.entries.firstOrNull { it.name == o.optString("typeFilter") } ?: d.typeFilter,
                )
            }
        }
    }

    @Synchronized fun loadBrowseOptions(): BrowseOptions =
        read("browse.json")?.let(BrowseOptions::fromJson) ?: BrowseOptions()

    @Synchronized fun saveBrowseOptions(b: BrowseOptions) = write("browse.json", b.toJson())

    /**
     * NAS connection list. If connections.json does not exist, upgrade from the old connection.json (the old file is kept, not deleted);
     * if the file exists but is corrupt, return an empty list without upgrading, so deleted old connections do not reappear.
     */
    @Synchronized fun loadSmbProfiles(): List<SmbProfile> =
        if (File(dir, "connections.json").exists()) read("connections.json")?.let(SmbProfile::listFromJson).orEmpty()
        else SmbProfile.migrate(read("connection.json")?.let(SmbConnection::fromJson))

    @Synchronized fun saveSmbProfiles(list: List<SmbProfile>) {
        writeSmbProfiles(list)
    }

    private fun writeSmbProfiles(list: List<SmbProfile>): Boolean =
        writeFile(File(dir, "connections.json"), SmbProfile.listToJson(list))

    @Synchronized fun setSmbBookmark(profileId: String, path: String, saved: Boolean): SmbProfile {
        val profiles = loadSmbProfiles()
        val profile = profiles.firstOrNull { it.id == profileId } ?: throw IOException("NAS connection not found")
        val updated = profile.withBookmark(path, saved)
        if (updated != profile && !writeSmbProfiles(profiles.map { if (it.id == profileId) updated else it })) {
            throw IOException("Could not save connections.json")
        }
        return updated
    }

    /** Local folders the user has granted access to (SAF tree URIs). */
    data class LocalFolder(val uri: String, val name: String)

    @Synchronized fun loadFolders(): List<LocalFolder> =
        read("folders.json")?.optJSONArray("folders")?.let { arr ->
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                LocalFolder(o.optString("uri"), o.optString("name"))
            }
        }.orEmpty()

    @Synchronized fun saveFolders(list: List<LocalFolder>) {
        val arr = JSONArray().apply { list.forEach { put(JSONObject().put("uri", it.uri).put("name", it.name)) } }
        write("folders.json", JSONObject().put("folders", arr))
    }

    data class Lenses(val profiles: List<LensProfile>, val activeId: String) {
        val active: LensProfile get() = profiles.firstOrNull { it.id == activeId } ?: profiles.first()
    }

    @Synchronized fun loadLenses(): Lenses {
        val o = read("lenses.json")
        val saved = o?.optJSONArray("profiles")?.let { arr ->
            (0 until arr.length()).map { LensProfile.fromJson(arr.getJSONObject(it)) }
        }.orEmpty().filter { !it.isPreset }
        // Built-in profiles always use the values in code, so they go first
        val list = LensProfile.presets() + saved
        val active = o?.optString("activeId").orEmpty()
            .takeIf { id -> list.any { it.id == id } } ?: LensProfile.CARDBOARD_DEFAULT_ID
        return Lenses(list, active)
    }

    @Synchronized fun activate(id: String) = saveLenses(loadLenses().copy(activeId = id))

    @Synchronized fun saveLenses(l: Lenses) {
        val arr = JSONArray().apply { l.profiles.filter { !it.isPreset }.forEach { put(it.toJson()) } }
        write("lenses.json", JSONObject().put("activeId", l.activeId).put("profiles", arr))
    }

    /** Updates (or adds) a profile and makes it active. Built-in profiles cannot be modified; callers must first save a copy under a new id. */
    @Synchronized fun upsertActive(p: LensProfile) {
        require(!p.isPreset) { "Preset profiles are read-only" }
        val cur = loadLenses()
        val list = if (cur.profiles.any { it.id == p.id })
            cur.profiles.map { if (it.id == p.id) p else it } else cur.profiles + p
        saveLenses(Lenses(list, p.id))
    }

    /** Last playback position of a video. The key is the same as for scene calibration (all versions of one video share it); stored as SHA-1. */
    @Synchronized fun loadPosition(key: String): Long? {
        val h = hash(key)
        val arr = read("positions.json")?.optJSONArray("items") ?: return null
        return (0 until arr.length()).map { arr.optJSONObject(it) }
            .firstOrNull { it?.optString("key") == h }?.optLong("posMs")
    }

    /**
     * Per-video type record (used for the type badge in the list); the key is the same as for scene calibration.
     * manual: set by the user (the real setting lives in scene calibration; this is a copy so the list does not read every file from the NAS);
     * any other value is the automatic detection from the last playback.
     */
    data class VideoTypeEntry(val layout: VideoLayout, val manual: Boolean) {
        fun toJson(hashedKey: String): JSONObject =
            JSONObject().put("key", hashedKey).put("layout", layout.name).put("manual", manual)

        companion object {
            /** Unknown types and AUTO are not valid records. */
            fun fromJson(o: JSONObject): VideoTypeEntry? {
                val l = VideoLayout.parse(o.optString("layout")).takeIf { it != VideoLayout.AUTO } ?: return null
                return VideoTypeEntry(l, o.optBoolean("manual", false))
            }
        }
    }

    /** Snapshot of the type records at one point in time, looked up by the video's key. */
    class VideoTypes internal constructor(
        private val byHash: Map<String, VideoTypeEntry>,
        private val hash: (String) -> String,
    ) {
        operator fun get(key: String): VideoTypeEntry? = byHash[hash(key)]
    }

    @Synchronized fun loadVideoTypes(): VideoTypes {
        val arr = read("video_types.json")?.optJSONArray("items")
        val map = HashMap<String, VideoTypeEntry>()
        for (i in 0 until (arr?.length() ?: 0)) {
            val o = arr?.optJSONObject(i) ?: continue
            val key = o.optString("key").ifEmpty { null } ?: continue
            VideoTypeEntry.fromJson(o)?.let { map.putIfAbsent(key, it) }
        }
        return VideoTypes(map, ::hash)
    }

    /** Records the automatic result; leaves it alone if this video was set manually (manual wins). */
    @Synchronized fun saveAutoType(key: String, layout: VideoLayout) {
        if (loadVideoTypes()[key]?.manual == true) return
        putVideoType(key, VideoTypeEntry(layout, manual = false))
    }

    /** Copy of the manual setting; when layout is AUTO, clears the manual record (the next playback records the automatic result). */
    @Synchronized fun saveManualType(key: String, layout: VideoLayout) {
        if (layout == VideoLayout.AUTO) {
            if (loadVideoTypes()[key]?.manual == true) putVideoType(key, null)
        } else {
            putVideoType(key, VideoTypeEntry(layout, manual = true))
        }
    }

    /** Newest first, keeping only MAX_VIDEO_TYPES entries; a null entry deletes this video's record. */
    private fun putVideoType(key: String, entry: VideoTypeEntry?) {
        val h = hash(key)
        val old = read("video_types.json")?.optJSONArray("items")
        val others = (0 until (old?.length() ?: 0)).mapNotNull { old?.optJSONObject(it) }
            .filter { it.optString("key") != h }
        val keep = listOfNotNull(entry?.toJson(h)) + others
        val arr = JSONArray().apply { keep.take(MAX_VIDEO_TYPES).forEach { put(it) } }
        write("video_types.json", JSONObject().put("items", arr))
    }

    /** Remembers positions (newest first, keeping only MAX_POSITIONS entries); deletes this video's record when it is not worth resuming. */
    @Synchronized fun savePosition(key: String, posMs: Long, durMs: Long) {
        val h = hash(key)
        val old = read("positions.json")?.optJSONArray("items")
        val others = (0 until (old?.length() ?: 0)).mapNotNull { old?.optJSONObject(it) }
            .filter { it.optString("key") != h }
        val keep = if (worthResuming(posMs, durMs)) {
            listOf(JSONObject().put("key", h).put("posMs", posMs).put("durMs", durMs)) + others
        } else others
        val arr = JSONArray().apply { keep.take(MAX_POSITIONS).forEach { put(it) } }
        write("positions.json", JSONObject().put("items", arr))
    }

    @Synchronized fun loadScene(key: String): SceneCalib? =
        readFile(File(sceneDir, hash(key) + ".json"))?.let(SceneCalib::fromJson)

    @Synchronized fun saveScene(key: String, s: SceneCalib) {
        writeFile(File(sceneDir, hash(key) + ".json"), s.toJson())
    }

    private fun read(name: String) = readFile(File(dir, name))
    private fun readFile(f: File): JSONObject? =
        if (f.exists()) runCatching { JSONObject(f.readText()) }.getOrNull() else null

    private fun write(name: String, o: JSONObject) {
        writeFile(File(dir, name), o)
    }

    private fun writeFile(f: File, o: JSONObject): Boolean {
        // Write a temp file and then rename it, so a power loss mid-write cannot corrupt the settings
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(o.toString(2))
        return tmp.renameTo(f)
    }

    private fun hash(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray())
            .joinToString("") { "%02x".format(it) }

    private companion object {
        const val MAX_POSITIONS = 200
        const val MAX_VIDEO_TYPES = 200
    }
}
