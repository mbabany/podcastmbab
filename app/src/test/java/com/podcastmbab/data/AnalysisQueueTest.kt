package com.podcastmbab.data

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.podcastmbab.PodcastMbabApp
import com.podcastmbab.data.db.AdAnalysisState
import com.podcastmbab.data.db.EpisodeEntity
import com.podcastmbab.data.db.PodcastEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Spec 09 AC19/AC20 — la file d'analyse se vide, ne boucle pas, et ne touche pas aux analyses annulées. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = PodcastMbabApp::class)
class AnalysisQueueTest {
    @Test fun drainTerminatesAndSkipsCancelled() = runBlocking {
        val c = ApplicationProvider.getApplicationContext<PodcastMbabApp>().container
        c.settings.update { it.copy(compareSecondDownload = false) }
        val pid = c.db.podcastDao().insert(PodcastEntity(feedUrl = "https://x/feed", title = "P"))
        val dao = c.db.episodeDao()
        val a = dao.insert(EpisodeEntity(podcastId = pid, guid = "a", title = "A", audioUrl = "https://x/a.mp3", pubDate = 1))
        val b = dao.insert(EpisodeEntity(podcastId = pid, guid = "b", title = "B", audioUrl = "https://x/b.mp3", pubDate = 2))
        val x = dao.insert(EpisodeEntity(podcastId = pid, guid = "x", title = "X", audioUrl = "https://x/x.mp3", pubDate = 3))
        dao.setAdAnalysis(a, AdAnalysisState.PENDING)
        dao.setAdAnalysis(b, AdAnalysisState.PENDING)
        dao.setAdAnalysis(x, AdAnalysisState.CANCELLED)
        // Sans fichier audio : chaque épisode en attente est essayé une fois puis marqué en échec (pas de boucle infinie).
        c.analysisQueue.drain("test") { false }
        assertEquals(AdAnalysisState.FAILED, dao.get(a)!!.adAnalysis)
        assertEquals(AdAnalysisState.FAILED, dao.get(b)!!.adAnalysis)
        assertEquals(AdAnalysisState.CANCELLED, dao.get(x)!!.adAnalysis)
        assertFalse(c.analysisQueue.hasPending())
        assertEquals(null, c.analysisQueue.runner.value)
    }

    // Comparaison exigeant le Wi-Fi absent : l'épisode reste en attente et la file indique le réseau à attendre.
    @Test fun compareWaitsForWifi() = runBlocking {
        val c = ApplicationProvider.getApplicationContext<PodcastMbabApp>().container
        c.settings.update { it.copy(compareSecondDownload = true, compareOnMobileData = false) }
        val app = ApplicationProvider.getApplicationContext<PodcastMbabApp>()
        val unmetered = com.podcastmbab.data.repo.networkNow(app).unmetered
        val pid = c.db.podcastDao().insert(PodcastEntity(feedUrl = "https://x/feed2", title = "P2"))
        val dao = c.db.episodeDao()
        val e = dao.insert(EpisodeEntity(podcastId = pid, guid = "w", title = "W", audioUrl = "https://x/w.mp3", pubDate = 1))
        dao.setAdAnalysis(e, AdAnalysisState.PENDING)
        val wait = c.analysisQueue.drain("test") { false }
        if (!unmetered) {
            assertEquals(androidx.work.NetworkType.UNMETERED, wait)
            assertEquals(AdAnalysisState.PENDING, dao.get(e)!!.adAnalysis)
        } else {
            assertEquals(AdAnalysisState.FAILED, dao.get(e)!!.adAnalysis)
        }
    }
}
