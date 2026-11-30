package com.podcastmbab.ads

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference

/**
 * Décode un fichier audio (MediaCodec, au fil de l'eau) et calcule son empreinte du son.
 *
 * - v0.7.3 : entrées / sorties MediaCodec sans attente inutile.
 * - v0.7.6 (≈ 5 min par épisode sur téléphone, même au premier plan) : le fichier est découpé en tranches de temps
 *   décodées **en parallèle** (un extracteur, un décodeur et un calcul d'empreinte par tranche, sur des cœurs
 *   différents), puis les empreintes sont recollées à leur place exacte dans le temps ([Slices.join]).
 */
object AudioDecoder {
    private const val IDLE_WAIT_US = 1_000L

    fun print(file: File, isCancelled: () -> Boolean = { false }, onProgress: (permille: Int) -> Unit = {}): AudioPrint {
        val durationUs = probeDurationUs(file)
        val n = Slices.count(durationUs, Runtime.getRuntime().availableProcessors())
        val bounds = LongArray(n + 1) { if (it == n) Long.MAX_VALUE else durationUs * it / n }
        val results = arrayOfNulls<IntArray>(n)
        val permille = IntArray(n)
        val error = AtomicReference<Throwable?>(null)
        val stop = { isCancelled() || error.get() != null }
        val threads = (0 until n).map { k ->
            Thread({
                try {
                    results[k] = decodeSlice(file, bounds[k], bounds[k + 1], durationUs, stop) { pm ->
                        permille[k] = pm
                        onProgress(permille.sum() / n)
                    }
                } catch (t: Throwable) {
                    error.compareAndSet(null, t)
                }
            }, "audioprint-$k").apply { start() }
        }
        threads.forEach { it.join() }
        error.get()?.let { throw it }
        if (isCancelled()) throw java.util.concurrent.CancellationException("Annulé")
        return AudioPrint(Slices.join(results.map { it!! }, LongArray(n) { bounds[it] }))
    }

    private fun probeDurationUs(file: File): Long {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(file.path)
            val t = audioTrack(ex)
            val f = ex.getTrackFormat(t)
            return if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) else 0L
        } finally {
            ex.release()
        }
    }

    private fun audioTrack(ex: MediaExtractor) = (0 until ex.trackCount).firstOrNull {
        ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
    } ?: error("Pas de piste audio")

    /** Décode [startUs, endUs) et renvoie l'empreinte de cette tranche. */
    private fun decodeSlice(
        file: File, startUs: Long, endUs: Long, durationUs: Long, stop: () -> Boolean, onProgress: (Int) -> Unit,
    ): IntArray {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(file.path)
            val track = audioTrack(ex)
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            if (startUs > 0) ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val sliceEnd = if (endUs == Long.MAX_VALUE) durationUs else endUs
            val span = (sliceEnd - startUs).coerceAtLeast(1)
            var lastPm = -1
            val printer = AudioPrinter()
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
                var shorts = ShortArray(0)
                while (!outputDone) {
                    if (++loops % 64 == 0 && stop()) throw java.util.concurrent.CancellationException("Annulé")
                    var progressed = false
                    while (!inputDone) {
                        val i = codec.dequeueInputBuffer(0)
                        if (i < 0) break
                        val t = ex.sampleTime
                        val n = if (t >= endUs || t < 0) -1 else ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, n, t, 0)
                            ex.advance()
                            val pm = ((t - startUs) * 1000 / span).toInt().coerceIn(0, 1000)
                            if (pm != lastPm && pm % 5 == 0) { lastPm = pm; onProgress(pm) }
                        }
                        progressed = true
                    }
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
                        // Trames avant le début de la tranche (recherche au point de synchro précédent) : ignorées
                        if (info.size > 0 && info.presentationTimeUs >= startUs - 13_000 && info.presentationTimeUs < endUs) {
                            val bb = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                            bb.position(info.offset); bb.limit(info.offset + info.size)
                            if (isFloat) {
                                val fb = bb.asFloatBuffer(); val n = fb.remaining()
                                if (shorts.size < n) shorts = ShortArray(n)
                                for (q in 0 until n) shorts[q] = (fb.get().coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                                printer.push(shorts, n, channels, rate)
                            } else {
                                val sb = bb.asShortBuffer(); val n = sb.remaining()
                                if (shorts.size < n) shorts = ShortArray(n)
                                sb.get(shorts, 0, n)
                                printer.push(shorts, n, channels, rate)
                            }
                        }
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) { outputDone = true; break }
                    }
                }
            } finally {
                runCatching { codec.stop() }
                codec.release()
            }
            onProgress(1000)
            return printer.finish().hashes
        } finally {
            ex.release()
        }
    }
}

/** Découpage en tranches et recollage des empreintes (pur, testé sur JVM). */
object Slices {
    /** Une tranche par paire de cœurs (2 à 4) ; d'un seul tenant sous 2 min. */
    fun count(durationUs: Long, cores: Int): Int =
        if (durationUs < 120_000_000L) 1 else (cores / 2).coerceIn(2, 4)

    /**
     * Recolle les empreintes de tranches commençant à [startsUs] : chaque tranche est placée à l'indice qui correspond
     * à son début (bourrage neutre s'il manque quelques pas, recouvrement retiré sinon), pour que les temps restent justes.
     */
    fun join(parts: List<IntArray>, startsUs: LongArray): IntArray {
        val out = ArrayList<IntArray>()
        var size = 0
        for ((k, p) in parts.withIndex()) {
            val expected = (startsUs[k] * AudioPrint.SAMPLE_RATE / (AudioPrint.HOP * 1_000_000L)).toInt()
            var part = p
            if (size < expected) {
                val pad = expected - size
                out += IntArray(pad) { if (it % 2 == 0) FILL else FILL.inv() }
                size += pad
            } else if (size > expected) {
                part = p.copyOfRange(minOf(p.size, size - expected), p.size)
            }
            out += part
            size += part.size
        }
        val r = IntArray(size)
        var o = 0
        for (a in out) { a.copyInto(r, o); o += a.size }
        return r
    }

    private const val FILL = 0x5A5A5A5A
}
