package com.podcastmbab

import com.podcastmbab.ads.FrameAligner
import com.podcastmbab.ads.Mp3Frames
import com.podcastmbab.ads.copyWithProgress
import com.podcastmbab.player.SkipEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.random.Random

/** Spec 09 — comparaison de versions, blocs communs, bibliothèque, décisions de saut. */
class AdsEngineTest {
    private val rnd = Random(42)
    private fun content(n: Int) = LongArray(n) { rnd.nextLong() }

    // 09 AC5 : version A = intro + PUB + partie, version B = intro + partie + autre PUB
    @Test fun alignFindsInsertedAdsOfDifferentLengths() {
        val intro = content(500); val part1 = content(3000); val part2 = content(2000)
        val adA = content(1150); val adB1 = content(400); val adB2 = content(600)
        val a = intro + adA + part1 + part2
        val b = intro + part1 + adB1 + adB2 + part2
        val blocks = FrameAligner.align(a, b, minRun = 77)
        val zones = FrameAligner.adZones(FrameAligner.diffZones(blocks, a.size, b.size), minFrames = 115)
        assertEquals(2, zones.size)
        assertEquals(500, zones[0].aStart); assertEquals(1150, zones[0].aLength); assertEquals(0, zones[0].bLength)
        assertEquals(0, zones[1].aLength); assertEquals(1000, zones[1].bLength)
    }

    @Test fun identicalVersionsHaveNoZones() {
        val a = content(5000)
        val blocks = FrameAligner.align(a, a.copyOf(), minRun = 77)
        assertTrue(FrameAligner.diffZones(blocks, a.size, a.size).isEmpty())
    }

    // Artefacts de jonction : zones < 3 s des deux côtés ignorées (observé sur Megaphone)
    @Test fun junctionArtifactsAreIgnored() {
        val x = content(2000); val y = content(2000)
        val a = x + content(20) + y
        val b = x + content(20) + y
        val zones = FrameAligner.adZones(FrameAligner.diffZones(FrameAligner.align(a, b, 77), a.size, b.size), minFrames = 115)
        assertTrue(zones.isEmpty())
    }

    // Régression v0.6.1 (Bill Simmons) : artefacts de jonction de 3,4 s des deux côtés ≠ pubs ; seuil 10 s
    @Test fun junctionArtifactsUpTo4sAreNotAds() {
        val x = content(3000); val y = content(3000); val z = content(3000)
        val a = x + content(130) + y + content(1000) + z   // 3,4 s d'artefact puis vraie pub de 26 s dans A
        val b = x + content(130) + y + z                   // même artefact (contenu différent) dans B
        val zones = FrameAligner.diffZones(FrameAligner.align(a, b, 77), a.size, b.size)
        val tenSec = (10_000_000 / 26_122)
        val ads = FrameAligner.adZones(zones, tenSec)
        assertEquals(1, ads.size)
        assertEquals(1000, ads[0].aLength)
        // avec l'ancien seuil de 3 s, l'artefact aurait été pris pour une pub
        assertEquals(2, FrameAligner.adZones(zones, 115).size)
    }

    // 09 AC6 : bloc commun entre deux épisodes → reconnu dans un troisième
    @Test fun sharedBlockIsLearnedAndRecognized() {
        val ad = content(2700) // ~70 s
        val ep1 = ad + content(40_000)
        val ep2 = ad + content(30_000)
        val shared = FrameAligner.sharedBlocks(ep1, ep2, minFrames = 115)
        assertEquals(1, shared.size)
        assertEquals(2700, shared[0].length)
        val ep3 = content(12_345) + ad + content(9_000)
        val occ = FrameAligner.findOccurrences(ep3, mapOf(7L to ep1.copyOfRange(0, 2700)))
        assertEquals(1, occ.size)
        assertEquals(7L, occ[0].patternId)
        assertEquals(12_345, occ[0].start)
    }

    @Test fun mp3FramesParseSyntheticStream() {
        // 3 trames MPEG1 Layer III 128 kbit/s 44,1 kHz (417 octets), précédées d'un tag ID3 et d'octets parasites
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0, 0, 0, 0, 5, 1, 2, 3, 4, 5))
        out.write(byteArrayOf(0x00, 0x12))
        for (k in 0 until 3) {
            out.write(byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x64))
            out.write(ByteArray(413) { (it * (k + 1)).toByte() })
        }
        val f = Mp3Frames.parse(ByteArrayInputStream(out.toByteArray()))
        assertEquals(3, f.size)
        assertEquals(26_122, f.frameDurationUs)
        assertEquals(17L, f.offsets[0])
        assertTrue(f.hashes.toSet().size == 3)
    }

    // 09 AC7 / AC8 : saut, une seule fois par session, pas après un seek manuel
    @Test fun adActionsAndMerging() {
        val spans = SkipEngine.mergeAds(
            listOf(
                SkipEngine.AdSpan(1, 60_000, 90_000, auto = true),
                SkipEngine.AdSpan(2, 91_000, 120_000, auto = true), // < 2 s d'écart → fusionné
                SkipEngine.AdSpan(3, 300_000, 330_000, auto = false),
            )
        )
        assertEquals(2, spans.size)
        assertEquals(120_000L, spans[0].endMs)
        val skip = SkipEngine.adAction(61_000, spans, emptySet())
        assertTrue(skip is SkipEngine.AdAction.Skip && skip.span.endMs == 120_000L)
        assertEquals(SkipEngine.AdAction.None, SkipEngine.adAction(61_000, spans, setOf(1L)))
        assertTrue(SkipEngine.adAction(310_000, spans, emptySet()) is SkipEngine.AdAction.Offer)
        assertEquals(SkipEngine.AdAction.None, SkipEngine.adAction(200_000, spans, emptySet()))
        assertEquals(1L, SkipEngine.spanAt(100_000, spans)?.id)
    }

    // 09 AC16 (v0.6.2, Dunc'd On) : fichier Simplecast pris avec pubs avant le nettoyage → comparé à la version propre
    @Test fun comparisonDecisionDetectsFilesDownloadedWithAds() {
        val feed = "https://pdst.fm/e/cdn.simplecastaudio.com/abc/episodes/x/audio/128/default.mp3?aid=rss_feed&awCollectionId=1&awEpisodeId=2"
        val clean = "https://cdn.simplecastaudio.com/abc/episodes/x/audio/128/default.mp3?aid=rss_feed"
        val noHead: (String) -> Long? = { error("pas de HEAD attendu") }
        fun d(src: String?, local: Long, remote: Long?) =
            com.podcastmbab.ads.AdAnalyzer.decide(feed, src, local, true, true) { remote }
        assertEquals(false, com.podcastmbab.ads.AdAnalyzer.decide(feed, clean, 1, true, true, noHead).needed)
        assertEquals(true, com.podcastmbab.ads.AdAnalyzer.decide(feed, feed, 1, true, true, noHead).needed)
        assertEquals(true, d(null, 120_000_000, 100_000_000).needed)
        assertEquals(false, d(null, 100_000_000, 100_000_000).needed)
        assertEquals(true, d(null, 100_000_000, null).needed)
        // Megaphone : toujours comparé
        assertEquals(true, com.podcastmbab.ads.AdAnalyzer.decide("https://traffic.megaphone.fm/RIN1.mp3", null, 1, true, true, noHead).needed)
    }

    // 09 AC19 : progression des téléchargements d'analyse, et arrêt possible entre deux blocs
    @Test fun copyWithProgressReportsAndCancels() {
        val data = ByteArray(1_000_000) { it.toByte() }
        val seen = ArrayList<Long>()
        val out = ByteArrayOutputStream()
        val n = ByteArrayInputStream(data).copyWithProgress(out, { false }) { b -> seen += b }
        assertEquals(1_000_000L, n)
        assertEquals(1_000_000L, seen.last())
        assertTrue(seen.size in 3..6)
        var calls = 0
        try {
            ByteArrayInputStream(data).copyWithProgress(ByteArrayOutputStream(), { ++calls > 3 }) {}
            org.junit.Assert.fail("annulation attendue")
        } catch (e: java.util.concurrent.CancellationException) { /* attendu */ }
    }
}
