package com.example.vr180.smb

import android.net.Uri
import android.util.Log
import com.example.vr180.model.SmbConnection
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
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
            // Per-request timeout. No socket read timeout (withSoTimeout): smbj's reader thread waits on the socket while idle,
            // so one would tear down a healthy connection after that long without traffic.
            .withTimeout(30, TimeUnit.SECONDS)
            // Leasing keeps a handle open per listed folder; closing a dead connection would wait for a reply to each of them
            .withDirectoryLeasingEnabled(false)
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
        // A cached share we never closed that reports closed means smbj is already tearing the connection down
        // (it closes shares first, then waits on replies for up to a minute), so do not keep using that connection.
        val cached = shares[shareName]
        val live = connection?.takeIf { it.isConnected && (cached == null || cached.isConnected) }
        if (live != null && cached != null) return cached

        val cn = live ?: run {
            dropConnection()
            // Test port 445 first with a 6 s timeout: a mistyped address is reported quickly, without waiting for smbj's 30 s timeout
            java.net.Socket().use { it.connect(java.net.InetSocketAddress(c.host, 445), 6_000) }
            client.connect(c.host).also { connection = it }
        }
        val ss = session ?: cn.authenticate(
            if (c.user.isBlank()) AuthenticationContext.guest()
            else AuthenticationContext(c.user, c.password.toCharArray(), c.domain)
        ).also { session = it }
        return (ss.connectShare(shareName) as DiskShare).also { shares[shareName] = it }
    }

    /**
     * Runs an SMB operation; if the connection turned out to be dead (NAS idle disconnect, Wi-Fi change), drops it and tries once more on a new one.
     * Only for operations that are safe to repeat.
     */
    private fun <T> withReconnect(op: () -> T): T {
        val used = synchronized(this) { connection }
        return retryOnceIfConnectionLost({ e ->
            Log.w(TAG, "SMB connection lost, reconnecting", e)
            // Leave a connection another thread has just set up alone
            synchronized(this) { if (connection === used || connection?.isConnected != true) dropConnection() }
        }, op)
    }

    fun list(host: String, shareName: String, dir: String): List<SmbEntry> = withReconnect {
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
    }

    fun openRead(uri: Uri): SmbFile = withReconnect { openOnce(uri) }

    private fun openOnce(uri: Uri): SmbFile {
        val (host, shareName, path) = parse(uri)
        return share(host, shareName).openFile(
            toSmbPath(path), EnumSet.of(AccessMask.GENERIC_READ), null,
            SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null,
        )
    }

    /** Reads a small file (e.g. a sidecar calibration file). Returns null if the file does not exist. */
    fun readText(uri: Uri): String? = withReconnect {
        // Open directly and treat "not found" as absent: one round trip fewer than checking existence first
        val f = try {
            openOnce(uri)
        } catch (e: SMBApiException) {
            if (e.status == NtStatus.STATUS_OBJECT_NAME_NOT_FOUND || e.status == NtStatus.STATUS_OBJECT_PATH_NOT_FOUND) null else throw e
        }
        f?.use { file -> file.getInputStream().use { it.readBytes() }.toString(Charsets.UTF_8) }
    }

    /** Writes a small file; throws an exception if the NAS share is read-only. */
    fun writeText(uri: Uri, text: String) {
        withReconnect {
            val (host, shareName, path) = parse(uri)
            share(host, shareName).openFile(
                toSmbPath(path), EnumSet.of(AccessMask.GENERIC_WRITE), null,
                SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OVERWRITE_IF, null,
            ).use { it.write(text.toByteArray(Charsets.UTF_8), 0L) }
        }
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

    @Synchronized fun closeAll() = dropConnection()

    /**
     * Closes the connection without logging off first: on a dead connection a polite close waits for replies that never come
     * (30 s per share and for the logoff). The NAS cleans up the session when the TCP connection closes.
     */
    @Synchronized private fun dropConnection() {
        try { connection?.close(true) } catch (e: Exception) { Log.w(TAG, "closing connection failed", e) }
        shares.clear(); session = null; connection = null
    }
}
