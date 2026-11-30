package com.podcastmbab.ads

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream

/**
 * Spec 09 — empreinte d'un fichier MP3 : une valeur de 64 bits par trame audio (contenu hors en-tête).
 * Les hébergeurs (Simplecast, Megaphone, Art19…) collent les pubs sans réencoder l'émission : les trames
 * du contenu sont identiques à l'octet entre deux versions, d'où une comparaison exacte et très rapide.
 */
class Mp3Frames(
    /** Empreinte de chaque trame. */
    val hashes: LongArray,
    /** Position (octets) de chaque trame dans le fichier, pour extraire des extraits. */
    val offsets: LongArray,
    /** Durée d'une trame en µs (1152 échantillons à 44,1 kHz ≈ 26 122 µs). */
    val frameDurationUs: Int,
) {
    val size get() = hashes.size
    fun timeMs(frameIndex: Int): Long = frameIndex.toLong() * frameDurationUs / 1000
    fun frameAt(ms: Long): Int = (ms * 1000 / frameDurationUs).toInt().coerceIn(0, size)

    /** Fichier compact des empreintes (gardé même après suppression de l'audio). */
    fun save(file: File) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        DataOutputStream(tmp.outputStream().buffered()).use { out ->
            out.writeInt(MAGIC)
            out.writeInt(frameDurationUs)
            out.writeInt(hashes.size)
            for (h in hashes) out.writeLong(h)
        }
        tmp.renameTo(file)
    }

    companion object {
        private const val MAGIC = 0x504D4246 // « PMBF »

        /** Charge des empreintes sauvegardées (sans offsets : extraits impossibles depuis ce fichier). */
        fun load(file: File): Mp3Frames? = runCatching {
            DataInputStream(file.inputStream().buffered()).use { inp ->
                if (inp.readInt() != MAGIC) return null
                val dur = inp.readInt()
                val n = inp.readInt()
                val h = LongArray(n) { inp.readLong() }
                Mp3Frames(h, LongArray(0), dur)
            }
        }.getOrNull()

        fun parse(file: File): Mp3Frames = file.inputStream().use { parse(it) }

        private val BITRATES_V1 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0)
        private val BITRATES_V2 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0)

        private fun sampleRate(version: Int, idx: Int): Int = when (version) {
            3 -> intArrayOf(44100, 48000, 32000)[idx]
            2 -> intArrayOf(22050, 24000, 16000)[idx]
            else -> intArrayOf(11025, 12000, 8000)[idx]
        }

        /** Découpe en trames MPEG Layer III (MPEG1/2/2.5), saute les tags ID3v2 et resynchronise sur les octets parasites. */
        fun parse(input: InputStream): Mp3Frames {
            val inp = Peekable(BufferedInputStream(input, 1 shl 16))
            val hashes = LongArrayBuilder()
            val offsets = LongArrayBuilder()
            var frameDurUs = 0
            val header = ByteArray(10)
            val body = ByteArray(4096)
            while (true) {
                if (!inp.peek(header, 4)) break
                // Tag ID3v2 (en tête ou intercalé)
                if (header[0] == 'I'.code.toByte() && header[1] == 'D'.code.toByte() && header[2] == '3'.code.toByte()) {
                    if (!inp.peek(header, 10)) break
                    val size = ((header[6].toInt() and 0x7F) shl 21) or ((header[7].toInt() and 0x7F) shl 14) or
                        ((header[8].toInt() and 0x7F) shl 7) or (header[9].toInt() and 0x7F)
                    inp.skip(10L + size)
                    continue
                }
                val b0 = header[0].toInt() and 0xFF
                val b1 = header[1].toInt() and 0xFF
                val b2 = header[2].toInt() and 0xFF
                if (b0 != 0xFF || (b1 and 0xE0) != 0xE0) { inp.skip(1); continue }
                val version = (b1 shr 3) and 3   // 3 = MPEG1, 2 = MPEG2, 0 = MPEG2.5
                val layer = (b1 shr 1) and 3     // 1 = Layer III
                val brIdx = (b2 shr 4) and 0xF
                val srIdx = (b2 shr 2) and 3
                val pad = (b2 shr 1) and 1
                if (version == 1 || layer != 1 || brIdx == 0 || brIdx == 15 || srIdx == 3) { inp.skip(1); continue }
                val bitrate = (if (version == 3) BITRATES_V1 else BITRATES_V2)[brIdx] * 1000
                val sr = sampleRate(version, srIdx)
                val spf = if (version == 3) 1152 else 576
                val length = (spf / 8) * bitrate / sr + pad
                if (length < 24) { inp.skip(1); continue }
                val offset = inp.position
                inp.skip(4)
                val payload = length - 4
                val buf = if (payload <= body.size) body else ByteArray(payload)
                if (!inp.readFully(buf, payload)) break
                hashes.add(fnv1a64(buf, payload))
                offsets.add(offset)
                if (frameDurUs == 0) frameDurUs = (spf * 1_000_000L / sr).toInt()
            }
            return Mp3Frames(hashes.toArray(), offsets.toArray(), if (frameDurUs == 0) 26122 else frameDurUs)
        }

        /** FNV-1a 64 bits : rapide, suffisant pour distinguer des trames (pas de besoin cryptographique). */
        fun fnv1a64(b: ByteArray, len: Int): Long {
            var h = -0x340d631b7bdddcdbL
            for (i in 0 until len) {
                h = h xor (b[i].toLong() and 0xFF)
                h *= 0x100000001b3L
            }
            return h
        }
    }
}

/** Flux avec lecture anticipée et position absolue. */
private class Peekable(private val inp: BufferedInputStream) {
    var position = 0L
        private set

    fun peek(dst: ByteArray, n: Int): Boolean {
        inp.mark(n)
        var read = 0
        while (read < n) {
            val r = inp.read(dst, read, n - read)
            if (r < 0) { inp.reset(); return false }
            read += r
        }
        inp.reset()
        return true
    }

    fun skip(n: Long) {
        var left = n
        while (left > 0) {
            val s = inp.skip(left)
            if (s <= 0) { if (inp.read() < 0) break; left--; position++ } else { left -= s; position += s }
        }
    }

    fun readFully(dst: ByteArray, n: Int): Boolean = try {
        var read = 0
        while (read < n) {
            val r = inp.read(dst, read, n - read)
            if (r < 0) throw EOFException()
            read += r
        }
        position += n
        true
    } catch (_: EOFException) { false }
}

internal class LongArrayBuilder {
    private var a = LongArray(1 shl 14)
    var size = 0
        private set
    fun add(v: Long) {
        if (size == a.size) a = a.copyOf(a.size * 2)
        a[size++] = v
    }
    fun toArray(): LongArray = a.copyOf(size)
}
