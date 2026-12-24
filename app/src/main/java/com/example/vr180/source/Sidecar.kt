package com.example.vr180.source

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.example.vr180.smb.SmbRepository
import org.json.JSONObject
import java.io.IOException

/** Location of the scene calibration file (xxx.vr180.json next to the video). */
sealed class SidecarRef {
    data class Smb(val uri: String) : SidecarRef()
    data class Local(val tree: String, val parentId: String, val name: String) : SidecarRef()

    /** Key for the phone's local backup. */
    val key: String
        get() = when (this) {
            is Smb -> uri
            is Local -> "local:$tree|$parentId|$name"
        }

    fun encode(): String = when (this) {
        is Smb -> JSONObject().put("kind", "smb").put("uri", uri)
        is Local -> JSONObject().put("kind", "local").put("tree", tree)
            .put("parentId", parentId).put("name", name)
    }.toString()

    companion object {
        fun decode(s: String?): SidecarRef? = s?.let {
            runCatching {
                val o = JSONObject(it)
                when (o.getString("kind")) {
                    "smb" -> Smb(o.getString("uri"))
                    "local" -> Local(o.getString("tree"), o.getString("parentId"), o.getString("name"))
                    else -> null
                }
            }.getOrNull()
        }
    }
}

/**
 * Reads and writes the scene calibration file. Does I/O, so call it on a background thread.
 * read() returns null only when the file does not exist; a failure to find out throws, so callers never overwrite a file they could not see.
 */
class SidecarIo(context: Context) {
    private val resolver = context.applicationContext.contentResolver

    fun read(ref: SidecarRef): String? = when (ref) {
        is SidecarRef.Smb -> SmbRepository.readText(Uri.parse(ref.uri))
        is SidecarRef.Local -> findChild(ref)?.let { uri ->
            val input = resolver.openInputStream(uri) ?: throw IOException("Cannot open ${ref.name}")
            input.use { it.readBytes().toString(Charsets.UTF_8) }
        }
    }

    /** Read-only locations (a read-only NAS share, or a folder without write permission) throw an exception. */
    fun write(ref: SidecarRef, text: String) {
        when (ref) {
            is SidecarRef.Smb -> SmbRepository.writeText(Uri.parse(ref.uri), text)
            is SidecarRef.Local -> {
                val tree = Uri.parse(ref.tree)
                val target = findChild(ref) ?: DocumentsContract.createDocument(
                    resolver,
                    DocumentsContract.buildDocumentUriUsingTree(tree, ref.parentId),
                    "application/json",
                    ref.name,
                ) ?: throw IOException("Cannot create ${ref.name}")
                resolver.openOutputStream(target, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                    ?: throw IOException("Cannot write ${ref.name}")
            }
        }
    }

    private fun findChild(ref: SidecarRef.Local): Uri? {
        val tree = Uri.parse(ref.tree)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, ref.parentId)
        val cursor = resolver.query(
            children, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME), null, null, null,
        ) ?: throw FolderUnreadableException()
        cursor.use { c ->
            while (c.moveToNext()) {
                if (c.getString(1) == ref.name) return DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
            }
        }
        return null
    }
}
