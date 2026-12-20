package com.example.vr180.player

import android.content.Context
import android.net.Uri
import androidx.media3.datasource.ContentDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.example.vr180.smb.SmbDataSource
import java.io.IOException

/**
 * Chooses how to read by address type: smb:// uses SMB, content:// uses Android's built-in local file reading.
 * Deliberately does not use DefaultDataSource, so the player only ever reads from these two sources.
 */
class RoutingDataSource(context: Context) : DataSource {
    private val smb = SmbDataSource()
    private val content = ContentDataSource(context)
    private var active: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        smb.addTransferListener(transferListener)
        content.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val d = when (dataSpec.uri.scheme) {
            "smb" -> smb
            "content" -> content
            else -> throw IOException("Unsupported URI: ${dataSpec.uri}")
        }
        active = d
        return d.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        active?.read(buffer, offset, length) ?: throw IOException("Data source not opened")

    override fun getUri(): Uri? = active?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = active?.responseHeaders ?: emptyMap()

    override fun close() {
        try {
            active?.close()
        } finally {
            active = null
        }
    }

    class Factory(context: Context) : DataSource.Factory {
        private val app = context.applicationContext
        override fun createDataSource(): DataSource = RoutingDataSource(app)
    }
}
