package com.podcastmbab

import com.podcastmbab.ads.AudioMatcher
import com.podcastmbab.ads.AudioPrint
import com.podcastmbab.ads.AudioPrinter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

/** Spec 09 AC17 — empreinte du son : un passage réencodé (bruit ajouté, volume changé, décalé) est retrouvé. */
class AudioPrintTest {
    private val rate = 22050

    /** « Voix » synthétique : sinusoïdes dont les fréquences changent toutes les 80 ms, plus du bruit. */
    private fun speech(seconds: Double, seed: Int): FloatArray {
        val r = Random(seed)
        val n = (seconds * rate).toInt()
        val out = FloatArray(n)
        var f1 = 400.0; var f2 = 900.0; var f3 = 1500.0
        for (i in 0 until n) {
            if (i % (rate / 12) == 0) { f1 = 300 + r.nextDouble() * 500; f2 = 700 + r.nextDouble() * 600; f3 = 1200 + r.nextDouble() * 700 }
            val t = i.toDouble() / rate
            out[i] = (0.3 * sin(2 * PI * f1 * t) + 0.2 * sin(2 * PI * f2 * t) + 0.1 * sin(2 * PI * f3 * t) + 0.05 * (r.nextDouble() - 0.5)).toFloat()
        }
        return out
    }

    private fun print(x: FloatArray): AudioPrint {
        val p = AudioPrinter()
        val s = ShortArray(x.size) { (x[it] * 20000).toInt().toShort() }
        var i = 0
        while (i < s.size) { val n = minOf(4096, s.size - i); p.push(s.copyOfRange(i, i + n), n, 1, rate); i += n }
        return p.finish()
    }

    @Test fun reencodedPassageIsFoundInAnotherEpisode() {
        val ad = speech(40.0, 7)
        val r = Random(3)
        // Épisode 2 : la pub avec du bruit en plus, 20 % moins fort, décalée d'une fraction de pas
        val adNoisy = FloatArray(ad.size - 37) { (ad[it + 37] * 0.8f + 0.02f * (r.nextFloat() - 0.5f)) }
        val ep1 = speech(130.0, 1) + ad + speech(200.0, 2)
        val ep2 = speech(70.0, 3) + adNoisy + speech(300.0, 4)
        val a = print(ep1); val b = print(ep2)
        val found = AudioMatcher.shared(a.hashes, b.hashes, AudioPrint.framesFor(10.0))
        assertEquals(1, found.size)
        val p = found[0]
        assertTrue("début ${a.timeMs(p.aStart)}", abs(a.timeMs(p.aStart) - 130_000) < 2_000)
        assertTrue("début B ${b.timeMs(p.bStart)}", abs(b.timeMs(p.bStart) - 70_000) < 2_000)
        assertTrue("durée ${a.timeMs(p.length)}", abs(a.timeMs(p.length) - 40_000) < 3_000)
        // La bibliothèque : le motif est reconnu dans un 3e épisode
        val pattern = a.hashes.copyOfRange(p.aStart, p.aStart + p.length)
        val ep3 = print(speech(15.0, 9) + ad + speech(60.0, 10))
        val occ = AudioMatcher.findOccurrences(ep3.hashes, mapOf(5L to pattern))
        assertEquals(1, occ.size)
        assertTrue(abs(ep3.timeMs(occ[0].start) - 15_000) < 2_000)
    }

    @Test fun differentEpisodesShareNothing() {
        val a = print(speech(200.0, 11)); val b = print(speech(200.0, 12))
        assertTrue(AudioMatcher.shared(a.hashes, b.hashes, AudioPrint.framesFor(10.0)).isEmpty())
    }

    @Test fun saveAndLoad() {
        val p = print(speech(5.0, 1))
        val f = File.createTempFile("audioprint", ".pmap")
        p.save(f)
        val q = AudioPrint.load(f)!!
        assertTrue(p.hashes.contentEquals(q.hashes))
        f.delete()
    }

    /** Contrôle sur de vrais épisodes (PCM s16le stéréo 44,1 kHz), seulement si AUDIOPRINT_DIR est défini. */
    @Test fun realEpisodes() {
        val dir = System.getenv("AUDIOPRINT_DIR")
        assumeTrue(dir != null)
        fun pcm(name: String): AudioPrint {
            val p = AudioPrinter()
            File(dir, name).inputStream().buffered(1 shl 16).use { inp ->
                val bytes = ByteArray(1 shl 16)
                while (true) {
                    val n = inp.read(bytes); if (n <= 0) break
                    val sb = ByteBuffer.wrap(bytes, 0, n - n % 4).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                    val s = ShortArray(sb.remaining()); sb.get(s)
                    p.push(s, s.size, 2, 44100)
                }
            }
            return p.finish()
        }
        val a = pcm("A_12m.pcm")
        for (other in listOf("E2_12m.pcm", "E3_12m.pcm")) {
            val b = pcm(other)
            val t0 = System.currentTimeMillis()
            val found = AudioMatcher.shared(a.hashes, b.hashes, AudioPrint.framesFor(10.0))
            println("== A vs $other (${System.currentTimeMillis() - t0} ms)")
            for (p in found) println("  A ${a.timeMs(p.aStart) / 1000.0} s ↔ ${b.timeMs(p.bStart) / 1000.0} s, ${a.timeMs(p.length) / 1000.0} s")
            assertTrue(found.any { abs(a.timeMs(it.aStart) - 129_000) < 6_000 && a.timeMs(it.length) > 30_000 })
        }
    }


    /** Mesure du temps de calcul (hors décodage) sur un vrai épisode complet, si AUDIOPRINT_BENCH = chemin d'un mp3. */
    @Test fun benchmarkFullEpisode() {
        val path = System.getenv("AUDIOPRINT_BENCH")
        assumeTrue(path != null)
        val proc = ProcessBuilder("ffmpeg", "-v", "error", "-i", path, "-f", "s16le", "-ac", "2", "-ar", "44100", "-").start()
        val p = AudioPrinter()
        var pushNs = 0L
        var samples = 0L
        proc.inputStream.buffered(1 shl 17).use { inp ->
            val bytes = ByteArray(1 shl 17)
            while (true) {
                val n = inp.readNBytes(bytes, 0, bytes.size); if (n <= 0) break
                val sb = ByteBuffer.wrap(bytes, 0, n - n % 4).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                val s = ShortArray(sb.remaining()); sb.get(s)
                val t = System.nanoTime(); p.push(s, s.size, 2, 44100); pushNs += System.nanoTime() - t
                samples += s.size / 2
            }
        }
        val t = System.nanoTime(); val print = p.finish(); pushNs += System.nanoTime() - t
        println("BENCH durée audio ${samples / 44100 / 60} min, empreintes ${print.size}, calcul ${pushNs / 1_000_000} ms")
    }
}
