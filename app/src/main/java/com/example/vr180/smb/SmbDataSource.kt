package com.example.vr180.smb

import android.net.Uri
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeoutException
import com.hierynomus.smbj.share.File as SmbFile

/**
 * Lets ExoPlayer read files directly from SMB (the original file is passed straight through, no NAS transcoding).
 * ExoPlayer asks for only tens of KB at a time; one SMB request per read would be dragged down by network latency,
 * so this reads 2 MB into a buffer and hands it out in pieces, which lets high-bitrate 8K videos play.
 * Not larger: after a seek, a whole block must be read before the first byte can be handed out; on Wi-Fi, 4 MB would add about 0.1 to 0.3 s to the first frame after a seek.
 */
class SmbDataSource : BaseDataSource(/* isNetwork = */ true) {
    private var uri: Uri? = null
    private var file: SmbFile? = null
    private var position = 0L
    private var bytesRemaining = 0L
    private var opened = false

    private val chunk = ByteArray(CHUNK_SIZE)
    private var chunkStart = 0L
    private var chunkLen = 0

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        try {
            val f = SmbRepository.openRead(dataSpec.uri)
            file = f
            val size = f.fileInformation.standardInformation.endOfFile
            if (dataSpec.position > size) {
                throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            }
            position = dataSpec.position
            bytesRemaining =
                if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else size - position
        } catch (e: DataSourceException) {
            throw e
        } catch (e: Exception) {
            // Connection-refused and timeout IOExceptions must also be classified: if rethrown as-is, ExoPlayer treats them all as an "unknown I/O error"
            Log.w(TAG, "open failed: ${dataSpec.uri}", e)
            throw DataSourceException(e, openErrorCode(e))
        }
        chunkLen = 0
        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        if (position < chunkStart || position >= chunkStart + chunkLen) fillChunk()
        if (chunkLen == 0) return C.RESULT_END_OF_INPUT

        val idx = (position - chunkStart).toInt()
        val n = minOf(length.toLong(), (chunkLen - idx).toLong(), bytesRemaining).toInt()
        System.arraycopy(chunk, idx, buffer, offset, n)
        position += n
        bytesRemaining -= n
        bytesTransferred(n)
        return n
    }

    private fun fillChunk() {
        val f = file ?: throw IOException("File not opened")
        chunkStart = position
        var filled = 0
        try {
            // smbj reads at most the limit negotiated with the NAS (usually 1 to 8 MB), so keep reading until the request is filled
            while (filled < CHUNK_SIZE) {
                val r = f.read(chunk, position + filled, filled, CHUNK_SIZE - filled)
                if (r <= 0) break
                filled += r
            }
        } catch (e: Exception) {
            Log.w(TAG, "read failed at $position: $uri", e)
            throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        }
        chunkLen = filled
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        // A seek interrupts this thread. With the flag set, smbj fails before it sends CLOSE and the NAS keeps the file open
        val interrupted = Thread.interrupted()
        try {
            file?.close()
        } catch (e: Exception) {
            Log.w(TAG, "close failed: $uri", e)
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
            uri = null
            file = null
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }

    companion object {
        /** smbj error messages include the NT status name: file not found and access denied must be told apart from a network disconnect, so the player shows the real cause. */
        private fun openErrorCode(e: Exception): Int {
            val text = generateSequence<Throwable>(e) { it.cause }.take(8).joinToString(" ") { it.message.orEmpty() }
            return when {
                "STATUS_OBJECT_NAME_NOT_FOUND" in text || "STATUS_OBJECT_PATH_NOT_FOUND" in text ->
                    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
                "STATUS_ACCESS_DENIED" in text || "STATUS_LOGON_FAILURE" in text ->
                    PlaybackException.ERROR_CODE_IO_NO_PERMISSION
                // SocketTimeoutException: the port probe; TimeoutException: an smbj request that got no reply
                generateSequence<Throwable>(e) { it.cause }.take(8).any { it is SocketTimeoutException || it is TimeoutException } ->
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
                else -> PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
            }
        }

        const val CHUNK_SIZE = 2 * 1024 * 1024
        private const val TAG = "SmbDataSource"
    }
}
