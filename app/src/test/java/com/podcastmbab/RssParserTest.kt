package com.podcastmbab

import com.podcastmbab.data.remote.DurationParser
import com.podcastmbab.data.remote.ITunesApi
import com.podcastmbab.data.remote.RssParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kxml2.io.KXmlParser

class RssParserTest {
    private val parser = RssParser { KXmlParser() }

    private val feed = """<?xml version="1.0" encoding="UTF-8"?>
<rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"
     xmlns:content="http://purl.org/rss/1.0/modules/content/" xmlns:podcast="https://podcastindex.org/namespace/1.0">
  <channel>
    <title>Mon Podcast</title>
    <itunes:author>Jean &amp; Marie</itunes:author>
    <description>Un podcast de test</description>
    <image><url>https://ex.com/img.jpg</url><title>ignored</title></image>
    <itunes:image href="https://ex.com/itunes.jpg"/>
    <item>
      <title>Épisode 2</title>
      <guid isPermaLink="false">ep-2</guid>
      <pubDate>Tue, 12 Nov 2024 06:00:00 +0000</pubDate>
      <itunes:duration>1:02:03</itunes:duration>
      <description>court</description>
      <content:encoded><![CDATA[<p>00:00 Intro</p><p>12:34 Sujet</p>]]></content:encoded>
      <enclosure url="https://ex.com/ep2.mp3" type="audio/mpeg" length="123"/>
      <podcast:chapters url="https://ex.com/ep2.json" type="application/json+chapters"/>
    </item>
    <item>
      <title>Épisode 1</title>
      <pubDate>Mon, 4 Nov 2024 06:00:00 GMT</pubDate>
      <itunes:duration>45:30</itunes:duration>
      <enclosure url="https://ex.com/ep1.mp3" type="audio/mpeg"/>
      <itunes:image href="https://ex.com/ep1.jpg"/>
    </item>
    <item>
      <title>Sans audio</title>
      <guid>none</guid>
    </item>
  </channel>
</rss>"""

    // 03-abonnements AC1
    @Test fun parsesChannelAndItems() {
        val f = parser.parse(feed)
        assertEquals("Mon Podcast", f.title)
        assertEquals("Jean & Marie", f.author)
        assertEquals("https://ex.com/itunes.jpg", f.imageUrl)
        assertEquals(2, f.episodes.size) // l'épisode sans enclosure est ignoré

        val e2 = f.episodes[0]
        assertEquals("ep-2", e2.guid)
        assertEquals("Épisode 2", e2.title)
        assertEquals(3_723_000L, e2.durationMs)
        assertEquals("https://ex.com/ep2.mp3", e2.audioUrl)
        assertEquals("https://ex.com/ep2.json", e2.chaptersUrl)
        assertTrue("content:encoded préféré", e2.description.contains("12:34 Sujet"))
        assertEquals(1731391200000L, e2.pubDate)

        val e1 = f.episodes[1]
        assertEquals("https://ex.com/ep1.mp3", e1.guid) // guid absent → URL audio
        assertEquals(2_730_000L, e1.durationMs)
        assertEquals("https://ex.com/ep1.jpg", e1.imageUrl)
        assertNull(e1.chaptersUrl)
        assertTrue(e1.pubDate > 0)
    }

    @Test fun durationFormats() {
        assertEquals(3_723_000L, DurationParser.parseToMs("01:02:03"))
        assertEquals(2_730_000L, DurationParser.parseToMs("45:30"))
        assertEquals(3_600_000L, DurationParser.parseToMs("3600"))
        assertEquals(0L, DurationParser.parseToMs(""))
        assertEquals(0L, DurationParser.parseToMs("abc"))
    }

    // 02-recherche AC2
    @Test fun itunesResultsWithoutFeedAreFiltered() {
        val body = """{"resultCount":2,"results":[
            {"collectionId":1,"collectionName":"A","artistName":"X","feedUrl":"https://a/feed"},
            {"collectionId":2,"collectionName":"B","artistName":"Y"}]}"""
        val r = ITunesApi().parse(body)
        assertEquals(listOf("A"), r.map { it.collectionName })
    }
}
