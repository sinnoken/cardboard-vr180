package com.example.vr180.smb

import androidx.media3.common.PlaybackException
import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.protocol.transport.TransportException
import com.hierynomus.smbj.common.SMBRuntimeException
import java.io.EOFException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeoutException

/** NAS replies meaning our session or tree connect is gone on its side; a new connection fixes them. */
private val LOST_STATUSES = setOf(
    NtStatus.STATUS_NETWORK_NAME_DELETED,
    NtStatus.STATUS_USER_SESSION_DELETED,
    NtStatus.STATUS_NETWORK_SESSION_EXPIRED,
)

private fun causes(e: Throwable) = generateSequence(e) { it.cause }.take(8)

/**
 * Whether [e] means the SMB connection or session is no longer usable, so reconnecting may help.
 * File-level errors (not found, access denied) and interrupts are not: an interrupt is ExoPlayer cancelling a load
 * (smbj wraps it in a TransportException), and resetting then would cut the connection other readers share.
 */
internal fun isConnectionLost(e: Throwable): Boolean {
    if (causes(e).any { it is InterruptedException || (it is InterruptedIOException && it !is SocketTimeoutException) }) return false
    // Could not reach the NAS at all (port probe): a retry would only make the user wait twice for the same error
    if (causes(e).any { it is ConnectException || it is NoRouteToHostException }) return false
    return causes(e).any { t ->
        t is TransportException || t is SocketException || t is EOFException || t is TimeoutException ||
            (t is SMBApiException && t.status in LOST_STATUSES) ||
            (t is SMBRuntimeException && t.message.orEmpty().endsWith("has already been closed"))
    }
}

/** Whether [e] means the NAS cannot be reached at all right now (port probe failed), so every other request would fail the same way. */
internal fun isNasUnreachable(e: Throwable): Boolean = causes(e).any {
    it is ConnectException || it is NoRouteToHostException || it is SocketTimeoutException || it is UnknownHostException
}

/**
 * ExoPlayer error code for a failed open or read. Only real network trouble is reported as such; causes without a code of their own
 * (login refused, share gone, unknown) are IO_UNSPECIFIED and the player looks at the exception for the message.
 */
internal fun playbackErrorCode(e: Throwable): Int {
    val statuses = causes(e).filterIsInstance<SMBApiException>().map { it.status }.toList()
    return when {
        NtStatus.STATUS_OBJECT_NAME_NOT_FOUND in statuses || NtStatus.STATUS_OBJECT_PATH_NOT_FOUND in statuses ->
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
        NtStatus.STATUS_ACCESS_DENIED in statuses -> PlaybackException.ERROR_CODE_IO_NO_PERMISSION
        // SocketTimeoutException: the port probe; TimeoutException: an smbj request that got no reply
        causes(e).any { it is SocketTimeoutException || it is TimeoutException } ->
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
        isNasUnreachable(e) || isConnectionLost(e) -> PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
        else -> PlaybackException.ERROR_CODE_IO_UNSPECIFIED
    }
}

/** Runs [op]; if it fails because the connection was lost, calls [reset] and runs it once more (the second failure is thrown). */
internal fun <T> retryOnceIfConnectionLost(reset: (Throwable) -> Unit, op: () -> T): T =
    try {
        op()
    } catch (e: Exception) {
        if (!isConnectionLost(e)) throw e
        reset(e)
        op()
    }
