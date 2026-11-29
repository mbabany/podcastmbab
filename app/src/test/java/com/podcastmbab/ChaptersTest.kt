package com.podcastmbab

import com.podcastmbab.data.remote.ChapterJsonParser
import com.podcastmbab.data.remote.ChapterUtils
import com.podcastmbab.data.remote.DescriptionTimestamps
import com.podcastmbab.data.remote.Id3ChapterParser
import com.podcastmbab.data.remote.ParsedChapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class ChaptersTest {

    // 06-chapitres AC1
    @Test fun jsonChaptersSortedWithImages() {
        val json = """{"version":"1.2.0","chapters":[
            {"startTime":120.5,"title":"Deux","img":"https://i/2.jpg"},
            {"startTime":0,"title":"Un","url":"https://u/1"},
            {"startTime":60,"title":"Caché","toc":false}]}"""
        val raw = ChapterJsonParser.parse(json)
        assertEquals(2, raw.size)
        val n = ChapterUtils.normalize(raw, 300_000)
        assertEquals(listOf("Un", "Deux"), n.map { it.title })
        assertEquals(0L, n[0].startMs)
        assertEquals(120_500L, n[0].endMs)
        assertEquals(120_500L, n[1].startMs)
        assertEquals(300_000L, n[1].endMs)
        assertEquals("https://i/2.jpg", n[1].imageUrl)
        assertEquals("https://u/1", n[0].url)
    }

    // 06-chapitres AC3
    @Test fun descriptionTimestampsBecomeChapters() {
        val d = "<p>00:00 Intro</p><p>12:34 - Sujet principal</p><p>1:02:03 – Fin</p>"
        val c = DescriptionTimestamps.extractChapters(d, 4_000_000)
        assertEquals(listOf(0L, 754_000L, 3_723_000L), c.map { it.startMs })
        assertEquals(listOf("Intro", "Sujet principal", "Fin"), c.map { it.title })
    }

    @Test fun descriptionTimestampsRejectedWhenNotIncreasingOrSingle() {
        assertTrue(DescriptionTimestamps.extractChapters("Rendez-vous à 12:30 !", 0).isEmpty())
        assertTrue(DescriptionTimestamps.extractChapters("10:00 B\n05:00 A", 0).isEmpty())
        assertTrue(DescriptionTimestamps.extractChapters("00:00 A\n50:00 B", 10 * 60_000).isEmpty())
    }

    @Test fun titleBeforeTimestampWhenNothingAfter() {
        val c = DescriptionTimestamps.extractChapters("Intro (00:00)\nInterview (05:10)", 0)
        assertEquals(listOf("Intro", "Interview"), c.map { it.title })
    }

    // 06-chapitres AC4 (partie lien)
    @Test fun linkifyWrapsTimestampsButNotInsideLinks() {
        val html = """<p>Voir 12:34 et <a href="https://x">10:00</a></p>"""
        val out = DescriptionTimestamps.linkify(html)
        assertTrue(out.contains("""<a href="podcastmbab-t:754000">12:34</a>"""))
        assertTrue(out.contains("""<a href="https://x">10:00</a>"""))
        assertEquals(754_000L, DescriptionTimestamps.parseLink("podcastmbab-t:754000"))
        assertNull(DescriptionTimestamps.parseLink("https://x"))
    }

    @Test fun linkifyPlainTextKeepsLineBreaks() {
        assertEquals("""a<br><a href="podcastmbab-t:5000">0:05</a> b""", DescriptionTimestamps.linkify("a\n0:05 b"))
    }

    // 06-chapitres AC6
    @Test fun previousAndNextChapterTargets() {
        val starts = listOf(0L, 60_000L, 120_000L)
        assertEquals(60_000L, ChapterUtils.previousTarget(starts, 70_000)) // > 3 s dans le chapitre → début du courant
        assertEquals(0L, ChapterUtils.previousTarget(starts, 61_000))      // < 3 s → chapitre précédent
        assertEquals(120_000L, ChapterUtils.nextTarget(starts, 70_000))
        assertNull(ChapterUtils.nextTarget(starts, 125_000))
        assertEquals(1, ChapterUtils.indexAt(starts, 60_000))
    }

    // 06-chapitres AC8
    @Test fun adTitles() {
        assertTrue(ChapterUtils.isAdTitle("Sponsor: NordVPN"))
        assertTrue(ChapterUtils.isAdTitle("Pub"))
        assertTrue(ChapterUtils.isAdTitle("Publicité"))
        assertTrue(ChapterUtils.isAdTitle("Ads"))
        assertFalse(ChapterUtils.isAdTitle("Adaptation du roman"))
        assertFalse(ChapterUtils.isAdTitle("Publication des résultats"))
    }

    @Test fun normalizeFillsEnds() {
        val n = ChapterUtils.normalize(listOf(ParsedChapter(10_000, title = "b"), ParsedChapter(0, title = "a")), 0)
        assertEquals(10_000L, n[0].endMs)
        assertEquals(10_000L, n[1].endMs) // durée inconnue
    }

    // 06-chapitres AC2
    @Test fun id3ChapFrames() {
        val tag = id3v23(
            chap("ch0", 0, 30_000, "Intro", "https://link"),
            chap("ch1", 30_000, 90_000, "Partie 1", null),
        )
        assertEquals(tag.size, Id3ChapterParser.tagSize(tag.copyOf(10)))
        val c = Id3ChapterParser.parse(tag)
        assertEquals(2, c.size)
        assertEquals("Intro", c[0].title)
        assertEquals(0L, c[0].startMs)
        assertEquals(30_000L, c[0].endMs)
        assertEquals("https://link", c[0].url)
        assertEquals("Partie 1", c[1].title)
        assertEquals(90_000L, c[1].endMs)
    }

    @Test fun id3NoTag() {
        assertNull(Id3ChapterParser.tagSize(ByteArray(10)))
        assertTrue(Id3ChapterParser.parse(ByteArray(20)).isEmpty())
    }

    // --- Construction d'un tag ID3v2.3 de test
    private fun int32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())

    private fun frame(id: String, data: ByteArray) = id.toByteArray(Charsets.ISO_8859_1) + int32(data.size) + byteArrayOf(0, 0) + data

    private fun chap(elementId: String, start: Int, end: Int, title: String, url: String?): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(elementId.toByteArray() + 0.toByte())
        out.write(int32(start)); out.write(int32(end)); out.write(int32(-1)); out.write(int32(-1))
        out.write(frame("TIT2", byteArrayOf(3) + title.toByteArray(Charsets.UTF_8)))
        if (url != null) out.write(frame("WXXX", byteArrayOf(0, 0) + url.toByteArray(Charsets.ISO_8859_1)))
        return frame("CHAP", out.toByteArray())
    }

    private fun id3v23(vararg frames: ByteArray): ByteArray {
        val body = frames.fold(ByteArray(0)) { a, b -> a + b }
        val size = body.size
        val synch = byteArrayOf(
            ((size shr 21) and 0x7F).toByte(), ((size shr 14) and 0x7F).toByte(),
            ((size shr 7) and 0x7F).toByte(), (size and 0x7F).toByte(),
        )
        return "ID3".toByteArray() + byteArrayOf(3, 0, 0) + synch + body
    }
}

/**
 * Garde-fou : le moteur de regex d'Android (ICU) refuse certains drapeaux Java, comme (?U), qui passent
 * pourtant sur la JVM des tests. Ça a fait planter le lecteur en v0.2.1. On interdit ces drapeaux dans le code.
 */
class AndroidRegexCompatTest {
    @org.junit.Test fun noJavaOnlyRegexFlags() {
        val root = java.io.File("src/main/java")
        val offenders = root.walkTopDown().filter { it.extension == "kt" }.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line ->
                val flags = Regex("""\(\?([a-zA-Z]+)\)""").findAll(line).map { it.groupValues[1] }.toList()
                if (flags.any { it.contains('U') } || line.contains("UNICODE_CHARACTER_CLASS")) "${f.name}:${i + 1}" else null
            }
        }.toList()
        org.junit.Assert.assertTrue("Drapeaux regex non supportés par Android : $offenders", offenders.isEmpty())
    }
}
