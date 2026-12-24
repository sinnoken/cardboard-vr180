package com.example.vr180.ui

import android.content.Context
import androidx.annotation.StringRes
import com.example.vr180.R
import com.example.vr180.source.FolderUnreadableException
import com.hierynomus.protocol.transport.TransportException
import java.io.FileNotFoundException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeoutException

/**
 * Turns NAS / file read exceptions into readable messages (in the language of the context).
 * smbj error messages include the NT status code name (e.g. STATUS_LOGON_FAILURE); matching on the string avoids depending on exception classes.
 */
internal fun friendlyError(context: Context, t: Throwable): String =
    friendlyErrorRes(t)?.let { context.getString(it) } ?: t.message ?: t.javaClass.simpleName

/** The message for a known cause, or null. Also used by the player. */
@StringRes
internal fun friendlyErrorRes(t: Throwable): Int? {
    val chain = generateSequence(t) { it.cause }.take(8).toList()
    val text = chain.joinToString(" ") { it.message.orEmpty() }
    fun has(s: String) = text.contains(s, ignoreCase = true)
    return when {
        chain.any { it is FolderUnreadableException } -> R.string.ui_error_folder_unreadable
        has("STATUS_LOGON_FAILURE") || has("STATUS_WRONG_PASSWORD") -> R.string.ui_error_logon_failure
        has("STATUS_ACCOUNT_DISABLED") || has("STATUS_ACCOUNT_LOCKED_OUT") -> R.string.ui_error_account_disabled
        has("STATUS_BAD_NETWORK_NAME") -> R.string.ui_error_bad_share
        has("STATUS_ACCESS_DENIED") -> R.string.ui_error_access_denied
        has("STATUS_OBJECT_NAME_NOT_FOUND") || has("STATUS_OBJECT_PATH_NOT_FOUND") -> R.string.ui_error_path_not_found
        chain.any { it is UnknownHostException } -> R.string.ui_error_unknown_host
        chain.any { it is SocketTimeoutException || it is TimeoutException } -> R.string.ui_error_timeout
        chain.any { it is SocketException || it is TransportException } -> R.string.ui_error_connect
        chain.any { it is FileNotFoundException } -> R.string.ui_error_file_not_found
        chain.any { it is SecurityException } -> R.string.ui_error_security
        else -> null
    }
}
