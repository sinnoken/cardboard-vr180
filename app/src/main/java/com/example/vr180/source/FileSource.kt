package com.example.vr180.source

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.example.vr180.R
import com.example.vr180.model.SmbProfile
import com.example.vr180.smb.SmbRepository
import java.io.IOException

/** A local folder cannot be read (usually because access was revoked). The UI turns this into a localized message via friendlyError. */
class FolderUnreadableException : IOException("Cannot read folder; access may have been revoked")

/** An item in the browse list. For SMB, id is a relative path; for a local folder, it is the SAF documentId. */
/** size -1 and modifiedMs 0 mean the source did not provide it. */
data class FsEntry(
    val name: String,
    val isDir: Boolean,
    val id: String,
    val size: Long = -1,
    val modifiedMs: Long = 0,
)

/**
 * Video source: NAS (SMB) or a local folder (Storage Access Framework).
 * The browse screen, the player, and scene calibration files access it only through this interface, without needing to know the underlying type.
 * list() does I/O, so call it on a background thread.
 */
interface FileSource {
    val label: String
    val rootId: String
    fun list(dirId: String): List<FsEntry>
    /** Address handed to the player (smb:// or content://). */
    fun playUri(entry: FsEntry): String
    /** Location of this video's scene calibration file in the same folder. */
    fun sidecar(dirId: String, baseName: String): SidecarRef
    /** Unique key for the folder (including the source), used to remember each folder's options. */
    fun folderKey(dirId: String): String
}

class SmbFileSource(val profile: SmbProfile, private val startPath: String = "") : FileSource {
    private val conn = profile.conn
    override val label = "\\\\${conn.host}\\${conn.share}"
    override val rootId = ""

    fun initialStack(): List<Pair<String, String>> = buildList {
        var path = rootId
        add("" to path)
        if (startPath.isNotEmpty()) {
            require(SmbProfile.isBookmarkPath(startPath))
            for (name in startPath.split('/')) {
                path = join(path, name)
                add(name to path)
            }
        }
    }

    override fun list(dirId: String): List<FsEntry> {
        SmbRepository.configure(conn)
        return SmbRepository.list(conn.host, conn.share, dirId).map { FsEntry(it.name, it.isDir, join(dirId, it.name), it.size, it.modifiedMs) }
    }

    override fun playUri(entry: FsEntry) =
        SmbRepository.buildUri(conn.host, conn.share, entry.id).toString()

    override fun sidecar(dirId: String, baseName: String) =
        SidecarRef.Smb(SmbRepository.buildUri(conn.host, conn.share, join(dirId, "$baseName.vr180.json")).toString())

    override fun folderKey(dirId: String) = SmbRepository.buildUri(conn.host, conn.share, dirId).toString()

    private fun join(dir: String, name: String) = if (dir.isEmpty()) name else "$dir/$name"
}

/**
 * A local folder the user granted through the system picker (phone storage, SD card, and USB drives all work).
 * The app can only access this folder and needs no storage permission.
 */
class LocalFileSource(
    context: Context,
    private val tree: Uri,
    override val label: String,
) : FileSource {
    private val resolver = context.applicationContext.contentResolver
    override val rootId: String = DocumentsContract.getTreeDocumentId(tree)

    override fun list(dirId: String): List<FsEntry> {
        val out = ArrayList<FsEntry>()
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dirId)
        val cols = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
        resolver.query(children, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                if (name.startsWith(".")) continue
                out += FsEntry(
                    name, c.getString(2) == Document.MIME_TYPE_DIR, id,
                    size = if (c.isNull(3)) -1 else c.getLong(3),
                    modifiedMs = if (c.isNull(4)) 0 else c.getLong(4),
                )
            }
        } ?: throw FolderUnreadableException()
        return out.sortedWith(compareBy({ !it.isDir }, { it.name.lowercase() }))
    }

    override fun playUri(entry: FsEntry) =
        DocumentsContract.buildDocumentUriUsingTree(tree, entry.id).toString()

    override fun sidecar(dirId: String, baseName: String) =
        SidecarRef.Local(tree.toString(), dirId, "$baseName.vr180.json")

    override fun folderKey(dirId: String) = DocumentsContract.buildDocumentUriUsingTree(tree, dirId).toString()

    companion object {
        /** Reads the folder's display name. */
        fun displayName(context: Context, tree: Uri): String {
            val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            return runCatching {
                context.contentResolver.query(doc, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)
                    ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
            }.getOrNull() ?: tree.lastPathSegment ?: context.getString(R.string.ui_local_folder_default)
        }
    }
}
