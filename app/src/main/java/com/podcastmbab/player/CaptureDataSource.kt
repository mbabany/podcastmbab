package com.podcastmbab.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile

/**
 * Lit une capture de streaming pendant qu'elle se télécharge : attend les octets pas encore arrivés
 * (le téléchargement va bien plus vite que la lecture), puis lit le fichier local.
 */
@UnstableApi
class CaptureDataSource(private val captures: StreamCaptures) : BaseDataSource(/* isNetwork = */ true) {
    private var uri: Uri? = null
    private var cap: StreamCaptures.Capture? = null
    private var raf: RandomAccessFile? = null
    private var position = 0L
    private var remaining = C.LENGTH_UNSET.toLong()
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val id = dataSpec.uri.host?.toLongOrNull() ?: throw IOException("URI de capture invalide")
        val c = captures.ensure(id) ?: throw IOException("Capture absente pour l'épisode $id")
        c.awaitHeaders(OPEN_TIMEOUT_MS)
        cap = c
        position = dataSpec.position
        val total = c.totalLength
        remaining = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            total > 0 -> total - position
            else -> C.LENGTH_UNSET.toLong()
        }
        raf = RandomAccessFile(c.file, "r")
        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val c = cap ?: throw IOException("Non ouvert")
        var waited = 0L
        while (c.written <= position) {
            if (c.done) return C.RESULT_END_OF_INPUT
            c.error?.let { throw IOException(it) }
            if (waited > READ_TIMEOUT_MS) throw IOException("Délai dépassé (capture)")
            try { Thread.sleep(POLL_MS) } catch (e: InterruptedException) { throw InterruptedIOException() }
            waited += POLL_MS
        }
        var toRead = minOf(length.toLong(), c.written - position)
        if (remaining != C.LENGTH_UNSET.toLong()) toRead = minOf(toRead, remaining)
        val f = raf ?: throw IOException("Non ouvert")
        f.seek(position)
        val r = f.read(buffer, offset, toRead.toInt())
        if (r < 0) return C.RESULT_END_OF_INPUT
        position += r
        if (remaining != C.LENGTH_UNSET.toLong()) remaining -= r
        bytesTransferred(r)
        return r
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        runCatching { raf?.close() }
        raf = null
        cap = null
        if (opened) { opened = false; transferEnded() }
    }

    companion object {
        private const val POLL_MS = 20L
        private const val OPEN_TIMEOUT_MS = 30_000L
        private const val READ_TIMEOUT_MS = 60_000L
    }
}

/** Choisit la source selon le schéma de l'URI : capture ([StreamCaptures.SCHEME]) ou source par défaut. */
@UnstableApi
class SchemeSwitchingDataSource(
    private val default: DataSource,
    private val capture: DataSource,
) : DataSource {
    private var current: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        default.addTransferListener(transferListener)
        capture.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val ds = if (dataSpec.uri.scheme == StreamCaptures.SCHEME) capture else default
        current = ds
        return ds.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = current!!.read(buffer, offset, length)
    override fun getUri(): Uri? = current?.uri
    override fun getResponseHeaders(): Map<String, List<String>> = current?.responseHeaders ?: emptyMap()
    override fun close() { current?.close(); current = null }
}
