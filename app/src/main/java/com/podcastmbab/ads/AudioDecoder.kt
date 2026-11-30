package com.podcastmbab.ads

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Décode un fichier audio (MediaCodec, au fil de l'eau) et calcule son empreinte du son.
 *
 * v0.7.3 (≈ 5 min par épisode sur téléphone en v0.7) : la boucle attendait jusqu'à 10 ms à chaque trame MP3
 * (~250 000 trames pour 1 h 40). Désormais toutes les entrées disponibles sont fournies et toutes les sorties
 * prêtes sont vidées sans attendre ; on ne patiente (1 ms) que si rien n'a avancé. L'empreinte est calculée sur
 * un second fil pendant le décodage.
 */
object AudioDecoder {
    private const val IDLE_WAIT_US = 1_000L

    private class Chunk(val data: ShortArray, val count: Int, val channels: Int, val rate: Int)
    private val END = Chunk(ShortArray(0), 0, 0, 0)

    fun print(file: File, isCancelled: () -> Boolean = { false }, onProgress: (permille: Int) -> Unit = {}): AudioPrint {
        val ex = MediaExtractor()
        // Calcul de l'empreinte en parallèle du décodage
        val queue = ArrayBlockingQueue<Chunk>(64)
        val printer = AudioPrinter()
        var consumerError: Throwable? = null
        val consumer = Thread({
            try {
                while (true) {
                    val c = queue.take()
                    if (c === END) break
                    printer.push(c.data, c.count, c.channels, c.rate)
                }
            } catch (_: InterruptedException) {
            } catch (t: Throwable) {
                consumerError = t
            }
        }, "audioprint").apply { priority = Thread.NORM_PRIORITY - 1; start() }
        fun send(c: Chunk) {
            while (!queue.offer(c, 50, TimeUnit.MILLISECONDS)) {
                consumerError?.let { throw it }
                if (isCancelled()) throw java.util.concurrent.CancellationException("Annulé")
            }
        }
        try {
            ex.setDataSource(file.path)
            val track = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("Pas de piste audio")
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            val durationUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
            var lastPermille = -1
            val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            try {
                codec.configure(fmt, null, null, 0)
                codec.start()
                var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                var isFloat = false
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                var loops = 0
                while (!outputDone) {
                    if (++loops % 64 == 0 && isCancelled()) throw java.util.concurrent.CancellationException("Annulé")
                    var progressed = false
                    // Toutes les entrées disponibles, sans attendre
                    while (!inputDone) {
                        val i = codec.dequeueInputBuffer(0)
                        if (i < 0) break
                        val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val t = ex.sampleTime
                            codec.queueInputBuffer(i, 0, n, t, 0)
                            ex.advance()
                            if (durationUs > 0) {
                                val pm = (t * 1000 / durationUs).toInt().coerceIn(0, 1000)
                                if (pm != lastPermille) { lastPermille = pm; onProgress(pm) }
                            }
                        }
                        progressed = true
                    }
                    // Toutes les sorties prêtes ; on n'attend (brièvement) que si rien n'a avancé
                    var wait = if (progressed) 0L else IDLE_WAIT_US
                    while (true) {
                        val o = codec.dequeueOutputBuffer(info, wait)
                        wait = 0L
                        if (o == MediaCodec.INFO_TRY_AGAIN_LATER) break
                        if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            val of = codec.outputFormat
                            channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            isFloat = of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                                of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                            continue
                        }
                        if (o < 0) continue
                        if (info.size > 0) {
                            val bb = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                            bb.position(info.offset); bb.limit(info.offset + info.size)
                            val data = if (isFloat) {
                                val fb = bb.asFloatBuffer()
                                ShortArray(fb.remaining()) { (fb.get().coerceIn(-1f, 1f) * 32767f).toInt().toShort() }
                            } else {
                                val sb = bb.asShortBuffer()
                                ShortArray(sb.remaining()).also { sb.get(it) }
                            }
                            send(Chunk(data, data.size, channels, rate))
                        }
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) { outputDone = true; break }
                    }
                }
            } finally {
                runCatching { codec.stop() }
                codec.release()
            }
            send(END)
            consumer.join()
            consumerError?.let { throw it }
            return printer.finish()
        } finally {
            if (consumer.isAlive) { consumer.interrupt(); consumer.join(1_000) }
            ex.release()
        }
    }
}
