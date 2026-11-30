package com.podcastmbab.ads

/**
 * Spec 09 — alignement de suites d'empreintes de trames.
 * - [align] : deux versions du MÊME épisode → blocs communs dans l'ordre → zones présentes d'un seul côté (pubs).
 * - [sharedBlocks] : deux épisodes DIFFÉRENTS → blocs identiques (pubs répétées, génériques).
 * - [findOccurrences] : bibliothèque d'empreintes → occurrences dans un épisode.
 * Porté de l'outil Python validé sur 6 podcasts (30/11/2026).
 */
object FrameAligner {
    const val K = 8

    /** Bloc commun : [aStart, aEnd) dans A correspond à [bStart, bEnd) dans B (indices de trames). */
    data class Block(val aStart: Int, val aEnd: Int, val bStart: Int, val bEnd: Int) {
        val length get() = aEnd - aStart
    }

    /** Zone présente dans une seule des versions (ou différente) : [aStart, aEnd) / [bStart, bEnd). */
    data class Zone(val aStart: Int, val aEnd: Int, val bStart: Int, val bEnd: Int) {
        val aLength get() = aEnd - aStart
        val bLength get() = bEnd - bStart
    }

    /** Empreinte d'un k-gramme de trames. */
    fun gram(h: LongArray, i: Int, k: Int = K): Long {
        var x = 1469598103934665603L
        for (j in i until i + k) x = (x xor h[j]) * 1099511628211L
        return x
    }

    private fun gramIndex(h: LongArray, k: Int): HashMap<Long, IntArray> {
        val tmp = HashMap<Long, MutableList<Int>>(h.size * 2)
        for (j in 0..h.size - k) tmp.getOrPut(gram(h, j, k)) { ArrayList(1) }.add(j)
        val out = HashMap<Long, IntArray>(tmp.size * 2)
        for ((g, l) in tmp) out[g] = l.toIntArray()
        return out
    }

    /**
     * Blocs communs à deux versions d'un même épisode, dans l'ordre (chaîne croissante de poids maximal).
     * Les k-grammes trop fréquents (> 4 occurrences : silence, tonalité) sont ignorés.
     */
    fun align(a: LongArray, b: LongArray, minRun: Int, k: Int = K): List<Block> {
        if (a.size < k || b.size < k) return emptyList()
        val idx = gramIndex(b, k)
        val runs = HashMap<Int, MutableList<Int>>() // diagonale (j - i) -> positions i
        for (i in 0..a.size - k) {
            val js = idx[gram(a, i, k)] ?: continue
            if (js.size > 4) continue
            for (j in js) runs.getOrPut(j - i) { ArrayList() }.add(i)
        }
        val blocks = ArrayList<Block>()
        for ((diag, iss) in runs) {
            iss.sort()
            var start = iss[0]
            var prev = iss[0]
            fun flush() {
                val a0 = start
                val a1 = prev + k
                if (a1 - a0 >= minRun) blocks += Block(a0, a1, a0 + diag, a1 + diag)
            }
            for (t in 1 until iss.size) {
                val i = iss[t]
                if (i <= prev + 2) { prev = i; continue }
                flush()
                start = i; prev = i
            }
            flush()
        }
        if (blocks.isEmpty()) return emptyList()
        blocks.sortWith(compareBy({ it.aStart }, { it.bStart }))
        val n = blocks.size
        val best = IntArray(n) { blocks[it].length }
        val prevIdx = IntArray(n) { -1 }
        for (i in 0 until n) for (j in 0 until i) {
            if (blocks[j].aEnd <= blocks[i].aStart + k && blocks[j].bEnd <= blocks[i].bStart + k) {
                val w = best[j] + blocks[i].length
                if (w > best[i]) { best[i] = w; prevIdx[i] = j }
            }
        }
        var i = (0 until n).maxBy { best[it] }
        val chain = ArrayList<Block>()
        while (i >= 0) { chain += blocks[i]; i = prevIdx[i] }
        chain.reverse()
        return chain
    }

    /** Zones non appariées entre blocs consécutifs (y compris avant le premier et après le dernier). */
    fun diffZones(blocks: List<Block>, lenA: Int, lenB: Int): List<Zone> {
        val zones = ArrayList<Zone>()
        var pa = 0
        var pb = 0
        for (blk in blocks + Block(lenA, lenA, lenB, lenB)) {
            if (blk.aStart > pa || blk.bStart > pb) zones += Zone(pa, maxOf(pa, blk.aStart), pb, maxOf(pb, blk.bStart))
            pa = maxOf(pa, blk.aEnd)
            pb = maxOf(pb, blk.bEnd)
        }
        return zones
    }

    /**
     * Zones de pub d'une comparaison : on ignore les artefacts de jonction (zones de moins de [minFrames]
     * des deux côtés, observées sur Megaphone) — spec 09 AC5.
     */
    fun adZones(zones: List<Zone>, minFrames: Int): List<Zone> =
        zones.filter { maxOf(it.aLength, it.bLength) >= minFrames }

    /** Bloc identique entre deux épisodes différents : a[aStart, aStart+length) == b[bStart, bStart+length). */
    data class Shared(val aStart: Int, val bStart: Int, val length: Int)

    /** Tous les blocs identiques d'au moins [minFrames] trames entre deux épisodes (sans contrainte d'ordre). */
    fun sharedBlocks(a: LongArray, b: LongArray, minFrames: Int, k: Int = K): List<Shared> {
        if (a.size < k || b.size < k) return emptyList()
        val idx = gramIndex(b, k)
        val out = ArrayList<Shared>()
        var i = 0
        while (i <= a.size - k) {
            val js = idx[gram(a, i, k)]
            if (js != null && js.size <= 4) {
                val j = js[0]
                var n = k
                while (i + n < a.size && j + n < b.size && a[i + n] == b[j + n]) n++
                if (n >= minFrames) out += Shared(i, j, n)
                i += n
            } else i++
        }
        return out
    }

    /** Occurrence d'un motif (empreinte de bibliothèque) dans un épisode. */
    data class Occurrence(val patternId: Long, val start: Int, val length: Int)

    /**
     * Recherche de motifs de bibliothèque dans un épisode : un motif est reconnu si au moins [minCoverage]
     * de ses trames sont retrouvées à la suite, au même décalage.
     */
    fun findOccurrences(episode: LongArray, patterns: Map<Long, LongArray>, minCoverage: Double = 0.8, k: Int = K): List<Occurrence> {
        if (episode.size < k) return emptyList()
        // index des k-grammes de tous les motifs : gram -> (id, offset)
        val index = HashMap<Long, MutableList<Pair<Long, Int>>>()
        for ((id, p) in patterns) {
            if (p.size < k) continue
            var o = 0
            while (o <= p.size - k) { index.getOrPut(gram(p, o, k)) { ArrayList(1) }.add(id to o); o += k }
        }
        val found = ArrayList<Occurrence>()
        val done = HashSet<Pair<Long, Int>>()
        for (i in 0..episode.size - k) {
            val hits = index[gram(episode, i, k)] ?: continue
            for ((id, off) in hits) {
                val start = i - off
                if (start < 0 || !done.add(id to start)) continue
                val p = patterns.getValue(id)
                var match = 0
                for (t in p.indices) if (start + t < episode.size && episode[start + t] == p[t]) match++
                if (match >= p.size * minCoverage) found += Occurrence(id, start, minOf(p.size, episode.size - start))
            }
        }
        return found.sortedBy { it.start }
    }
}
