package com.podcastmbab

import com.podcastmbab.data.remote.AudioUrls
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Spec 09 — URL réelles relevées pendant l'expérience du 30/11/2026. */
class AudioUrlsTest {

    // 09 AC1 : préfixes de mesure retirés
    @Test fun megaphoneBehindPodsights() {
        val r = AudioUrls.clean("https://pdst.fm/e/traffic.megaphone.fm/GLT1909760295.mp3")
        assertEquals("https://traffic.megaphone.fm/GLT1909760295.mp3", r.url)
        assertEquals(1, r.removedPrefixes)
        assertFalse(r.removedAdParams)
    }

    // 09 AC1 + AC2 : chaîne de préfixes + paramètres AdsWizz Simplecast
    @Test fun ninetyNinePercentInvisible() {
        val r = AudioUrls.clean(
            "https://mgln.ai/e/2/dts.podtrac.com/redirect.mp3/stitcher.simplecastaudio.com/3bb687b0-04af-4257-90f1-39eef4e631b6/" +
                "episodes/ef723187-6eef-4e2c-ab72-351b92a6eb6c/audio/128/default.mp3?aid=rss_feed&awCollectionId=3bb687b0" +
                "&awEpisodeId=ef723187&feed=BqbsxVfO"
        )
        assertEquals(
            "https://stitcher.simplecastaudio.com/3bb687b0-04af-4257-90f1-39eef4e631b6/episodes/ef723187-6eef-4e2c-ab72-351b92a6eb6c/" +
                "audio/128/default.mp3?aid=rss_feed&feed=BqbsxVfO",
            r.url,
        )
        assertEquals(2, r.removedPrefixes)
        assertTrue(r.removedAdParams)
    }

    @Test fun thisAmericanLifeFourPrefixes() {
        val r = AudioUrls.clean(
            "https://pfx.vpixl.com/6qj4J/dts.podtrac.com/redirect.mp/pdst.fm/e/prefix.up.audio/s/npr.simplecastaudio.com/d3081dd9/" +
                "episodes/5bc6fe7a/audio/128/default.mp3?awCollectionId=d3081dd9&awEpisodeId=5bc6fe7a&nocache"
        )
        assertEquals("https://npr.simplecastaudio.com/d3081dd9/episodes/5bc6fe7a/audio/128/default.mp3?nocache", r.url)
        assertEquals(4, r.removedPrefixes)
    }

    @Test fun art19BehindPodscribeAndSwap() {
        val r = AudioUrls.clean(
            "https://pscrb.fm/rss/p/tracking.swap.fm/track/2IMk17EdnEqyRhJTIpIU/rss.art19.com/episodes/75dafbbd.mp3?rss_browser=BAhJ"
        )
        assertEquals("https://rss.art19.com/episodes/75dafbbd.mp3?rss_browser=BAhJ", r.url)
        assertEquals(2, r.removedPrefixes)
        assertFalse("pas de nettoyage de paramètres hors Simplecast", r.removedAdParams)
    }

    @Test fun untouchedWhenNothingToClean() {
        val u = "https://audio.audiomeans.fr/file/GsmPxKAcIC/cadf05d8.mp3?_=1795792292"
        val r = AudioUrls.clean(u)
        assertEquals(u, r.url)
        assertFalse(r.changed)
    }

    @Test fun settingsCanDisableEachStep() {
        val u = "https://pdst.fm/e/stitcher.simplecastaudio.com/x/default.mp3?awEpisodeId=1&feed=2"
        assertEquals(u, AudioUrls.clean(u, skipPrefixes = false, stripAdParams = false).url)
        assertEquals("https://stitcher.simplecastaudio.com/x/default.mp3?awEpisodeId=1&feed=2", AudioUrls.clean(u, stripAdParams = false).url)
    }
}
