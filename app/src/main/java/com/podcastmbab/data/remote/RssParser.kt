package com.podcastmbab.data.remote

import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.text.SimpleDateFormat
import java.util.Locale

data class ParsedFeed(
    val title: String,
    val author: String,
    val imageUrl: String?,
    val description: String,
    val episodes: List<ParsedEpisode>,
)

data class ParsedEpisode(
    val guid: String,
    val title: String,
    val description: String,
    val pubDate: Long,
    val durationMs: Long,
    val audioUrl: String,
    val chaptersUrl: String?,
    val imageUrl: String?,
)

/**
 * Spec 03 — parseur RSS / iTunes / Podcasting 2.0.
 * [newParser] est injecté pour pouvoir utiliser kXML dans les tests JVM (Android : `Xml.newPullParser()`).
 */
class RssParser(private val newParser: () -> XmlPullParser) {

    fun parse(xml: String): ParsedFeed {
        val p = newParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        p.setInput(StringReader(xml))

        var title = ""; var author = ""; var image: String? = null; var description = ""
        val episodes = mutableListOf<ParsedEpisode>()
        var item: ItemBuilder? = null
        var depthInImage = false

        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                val name = p.name
                val it = item
                if (it != null) {
                    when (name) {
                        "title" -> it.title = p.textOrEmpty()
                        "guid" -> it.guid = p.textOrEmpty()
                        "description", "itunes:summary" -> it.offerDescription(p.textOrEmpty())
                        "content:encoded" -> it.offerDescription(p.textOrEmpty())
                        "pubDate" -> it.pubDate = parseDate(p.textOrEmpty())
                        "itunes:duration" -> it.durationMs = DurationParser.parseToMs(p.textOrEmpty())
                        "enclosure" -> if (it.audioUrl == null) it.audioUrl = p.getAttributeValue(null, "url")
                        "itunes:image" -> it.imageUrl = p.getAttributeValue(null, "href")
                        "podcast:chapters" -> it.chaptersUrl = p.getAttributeValue(null, "url")
                    }
                } else {
                    when (name) {
                        "item" -> item = ItemBuilder()
                        "image" -> depthInImage = true
                        "url" -> if (depthInImage && image == null) image = p.textOrEmpty()
                        "title" -> if (!depthInImage && title.isEmpty()) title = p.textOrEmpty()
                        "itunes:author" -> if (author.isEmpty()) author = p.textOrEmpty()
                        "itunes:image" -> image = p.getAttributeValue(null, "href") ?: image
                        "description", "itunes:summary" -> if (description.isEmpty()) description = p.textOrEmpty()
                    }
                }
            } else if (ev == XmlPullParser.END_TAG) {
                when (p.name) {
                    "item" -> { item?.build()?.let(episodes::add); item = null }
                    "image" -> depthInImage = false
                }
            }
            ev = p.next()
        }
        return ParsedFeed(title.trim(), author.trim(), image?.trim(), description.trim(), episodes)
    }

    private class ItemBuilder {
        var guid: String? = null
        var title = ""
        var description = ""
        var pubDate = 0L
        var durationMs = 0L
        var audioUrl: String? = null
        var chaptersUrl: String? = null
        var imageUrl: String? = null

        /** On garde la description la plus riche (content:encoded vs description). */
        fun offerDescription(d: String) { if (d.length > description.length) description = d }

        fun build(): ParsedEpisode? {
            val audio = audioUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null // épisode sans enclosure ignoré
            return ParsedEpisode(
                guid = guid?.trim()?.takeIf { it.isNotEmpty() } ?: audio,
                title = title.trim(),
                description = description.trim(),
                pubDate = pubDate,
                durationMs = durationMs,
                audioUrl = audio,
                chaptersUrl = chaptersUrl?.trim(),
                imageUrl = imageUrl?.trim(),
            )
        }
    }

    companion object {
        private val DATE_FORMATS = listOf(
            "EEE, dd MMM yyyy HH:mm:ss Z", "EEE, d MMM yyyy HH:mm:ss Z",
            "EEE, dd MMM yyyy HH:mm:ss zzz", "EEE, d MMM yyyy HH:mm zzz",
            "dd MMM yyyy HH:mm:ss Z", "yyyy-MM-dd'T'HH:mm:ssXXX",
        )

        fun parseDate(raw: String): Long {
            val s = raw.trim()
            for (f in DATE_FORMATS) {
                try {
                    return SimpleDateFormat(f, Locale.US).apply { isLenient = true }.parse(s)?.time ?: continue
                } catch (_: Exception) { }
            }
            return 0
        }

        /** Lit le texte d'un élément (y compris CDATA) et se place sur sa balise fermante. */
        private fun XmlPullParser.textOrEmpty(): String {
            val sb = StringBuilder()
            var depth = 1
            while (depth > 0) {
                when (nextToken()) {
                    XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF -> sb.append(text ?: "")
                    XmlPullParser.START_TAG -> depth++
                    XmlPullParser.END_TAG -> depth--
                    XmlPullParser.END_DOCUMENT -> return sb.toString()
                }
            }
            return sb.toString()
        }
    }
}
