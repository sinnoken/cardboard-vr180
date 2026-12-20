package com.example.vr180.smb

import android.net.Uri
import android.util.Log
import com.example.vr180.model.SmbConnection
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.security.bc.BCSecurityProvider
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.File as SmbFile
import java.util.EnumSet
import java.util.concurrent.TimeUnit

private const val TAG = "SmbRepository"

data class SmbEntry(val name: String, val isDir: Boolean, val size: Long, val modifiedMs: Long)

/**
 * Manages the SMB connection to a single NAS (SMB2/3, via smbj). All methods do network I/O, so call them on a background thread.
 * Video addresses are uniformly written as smb://host/share/path and handed to SmbDataSource for playback.
 */
object SmbRepository {
    private val client = SMBClient(
        SmbConfig.builder()
            // Android's built-in BouncyCastle is trimmed down, so the full version must be specified
            .withSecurityProvider(BCSecurityProvider())
            .withMultiProtocolNegotiate(true)
            .withReadBufferSize(8 * 1024 * 1024)   // Actual limit depends on the NAS's negotiated result
            .withTimeout(30, TimeUnit.SECONDS)
            .withSoTimeout(30, TimeUnit.SECONDS)
            .build()
    )

    @Volatile private var conn: SmbConnection? = null
    private var connection: Connection? = null
    private var session: Session? = null
    private val shares = HashMap<String, DiskShare>()

    /** Whether the current connection is to this host and share (the same place may have been saved with different accounts; an existing connection is not switched). */
    fun isConfiguredFor(host: String?, share: String?): Boolean =
        conn?.let { it.host == host && it.share == share } ?: false

    fun configure(c: SmbConnection) {
        // Called on the main thread by the player: if the settings have not changed (almost always), skip the lock, so a slow NAS cannot block the main thread on a connection held by another thread
        if (c == conn) return
        synchronized(this) {
            if (c != conn) {
                closeAll()
                conn = c
            }
        }
    }

    @Synchronized fun share(host: String, shareName: String): DiskShare {
        val c = conn ?: error("NAS connection not configured")
        check(host.equals(c.host, ignoreCase = true)) { "No credentials for $host" }
        shares[shareName]?.let { if (it.isConnected) return it }

        val cn = connection?.takeIf { it.isConnected } ?: run {
            // Test port 445 first with a 6 s timeout: a mistyped address is reported quickly, without waiting for smbj's 30 s timeout
            java.net.Socket().use { it.connect(java.net.InetSocketAddress(c.host, 445), 6_000) }
            client.connect(c.host)
        }.also {
            connection = it; session = null; shares.clear()
        }
        val ss = session ?: cn.authenticate(
            if (c.user.isBlank()) AuthenticationContext.guest()
            else AuthenticationContext(c.user, c.password.toCharArray(), c.domain)
        ).also { session = it }
        return (ss.connectShare(shareName) as DiskShare).also { shares[shareName] = it }
    }

    fun list(host: String, shareName: String, dir: String): List<SmbEntry> =
        share(host, shareName).list(toSmbPath(dir))
            .filter { it.fileName != "." && it.fileName != ".." && !it.fileName.startsWith(".") }
            .map {
                SmbEntry(
                    it.fileName,
                    (it.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L,
                    it.endOfFile,
                    it.lastWriteTime.toEpochMillis(),
                )
            }
            .sortedWith(compareBy({ !it.isDir }, { it.name.lowercase() }))

    fun openRead(uri: Uri): SmbFile {
        val (host, shareName, path) = parse(uri)
        return share(host, shareName).openFile(
            toSmbPath(path), EnumSet.of(AccessMask.GENERIC_READ), null,
            SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null,
        )
    }

    /** Reads a small file (e.g. a sidecar calibration file). Returns null if the file does not exist. */
    fun readText(uri: Uri): String? {
        val (host, shareName, path) = parse(uri)
        val s = share(host, shareName)
        if (!s.fileExists(toSmbPath(path))) return null
        openRead(uri).use { f -> return f.getInputStream().use { it.readBytes() }.toString(Charsets.UTF_8) }
    }

    /** Writes a small file; throws an exception if the NAS share is read-only. */
    fun writeText(uri: Uri, text: String) {
        val (host, shareName, path) = parse(uri)
        share(host, shareName).openFile(
            toSmbPath(path), EnumSet.of(AccessMask.GENERIC_WRITE), null,
            SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OVERWRITE_IF, null,
        ).use { it.write(text.toByteArray(Charsets.UTF_8), 0L) }
    }

    fun buildUri(host: String, shareName: String, path: String): Uri =
        Uri.Builder().scheme("smb").authority(host)
            .path("/" + shareName + "/" + path.trim('/')).build()

    private fun parse(uri: Uri): Triple<String, String, String> {
        val host = uri.host ?: error("Invalid SMB URI: $uri")
        val segs = uri.pathSegments
        require(segs.size >= 2) { "Invalid SMB URI: $uri" }
        return Triple(host, segs[0], segs.drop(1).joinToString("/"))
    }

    private fun toSmbPath(p: String) = p.trim('/').replace('/', '\\')

    @Synchronized fun closeAll() {
        // Closing a dead connection may throw; keep going so the next share() reconnects, but log it.
        try { shares.values.forEach { it.close() } } catch (e: Exception) { Log.w(TAG, "closing shares failed", e) }
        try { session?.close() } catch (e: Exception) { Log.w(TAG, "closing session failed", e) }
        try { connection?.close() } catch (e: Exception) { Log.w(TAG, "closing connection failed", e) }
        shares.clear(); session = null; connection = null
    }
}
