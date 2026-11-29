package com.podcastmbab.ui.episode

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.podcastmbab.AppContainer
import com.podcastmbab.data.db.ChapterEntity
import com.podcastmbab.data.db.DownloadState
import com.podcastmbab.data.remote.ChapterUtils
import com.podcastmbab.player.PlayerUiState
import com.podcastmbab.ui.Format
import com.podcastmbab.ui.components.Artwork
import com.podcastmbab.ui.components.DownloadButton
import com.podcastmbab.ui.components.HtmlText
import com.podcastmbab.ui.player.ChapterList
import kotlinx.coroutines.launch

/** Détail d'un épisode : description HTML avec timestamps cliquables + chapitres (spec 06). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EpisodeScreen(
    container: AppContainer,
    episodeId: Long,
    playerState: PlayerUiState,
    onBack: () -> Unit,
    onOpenPodcast: (Long) -> Unit,
    onOpenPlayer: () -> Unit,
) {
    val ewp by remember(episodeId) { container.podcasts.observeEpisode(episodeId) }.collectAsStateWithLifecycle(null)
    val chapters by remember(episodeId) { container.chapters.observe(episodeId) }.collectAsStateWithLifecycle(emptyList())
    val data = ewp

    LaunchedEffect(data?.episode?.id) {
        data?.episode?.let { runCatching { container.chapters.ensureChapters(it) } }
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour") } },
        )
        if (data == null) return@Column
        val e = data.episode
        val isCurrent = playerState.episodeId == e.id
        val position = if (isCurrent) playerState.positionMs else e.positionMs
        val duration = if (isCurrent && playerState.durationMs > 0) playerState.durationMs else e.durationMs

        /** Spec 06 AC4 : lance (ou repositionne) l'épisode au temps demandé. */
        val playAt: (Long) -> Unit = { ms -> container.player.play(e.id, ms) }

        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Artwork(e.imageUrl ?: data.podcast.artworkUrl, 88.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        data.podcast.title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable { onOpenPodcast(data.podcast.id) },
                    )
                    Text(
                        listOf(Format.date(e.pubDate), if (duration > 0) Format.minutes(duration) else "").filter { it.isNotEmpty() }.joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(e.title, style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(12.dp))

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(onClick = {
                    if (isCurrent) container.player.togglePlayPause() else container.player.play(e.id)
                    if (!isCurrent) onOpenPlayer()
                }) {
                    val playing = isCurrent && playerState.isPlaying
                    Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, null)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        when {
                            playing -> "Pause"
                            position > 0 && !e.completed -> "Reprendre · ${Format.remaining(position, duration, 1f)}"
                            else -> "Lire"
                        }
                    )
                }
                DownloadButton(e) {
                    container.appScope.launch {
                        when (e.downloadState) {
                            DownloadState.NONE, DownloadState.FAILED -> container.downloads.enqueue(e.id)
                            DownloadState.QUEUED, DownloadState.RUNNING -> container.downloads.cancel(e.id)
                            DownloadState.DONE -> container.downloads.delete(e.id)
                        }
                    }
                }
                IconButton(onClick = { container.player.addToQueue(e.id) }) {
                    Icon(Icons.AutoMirrored.Filled.PlaylistAdd, "Ajouter à la file")
                }
                IconButton(onClick = { container.appScope.launch { container.podcasts.setCompleted(e.id, !e.completed) } }) {
                    Icon(if (e.completed) Icons.Filled.CheckCircle else Icons.Outlined.CheckCircle, if (e.completed) "Marquer non lu" else "Marquer lu")
                }
            }

            if (chapters.isNotEmpty()) {
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                Text("Chapitres", style = MaterialTheme.typography.titleMedium)
                val current = if (isCurrent) currentChapterIndex(chapters, position) else -1
                ChapterList(chapters, current, onSelect = { playAt(it.startMs) })
            }

            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            HtmlText(e.description, onTimestamp = playAt)
            Spacer(Modifier.height(24.dp))
        }
    }
}

fun currentChapterIndex(chapters: List<ChapterEntity>, positionMs: Long): Int =
    ChapterUtils.indexAt(chapters.map { it.startMs }, positionMs)
