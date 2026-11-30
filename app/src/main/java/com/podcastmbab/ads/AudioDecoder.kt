package com.podcastmbab.ads

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteOrder

/** Décode un fichier audio (MediaCodec, au fil de l'eau) et calcule son empreinte du son. */
object AudioDecoder {
    private const val TIMEOUT_US = 10_000L

    fun print(file: File, isCancelled: () -> Boolean = { false }, onProgress: (permille: Int) -> Unit = {}): AudioPrint {
        val ex = MediaExtractor()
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
                val printer = AudioPrinter()
                var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                var isFloat = false
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var shorts = ShortArray(0)
                var floats = FloatArray(0)
                while (true) {
                    if (isCancelled()) throw java.util.concurrent.CancellationException("Annulé")
                    if (!inputDone) {
                        val i = codec.dequeueInputBuffer(TIMEOUT_US)
                        if (i >= 0) {
                            val buf = codec.getInputBuffer(i)!!
                            val n = ex.readSampleData(buf, 0)
                            if (n < 0) {
                                codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                                if (durationUs > 0) {
                                    val pm = (ex.sampleTime * 1000 / durationUs).toInt().coerceIn(0, 1000)
                                    if (pm != lastPermille) { lastPermille = pm; onProgress(pm) }
                                }
                                ex.advance()
                            }
                        }
                    }
                    val o = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                    when {
                        o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val of = codec.outputFormat
                            channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            isFloat = of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                                of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                        }
                        o >= 0 -> {
                            if (info.size > 0) {
                                val bb = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                                bb.position(info.offset); bb.limit(info.offset + info.size)
                                if (isFloat) {
                                    val fb = bb.asFloatBuffer(); val n = fb.remaining()
                                    if (floats.size < n) floats = FloatArray(n)
                                    fb.get(floats, 0, n)
                                    printer.pushFloat(floats, n, channels, rate)
                                } else {
                                    val sb = bb.asShortBuffer(); val n = sb.remaining()
                                    if (shorts.size < n) shorts = ShortArray(n)
                                    sb.get(shorts, 0, n)
                                    printer.push(shorts, n, channels, rate)
                                }
                            }
                            codec.releaseOutputBuffer(o, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                        }
                    }
                }
                return printer.finish()
            } finally {
                runCatching { codec.stop() }
                codec.release()
            }
        } finally {
            ex.release()
        }
    }
}
