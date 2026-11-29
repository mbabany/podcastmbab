package com.podcastmbab.ui

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.podcastmbab.AppContainer
import com.podcastmbab.data.db.ChapterEntity
import com.podcastmbab.data.db.ChapterSource
import com.podcastmbab.data.db.EpisodeEntity
import com.podcastmbab.data.db.PodcastEntity
import com.podcastmbab.player.PlayerUiState
import com.podcastmbab.ui.player.PlayerScreen
import com.podcastmbab.ui.theme.PodcastMbabTheme
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Non-régression : l'ouverture du lecteur ne doit pas planter (bug signalé). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class PlayerScreenTest {
    @get:Rule val rule = createComposeRule()

    private fun seed(c: AppContainer, positionMs: Long = 0): Long = runBlocking {
        val pid = c.db.podcastDao().insert(PodcastEntity(feedUrl = "https://x/feed", title = "Mon Podcast"))
        val eid = c.db.episodeDao().insert(
            EpisodeEntity(
                podcastId = pid, guid = "g1", title = "Épisode test", audioUrl = "https://x/a.mp3",
                durationMs = 3_600_000, positionMs = positionMs, description = "00:00 Intro<br>10:00 Suite",
            )
        )
        c.db.chapterDao().insertAll(
            listOf(
                ChapterEntity(episodeId = eid, idx = 0, startMs = 0, endMs = 600_000, title = "Intro", source = ChapterSource.DESCRIPTION),
                ChapterEntity(episodeId = eid, idx = 1, startMs = 600_000, endMs = 3_600_000, title = "Suite", source = ChapterSource.DESCRIPTION),
            )
        )
        eid
    }

    private fun waitForText(text: String) =
        rule.waitUntil(10_000) { rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    @Test fun playerScreenRenders() {
        val c = AppContainer(ApplicationProvider.getApplicationContext())
        val id = seed(c)
        rule.setContent {
            PodcastMbabTheme {
                PlayerScreen(c, PlayerUiState(connected = true, episodeId = id, positionMs = 700_000, durationMs = 3_600_000), {}, {})
            }
        }
        waitForText("Épisode test")
        rule.onNodeWithText("Suite", substring = true).assertExists()
        rule.onNodeWithText("Chapitres").performClick()
        rule.waitForIdle()
    }
}

/** Parcours complet : mini-lecteur → lecteur plein écran, avec le vrai service de lecture. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = com.podcastmbab.PodcastMbabApp::class)
class MiniPlayerFlowTest {
    @get:Rule val rule = createComposeRule()

    @Test fun clickMiniPlayerOpensPlayer() {
        val app = ApplicationProvider.getApplicationContext<com.podcastmbab.PodcastMbabApp>()
        // Robolectric ne relie pas tout seul bindService au service : on le fait à la main.
        val service = org.robolectric.Robolectric.buildService(com.podcastmbab.player.PlaybackService::class.java).create().get()
        val bindIntent = android.content.Intent(androidx.media3.session.MediaSessionService.SERVICE_INTERFACE)
            .setClassName(app, com.podcastmbab.player.PlaybackService::class.java.name)
        org.robolectric.Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
            android.content.ComponentName(app, com.podcastmbab.player.PlaybackService::class.java), service.onBind(bindIntent),
        )
        val c = app.container
        runBlocking {
            val pid = c.db.podcastDao().insert(PodcastEntity(feedUrl = "https://x/feed", title = "Mon Podcast"))
            c.db.episodeDao().insert(
                EpisodeEntity(podcastId = pid, guid = "g1", title = "Épisode test", audioUrl = "https://x/a.mp3", durationMs = 3_600_000, positionMs = 120_000)
            )
        }
        rule.setContent { PodcastMbabTheme { PodcastMbabRoot(c) } }
        rule.waitUntil(10_000) { rule.onAllNodesWithText("Reprendre ·", substring = true).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Reprendre ·", substring = true).performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithText("Volume").fetchSemanticsNodes().isNotEmpty() }
        rule.mainClock.advanceTimeBy(3_000)
        rule.waitForIdle()
        rule.onNodeWithText("Volume").assertExists() // chip du lecteur plein écran
        rule.onNodeWithContentDescription("Lecture / pause").assertExists()
    }
}
