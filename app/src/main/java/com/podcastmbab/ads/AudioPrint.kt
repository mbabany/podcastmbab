package com.podcastmbab.ads

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.ceil

/**
 * Spec 09 — empreinte du son (v0.7) : reconnaît un passage même réencodé (pub enregistrée intégrée à l'épisode,
 * ex. Zach Lowe Show 2:10, 42 s, présente dans 3 épisodes mais jamais identique à l'octet).
 *
 * Méthode Haitsma-Kalker : son mono rééchantillonné à [SAMPLE_RATE] Hz, fenêtres de [WIN] échantillons tous les
 * [HOP] (≈ 46 ms), énergie de 33 bandes logarithmiques entre 300 et 2000 Hz ; un mot de 32 bits par pas
 * (signe de la variation d'énergie entre bandes voisines d'un pas à l'autre).
 */
class AudioPrint(val hashes: IntArray) {
    val size get() = hashes.size

    fun timeMs(index: Int): Long = index.toLong() * HOP * 1000 / SAMPLE_RATE
    fun indexAt(ms: Long): Int = (ms * SAMPLE_RATE / (HOP * 1000L)).toInt().coerceIn(0, size)

    fun save(f: File) {
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        DataOutputStream(tmp.outputStream().buffered()).use { out ->
            out.writeInt(MAGIC); out.writeInt(HOP_US); out.writeInt(hashes.size)
            for (h in hashes) out.writeInt(h)
        }
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    companion object {
        const val SAMPLE_RATE = 5512
        const val WIN = 1024
        const val HOP = 256
        /** Durée d'un pas en µs (sert aussi de frameDurationUs pour les empreintes « son » de la bibliothèque). */
        const val HOP_US = (HOP * 1_000_000L / SAMPLE_RATE).toInt()
        private const val MAGIC = 0x504D4150 // "PMAP"

        fun load(f: File): AudioPrint? = runCatching {
            if (!f.exists()) return null
            DataInputStream(f.inputStream().buffered()).use { inp ->
                if (inp.readInt() != MAGIC) return null
                inp.readInt()
                val n = inp.readInt()
                AudioPrint(IntArray(n) { inp.readInt() })
            }
        }.getOrNull()

        fun framesFor(seconds: Double) = ceil(seconds * SAMPLE_RATE / HOP).toInt()
    }
}

/**
 * Calcule l'empreinte au fil de l'eau (aucun fichier PCM complet en mémoire) : on lui pousse des échantillons
 * 16 bits entrelacés, à n'importe quelle fréquence et nombre de canaux.
 */
class AudioPrinter(private val reference: Boolean = false) {
    private val out = IntArrayBuilder()
    // Rééchantillonnage par moyenne (filtre passe-bas grossier, suffisant sous 2 kHz)
    private var ratio = 0.0
    private var accI = 0L
    private var accN = 0
    private var phase = 0.0
    // Fenêtre glissante
    private val buf = FloatArray(AudioPrint.WIN)
    private var filled = 0
    private var sinceHop = 0
    private var prevBands: DoubleArray? = null
    private var spareBands = DoubleArray(BANDS)
    private val re = DoubleArray(AudioPrint.WIN)
    private val im = DoubleArray(AudioPrint.WIN)
    private val power = DoubleArray(AudioPrint.WIN / 2 + 1)
    private var lastRate = 0

    fun push(samples: ShortArray, count: Int, channels: Int, sampleRate: Int) {
        if (sampleRate != lastRate) { lastRate = sampleRate; ratio = sampleRate.toDouble() / AudioPrint.SAMPLE_RATE }
        val ch = channels
        var i = 0
        while (i + ch <= count) {
            var m = samples[i].toInt()
            if (ch == 2) m += samples[i + 1] else for (c in 1 until ch) m += samples[i + c]
            accI += m
            accN++
            phase += 1.0
            if (phase >= ratio) {
                phase -= ratio
                pushResampled(accI.toFloat() / (accN * ch))
                accI = 0L; accN = 0
            }
            i += ch
        }
    }

    fun pushFloat(samples: FloatArray, count: Int, channels: Int, sampleRate: Int) {
        val s = ShortArray(count) { (samples[it].coerceIn(-1f, 1f) * 32767f).toInt().toShort() }
        push(s, count, channels, sampleRate)
    }

    private fun pushResampled(v: Float) {
        if (filled < AudioPrint.WIN) {
            buf[filled++] = v
            if (filled == AudioPrint.WIN) frame()
            return
        }
        // décale d'un échantillon via un tampon circulaire simplifié : on accumule HOP échantillons puis on décale
        pending[sinceHop++] = v
        if (sinceHop == AudioPrint.HOP) {
            System.arraycopy(buf, AudioPrint.HOP, buf, 0, AudioPrint.WIN - AudioPrint.HOP)
            System.arraycopy(pending, 0, buf, AudioPrint.WIN - AudioPrint.HOP, AudioPrint.HOP)
            sinceHop = 0
            frame()
        }
    }
    private val pending = FloatArray(AudioPrint.HOP)

    private fun frame() {
        if (reference) {
            for (k in 0 until AudioPrint.WIN) { re[k] = buf[k] * HANN[k]; im[k] = 0.0 }
            fft(re, im, REV, COS, SIN)
            for (k in K_LO until K_HI) power[k] = re[k] * re[k] + im[k] * im[k]
        } else realPower()
        val bands = spareBands
        for (b in 0 until BANDS) {
            var e = 0.0
            for (k in BAND_LO[b] until BAND_HI[b]) e += power[k]
            bands[b] = e
        }
        prevBands?.let { p ->
            var w = 0
            for (b in 0 until 32) {
                val d = (bands[b] - bands[b + 1]) - (p[b] - p[b + 1])
                if (d > 0) w = w or (1 shl b)
            }
            out.add(w)
        }
        spareBands = prevBands ?: DoubleArray(BANDS)
        prevBands = bands
    }

    /**
     * v0.7.6 : spectre d'un signal réel de N points via une FFT complexe de N/2 points (deux fois moins de calcul),
     * seulement sur les fréquences utiles (300 à 2000 Hz).
     */
    private fun realPower() {
        val h = AudioPrint.WIN / 2
        for (m in 0 until h) {
            re[m] = buf[2 * m] * HANN[2 * m]
            im[m] = buf[2 * m + 1] * HANN[2 * m + 1]
        }
        fft(re, im, REV_H, COS_H, SIN_H)
        for (k in K_LO until K_HI) {
            val a = k % h; val b = (h - k) % h
            val zr = re[a]; val zi = im[a]
            val cr = re[b]; val ci = -im[b]          // conj(Z[N/2 - k])
            val er = (zr + cr) / 2; val ei = (zi + ci) / 2
            val dr = zr - cr; val di = zi - ci
            val or = di / 2; val oi = -dr / 2         // (Zk - Zc) / 2i
            val wr = COS[k]; val wi = SIN[k]          // e^(-2iπk/N)
            val xr = er + or * wr - oi * wi
            val xi = ei + or * wi + oi * wr
            power[k] = xr * xr + xi * xi
        }
    }

    fun finish(): AudioPrint = AudioPrint(out.toArray())

    companion object {
        private const val BANDS = 33
        private val HANN = DoubleArray(AudioPrint.WIN) { 0.5 - 0.5 * cos(2 * PI * it / (AudioPrint.WIN - 1)) }
        private val EDGES = DoubleArray(BANDS + 1) { exp(ln(300.0) + (ln(2000.0) - ln(300.0)) * it / BANDS) }
        private fun bin(f: Double) = ceil(f * AudioPrint.WIN / AudioPrint.SAMPLE_RATE).toInt()
        private val BAND_LO = IntArray(BANDS) { bin(EDGES[it]) }
        private val BAND_HI = IntArray(BANDS) { maxOf(bin(EDGES[it + 1]), bin(EDGES[it]) + 1) }
        private val K_LO = BAND_LO.min()
        private val K_HI = BAND_HI.max()
        private fun rev(n: Int) = IntArray(n).also { r ->
            val bits = Integer.numberOfTrailingZeros(n)
            for (i in r.indices) r[i] = Integer.reverse(i) ushr (32 - bits)
        }
        private val REV = rev(AudioPrint.WIN)
        private val COS = DoubleArray(AudioPrint.WIN / 2) { cos(-2 * PI * it / AudioPrint.WIN) }
        private val SIN = DoubleArray(AudioPrint.WIN / 2) { sin(-2 * PI * it / AudioPrint.WIN) }
        private val REV_H = rev(AudioPrint.WIN / 2)
        private val COS_H = DoubleArray(AudioPrint.WIN / 4) { cos(-2 * PI * it / (AudioPrint.WIN / 2)) }
        private val SIN_H = DoubleArray(AudioPrint.WIN / 4) { sin(-2 * PI * it / (AudioPrint.WIN / 2)) }

        /** FFT complexe radix-2 en place sur les [rev].size premiers points. */
        private fun fft(re: DoubleArray, im: DoubleArray, REV: IntArray, COS: DoubleArray, SIN: DoubleArray) {
            val n = REV.size
            for (i in 0 until n) {
                val j = REV[i]
                if (j > i) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
            }
            var len = 2
            while (len <= n) {
                val half = len / 2
                val step = n / len
                var i = 0
                while (i < n) {
                    for (k in 0 until half) {
                        val wr = COS[k * step]; val wi = SIN[k * step]
                        val a = i + k; val b = a + half
                        val xr = re[b] * wr - im[b] * wi
                        val xi = re[b] * wi + im[b] * wr
                        re[b] = re[a] - xr; im[b] = im[a] - xi
                        re[a] += xr; im[a] += xi
                    }
                    i += len
                }
                len *= 2
            }
        }
    }
}

private class IntArrayBuilder {
    private var a = IntArray(4096)
    private var n = 0
    fun add(v: Int) { if (n == a.size) a = a.copyOf(n * 2); a[n++] = v }
    fun toArray() = a.copyOf(n)
}

/**
 * Recherche de passages semblables entre deux empreintes du son (tolère ~25 % de bits différents) :
 * votes par décalage à partir de demi-mots de 16 bits identiques, puis vérification du taux d'erreur
 * sur des fenêtres de ~3 s le long des décalages candidats.
 */
object AudioMatcher {
    data class Passage(val aStart: Int, val bStart: Int, val length: Int)

    const val MAX_BER = 0.30
    private const val WIN = 64          // ~3 s
    private const val EDGE = 16         // ~0,75 s
    private const val GAP = 110         // ~5 s : deux morceaux d'un même passage sont recollés
    private const val MAX_BUCKET = 64   // demi-mots trop fréquents ignorés
    private const val MAX_CANDIDATES = 300

    /** Index de [b] (réutilisable pour plusieurs recherches). */
    class Index(val b: IntArray) {
        val start = Array(2) { IntArray(65537) }
        val pos = Array(2) { IntArray(b.size) }
        init {
            for (h in 0..1) {
                val st = start[h]
                for (v in b) st[key(v, h) + 1]++
                for (k in 1..65536) st[k] += st[k - 1]
                val fill = st.copyOf()
                for (j in b.indices) pos[h][fill[key(b[j], h)]++] = j
            }
        }
        companion object { fun key(v: Int, h: Int) = if (h == 0) v and 0xFFFF else v ushr 16 }
    }

    fun shared(a: IntArray, b: IntArray, minLen: Int): List<Passage> = shared(a, Index(b), minLen)

    fun shared(a: IntArray, idx: Index, minLen: Int): List<Passage> {
        val b = idx.b
        if (a.size < WIN || b.size < WIN) return emptyList()
        val off = a.size
        val votes = IntArray(a.size + b.size + 1)
        var total = 0L
        for (i in a.indices) for (h in 0..1) {
            val k = Index.key(a[i], h)
            val s = idx.start[h][k]; val e = idx.start[h][k + 1]
            if (e - s > MAX_BUCKET) continue
            for (p in s until e) { votes[idx.pos[h][p] - i + off]++; total++ }
        }
        val mean = total.toDouble() / votes.size
        val threshold = maxOf(6.0, mean * 3 + 6 * sqrt(mean * 3)).toInt()
        // Candidats : maxima locaux (sur 3 décalages voisins) au-dessus du seuil
        val cands = ArrayList<Pair<Int, Int>>()
        for (d in 1 until votes.size - 1) {
            val v = votes[d - 1] + votes[d] + votes[d + 1]
            if (v >= threshold && votes[d] >= votes[d - 1] && votes[d] > votes[d + 1] && votes[d] > 0) cands += d to v
        }
        cands.sortByDescending { it.second }
        val found = ArrayList<Passage>()
        for ((d, _) in cands.take(MAX_CANDIDATES)) {
            for (dd in d - 1..d + 1) found += verify(a, b, dd - off, WIN)
        }
        // Morceaux courts gardés jusqu'au recollage, puis filtrés à la longueur demandée
        return dedupe(found).filter { it.length >= minLen }
    }

    /** Passages où le taux d'erreur sur ~3 s reste sous [MAX_BER], le long du décalage o (j = i + o). */
    private fun verify(a: IntArray, b: IntArray, o: Int, minLen: Int): List<Passage> {
        val i0 = maxOf(0, -o); val i1 = minOf(a.size, b.size - o)
        if (i1 - i0 < WIN) return emptyList()
        val n = i1 - i0
        val err = IntArray(n) { Integer.bitCount(a[i0 + it] xor b[i0 + it + o]) }
        val limit = (MAX_BER * 32 * WIN).toInt()
        val res = ArrayList<Passage>()
        var sum = 0
        for (k in 0 until WIN) sum += err[k]
        var runStart = -1
        for (w in 0..n - WIN) {
            if (w > 0) sum += err[w + WIN - 1] - err[w - 1]
            val good = sum <= limit
            if (good && runStart < 0) runStart = w
            if ((!good || w == n - WIN) && runStart >= 0) {
                var st = runStart
                var end = if (good) w + WIN else w - 1 + WIN
                // Affinage des bords sur ~0,75 s : une fenêtre de 3 s reste « bonne » en débordant un peu
                val lim = (MAX_BER * 32 * EDGE).toInt()
                fun errAt(x: Int): Int { var e = 0; for (k in x until minOf(n, x + EDGE)) e += err[k]; return e }
                while (st + EDGE < end && errAt(st) > lim) st++
                while (end - EDGE > st && errAt(end - EDGE) > lim) end--
                val len = end - st
                if (len >= minLen) res += Passage(i0 + st, i0 + st + o, len)
                runStart = -1
            }
        }
        return res
    }

    private fun dedupe(ps: List<Passage>): List<Passage> {
        // Recolle les morceaux d'un même passage (même décalage à ±2 pas, écart < ~5 s)
        val merged = ArrayList<Passage>()
        for (p in ps.sortedBy { it.aStart }) {
            val i = merged.indexOfFirst { m ->
                abs((m.bStart - m.aStart) - (p.bStart - p.aStart)) <= 2 && p.aStart <= m.aStart + m.length + GAP && p.aStart >= m.aStart
            }
            if (i >= 0) {
                val m = merged[i]
                merged[i] = m.copy(length = maxOf(m.aStart + m.length, p.aStart + p.length) - m.aStart)
            } else merged += p
        }
        val kept = ArrayList<Passage>()
        for (p in merged.sortedByDescending { it.length }) {
            val overlaps = kept.any { k ->
                val ov = minOf(k.aStart + k.length, p.aStart + p.length) - maxOf(k.aStart, p.aStart)
                ov > p.length / 2
            }
            if (!overlaps) kept += p
        }
        return kept.sortedBy { it.aStart }
    }

    data class Occurrence(val patternId: Long, val start: Int, val length: Int)

    /** Où les motifs de la bibliothèque apparaissent dans l'épisode (au moins 60 % du motif retrouvé). */
    fun findOccurrences(episode: IntArray, patterns: Map<Long, IntArray>): List<Occurrence> {
        if (patterns.isEmpty() || episode.size < WIN) return emptyList()
        val idx = Index(episode)
        val res = ArrayList<Occurrence>()
        for ((id, p) in patterns) {
            if (p.size < WIN) continue
            val minLen = (p.size * 0.6).toInt().coerceAtLeast(WIN)
            for (m in shared(p, idx, minLen)) {
                val start = (m.bStart - m.aStart).coerceAtLeast(0)
                val end = (start + p.size).coerceAtMost(episode.size)
                res += Occurrence(id, start, end - start)
            }
        }
        // Une seule occurrence par position (le motif le plus long gagne)
        val kept = ArrayList<Occurrence>()
        for (o in res.sortedByDescending { it.length }) {
            if (kept.none { k -> minOf(k.start + k.length, o.start + o.length) - maxOf(k.start, o.start) > o.length / 2 }) kept += o
        }
        return kept.sortedBy { it.start }
    }
}
