package com.podcastmbab.data.remote

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Chapitre indépendant de la source (spec 06). */
data class ParsedChapter(
    val startMs: Long,
    val endMs: Long? = null,
    val title: String,
    val imageUrl: String? = null,
    val url: String? = null,
)

object ChapterUtils {
    // Attention : Android (ICU) refuse le drapeau regex Java « U » (classes Unicode) ; d'où des délimiteurs explicites \p{L}/\p{N}
    // au lieu de \b, pour que « publicité » ou « sponsorisé » se terminent bien sur une lettre accentuée.
    private val AD_REGEX = Regex(
        """(?i)(?<![\p{L}\p{N}])(ad|ads|sponsors?|sponsored|sponsoris[ée]e?s?|pubs?|publicit[ée]s?|partenaires?)(?![\p{L}\p{N}])"""
    )

    /** Spec 06 AC8. */
    fun isAdTitle(title: String): Boolean = AD_REGEX.containsMatchIn(title)

    /** Trie, déduplique et complète les fins manquantes (début du suivant, ou la durée pour le dernier). */
    fun normalize(chapters: List<ParsedChapter>, durationMs: Long): List<ParsedChapter> {
        val sorted = chapters.sortedBy { it.startMs }.distinctBy { it.startMs }
        return sorted.mapIndexed { i, c ->
            val nextStart = sorted.getOrNull(i + 1)?.startMs
            val end = c.endMs?.takeIf { it > c.startMs && (nextStart == null || it <= nextStart) }
                ?: nextStart
                ?: durationMs.takeIf { it > c.startMs }
                ?: c.startMs
            c.copy(endMs = end)
        }
    }

    /** Index du chapitre contenant [positionMs], ou -1. */
    fun indexAt(starts: List<Long>, positionMs: Long): Int {
        var idx = -1
        for ((i, s) in starts.withIndex()) if (positionMs >= s) idx = i else break
        return idx
    }

    /** Spec 06 AC6 : si on est à plus de 3 s dans le chapitre, « précédent » revient à son début. */
    fun previousTarget(starts: List<Long>, positionMs: Long, thresholdMs: Long = 3000): Long? {
        val i = indexAt(starts, positionMs)
        if (i < 0) return null
        return if (positionMs - starts[i] > thresholdMs || i == 0) starts[i] else starts[i - 1]
    }

    fun nextTarget(starts: List<Long>, positionMs: Long): Long? = starts.firstOrNull { it > positionMs + 500 }
}

/** Format JSON Podcasting 2.0 : https://github.com/Podcastindex-org/podcast-namespace/blob/main/chapters/jsonChapters.md */
object ChapterJsonParser {
    @Serializable
    private data class Root(val chapters: List<Item> = emptyList())

    @Serializable
    private data class Item(
        val startTime: Double = 0.0,
        val endTime: Double? = null,
        val title: String? = null,
        val img: String? = null,
        val url: String? = null,
        val toc: Boolean? = null,
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(body: String): List<ParsedChapter> =
        json.decodeFromString<Root>(body).chapters
            .filter { it.toc != false }
            .mapIndexed { i, c ->
                ParsedChapter(
                    startMs = (c.startTime * 1000).toLong(),
                    endMs = c.endTime?.let { (it * 1000).toLong() },
                    title = c.title?.trim().takeUnless { it.isNullOrEmpty() } ?: "Chapitre ${i + 1}",
                    imageUrl = c.img,
                    url = c.url,
                )
            }
}

/** Timestamps écrits dans la description (spec 06 source 3 + liens cliquables). */
object DescriptionTimestamps {
    val TIMESTAMP = Regex("""(?<![\d:])(?:(\d{1,2}):)?(\d{1,2}):(\d{2})(?![\d:])""")
    private val TAG = Regex("<[^>]*>")
    private val BR = Regex("(?i)<br\\s*/?>|</p>|</li>|</div>|<p[^>]*>|<li[^>]*>")
    private val SEPARATORS = "-–—:|)]}.•·>".toSet()

    fun toMs(m: MatchResult): Long {
        val h = m.groupValues[1].toLongOrNull() ?: 0
        val min = m.groupValues[2].toLong()
        val s = m.groupValues[3].toLong()
        return ((h * 60 + min) * 60 + s) * 1000
    }

    /** HTML → texte brut ligne par ligne. */
    fun htmlToLines(html: String): List<String> =
        html.replace(BR, "\n").replace(TAG, "")
            .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&#39;", "'").replace("&quot;", "\"")
            .lines()

    /**
     * Extrait les chapitres implicites. Retenus seulement si ≥ 2 timestamps, strictement croissants
     * et inférieurs à la durée (si connue).
     */
    fun extractChapters(description: String, durationMs: Long): List<ParsedChapter> {
        val result = mutableListOf<ParsedChapter>()
        for (line in htmlToLines(description)) {
            val m = TIMESTAMP.find(line) ?: continue
            val ms = toMs(m)
            val after = line.substring(m.range.last + 1).trimStart { it.isWhitespace() || it in SEPARATORS }.trim()
            val before = line.substring(0, m.range.first).trim { it.isWhitespace() || it in SEPARATORS || it == '(' || it == '[' }
            val title = after.ifEmpty { before }
            result += ParsedChapter(startMs = ms, title = title.ifEmpty { "Chapitre ${result.size + 1}" })
        }
        if (result.size < 2) return emptyList()
        if (result.zipWithNext().any { (a, b) -> b.startMs <= a.startMs }) return emptyList()
        if (durationMs > 0 && result.any { it.startMs >= durationMs }) return emptyList()
        return result
    }

    /**
     * Transforme chaque timestamp du HTML (hors balises et hors liens existants) en lien `podcastmbab-t:<ms>`.
     * Le texte brut (sans balises) voit ses retours à la ligne convertis en <br>.
     */
    fun linkify(description: String): String {
        val html = if (!description.contains('<')) description.replace("\n", "<br>") else description
        val tokens = Regex("<[^>]*>|[^<]+").findAll(html)
        val sb = StringBuilder()
        var inLink = false
        for (t in tokens) {
            val v = t.value
            if (v.startsWith("<")) {
                val lower = v.lowercase()
                if (lower.startsWith("<a ") || lower == "<a>") inLink = true
                if (lower.startsWith("</a")) inLink = false
                sb.append(v)
            } else if (inLink) {
                sb.append(v)
            } else {
                sb.append(TIMESTAMP.replace(v) { m -> "<a href=\"$SCHEME${toMs(m)}\">${m.value}</a>" })
            }
        }
        return sb.toString()
    }

    const val SCHEME = "podcastmbab-t:"

    fun parseLink(url: String): Long? = if (url.startsWith(SCHEME)) url.removePrefix(SCHEME).toLongOrNull() else null
}

/** Chapitres ID3v2 (CHAP + sous-frames TIT2/WXXX/APIC). Spec 06 source 2. */
object Id3ChapterParser {
    /** Taille totale du tag ID3 (en-tête compris) si les 10 premiers octets en contiennent un, sinon null. */
    fun tagSize(header: ByteArray): Int? {
        if (header.size < 10 || header[0] != 'I'.code.toByte() || header[1] != 'D'.code.toByte() || header[2] != '3'.code.toByte()) return null
        return synchsafe(header, 6) + 10
    }

    fun parse(bytes: ByteArray): List<ParsedChapter> {
        val size = tagSize(bytes) ?: return emptyList()
        val version = bytes[3].toInt()
        if (version !in 3..4) return emptyList()
        val flags = bytes[5].toInt()
        var pos = 10
        if (flags and 0x40 != 0) { // en-tête étendu
            val extSize = if (version == 4) synchsafe(bytes, pos) else int32(bytes, pos) + 4
            pos += extSize
        }
        val end = minOf(size, bytes.size)
        val chapters = mutableListOf<ParsedChapter>()
        while (pos + 10 <= end) {
            val id = String(bytes, pos, 4, Charsets.ISO_8859_1)
            if (id[0] == '\u0000') break
            val frameSize = if (version == 4) synchsafe(bytes, pos + 4) else int32(bytes, pos + 4)
            val dataStart = pos + 10
            if (frameSize <= 0 || dataStart + frameSize > end) break
            if (id == "CHAP") parseChap(bytes, dataStart, dataStart + frameSize, version)?.let(chapters::add)
            pos = dataStart + frameSize
        }
        return chapters
    }

    private fun parseChap(b: ByteArray, start: Int, end: Int, version: Int): ParsedChapter? {
        var p = start
        while (p < end && b[p] != 0.toByte()) p++ // element ID
        p++
        if (p + 16 > end) return null
        val startMs = int32(b, p).toLong() and 0xFFFFFFFFL
        val endMs = int32(b, p + 4).toLong() and 0xFFFFFFFFL
        p += 16
        var title: String? = null
        var url: String? = null
        while (p + 10 <= end) {
            val id = String(b, p, 4, Charsets.ISO_8859_1)
            val size = if (version == 4) synchsafe(b, p + 4) else int32(b, p + 4)
            val ds = p + 10
            if (size <= 0 || ds + size > end) break
            when (id) {
                "TIT2" -> title = decodeText(b, ds, ds + size)
                "WXXX" -> url = decodeWxxx(b, ds, ds + size)
            }
            p = ds + size
        }
        return ParsedChapter(startMs, endMs.takeIf { it != 0xFFFFFFFFL && it > startMs }, title ?: "", url = url)
    }

    private fun charset(enc: Int) = when (enc) {
        1 -> Charsets.UTF_16
        2 -> Charsets.UTF_16BE
        3 -> Charsets.UTF_8
        else -> Charsets.ISO_8859_1
    }

    private fun decodeText(b: ByteArray, s: Int, e: Int): String =
        String(b, s + 1, e - s - 1, charset(b[s].toInt())).trim('\u0000', ' ')

    private fun decodeWxxx(b: ByteArray, s: Int, e: Int): String? {
        val enc = b[s].toInt()
        var p = s + 1
        val wide = enc == 1 || enc == 2
        // description terminée par 0 (ou 00 00 en UTF-16)
        while (p < e) {
            if (!wide && b[p] == 0.toByte()) { p += 1; break }
            if (wide && p + 1 < e && b[p] == 0.toByte() && b[p + 1] == 0.toByte()) { p += 2; break }
            p += if (wide) 2 else 1
        }
        if (p >= e) return null
        return String(b, p, e - p, Charsets.ISO_8859_1).trim('\u0000', ' ').ifEmpty { null }
    }

    private fun synchsafe(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0x7F) shl 21) or ((b[o + 1].toInt() and 0x7F) shl 14) or
            ((b[o + 2].toInt() and 0x7F) shl 7) or (b[o + 3].toInt() and 0x7F)

    private fun int32(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or
            ((b[o + 2].toInt() and 0xFF) shl 8) or (b[o + 3].toInt() and 0xFF)
}
