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

            AdsSection(container, e, playAt)

            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            HtmlText(e.description, onTimestamp = playAt)
            Spacer(Modifier.height(24.dp))
        }
    }
}

fun currentChapterIndex(chapters: List<ChapterEntity>, positionMs: Long): Int =
    ChapterUtils.indexAt(chapters.map { it.startMs }, positionMs)

/**
 * Spec 09 — pubs détectées : état de l'analyse et, pour chaque pub, « Écouter » (lecture sans saut :
 * se placer soi-même dans une pub ne la fait pas sauter) et « Garder » (ce n'est pas une pub à sauter).
 */
@Composable
private fun AdsSection(container: AppContainer, e: com.podcastmbab.data.db.EpisodeEntity, playAt: (Long) -> Unit) {
    val segments by remember(e.id) { container.db.adDao().observeSegments(e.id) }.collectAsStateWithLifecycle(emptyList())
    val settings by remember { container.settings.settings }.collectAsStateWithLifecycle(com.podcastmbab.data.repo.Settings())
    val isLocal = e.localPath != null || e.streamPath != null
    val status = when (e.adAnalysis) {
        com.podcastmbab.data.db.AdAnalysisState.PENDING -> "Analyse des pubs en attente (voir l'onglet Analyses)…"
        com.podcastmbab.data.db.AdAnalysisState.RUNNING -> "Analyse des pubs en cours…"
        com.podcastmbab.data.db.AdAnalysisState.FAILED -> "Analyse des pubs impossible pour l'instant."
        com.podcastmbab.data.db.AdAnalysisState.CANCELLED -> "Analyse des pubs annulée."
        else -> null
    }
    if (segments.isEmpty() && status == null) return
    HorizontalDivider(Modifier.padding(vertical = 12.dp))
    val active = segments.filter { it.enabled }.mapNotNull { s -> com.podcastmbab.ui.player.adZoneFor(s, settings, isLocal)?.let { s to it } }
    val skipped = active.filter { it.second.auto }.sumOf { it.first.durationMs }
    Text("Pubs", style = MaterialTheme.typography.titleMedium)
    status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    if (segments.isNotEmpty()) Text(
        "${active.count { it.second.auto }} sautée(s), ${Format.minutes(skipped)}" +
            (if (!isLocal && segments.any { it.source == com.podcastmbab.data.db.AdSource.DAI || it.source == com.podcastmbab.data.db.AdSource.FINGERPRINT || it.source == com.podcastmbab.data.db.AdSource.AUDIO })
                " · certaines ne s'appliquent qu'en téléchargé ou en streaming analysé" else ""),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    for (s in segments) {
        val zone = if (s.enabled) com.podcastmbab.ui.player.adZoneFor(s, settings, isLocal) else null
        val label = when (s.source) {
            com.podcastmbab.data.db.AdSource.DAI -> "insérée"
            com.podcastmbab.data.db.AdSource.FINGERPRINT -> if (s.confidence >= 0.8f) "connue" else "probable"
            com.podcastmbab.data.db.AdSource.AUDIO -> if (s.confidence >= 0.8f) "connue (son)" else "probable (son)"
            com.podcastmbab.data.db.AdSource.CHAPTER -> "chapitre"
            com.podcastmbab.data.db.AdSource.MANUAL -> "marquée"
            else -> "détectée"
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "${Format.clock(s.startMs)} → ${Format.clock(s.endMs)} · ${Format.clock(s.durationMs)}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    label + when {
                        !s.enabled -> " · gardée"
                        zone == null -> " · inactive"
                        zone.auto -> " · sautée"
                        else -> " · à confirmer"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (s.enabled) com.podcastmbab.ui.theme.AdSegmentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            androidx.compose.material3.TextButton(onClick = { playAt(s.startMs) }) { Text("Écouter") }
            if (s.enabled) androidx.compose.material3.TextButton(onClick = {
                container.appScope.launch { container.ads.keepSegment(s) }
            }) { Text("Garder") } else androidx.compose.material3.TextButton(onClick = {
                container.appScope.launch {
                    val fp = s.fingerprintId
                    if (fp != null && s.source != com.podcastmbab.data.db.AdSource.MANUAL) container.ads.confirm(fp, isAd = true)
                    else container.db.adDao().setSegmentEnabled(s.id, true)
                }
            }) { Text("Sauter") }
        }
    }
}
