package com.podcastmbab

import com.podcastmbab.data.db.DownloadState
import com.podcastmbab.data.db.EpisodeEntity
import com.podcastmbab.ui.podcast.filterEpisodes
import org.junit.Assert.assertEquals
import org.junit.Test

/** Spec 03 AC9 — filtres « Téléchargés » et « Non lus » de la page d'un podcast. */
class PodcastFilterTest {
    private fun ep(id: Long, dl: Boolean, completed: Boolean, pos: Long = 0) = EpisodeEntity(
        id = id, podcastId = 1, guid = "$id", title = "$id", audioUrl = "https://x/$id.mp3", pubDate = id,
        downloadState = if (dl) DownloadState.DONE else DownloadState.NONE, completed = completed, positionMs = pos,
    )

    @Test fun filtersCombine() {
        val list = listOf(ep(1, true, false), ep(2, true, true), ep(3, false, false, pos = 5000), ep(4, false, true))
        assertEquals(listOf(1L, 2L, 3L, 4L), filterEpisodes(list, false, false).map { it.id })
        assertEquals(listOf(1L, 2L), filterEpisodes(list, true, false).map { it.id })
        assertEquals(listOf(1L, 3L), filterEpisodes(list, false, true).map { it.id })
        assertEquals(listOf(1L), filterEpisodes(list, true, true).map { it.id })
    }
}
