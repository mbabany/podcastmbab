package com.podcastmbab.ui.downloads

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.podcastmbab.AppContainer
import com.podcastmbab.data.db.DownloadState
import com.podcastmbab.data.db.EpisodeWithPodcast
import com.podcastmbab.player.PlayerUiState
import com.podcastmbab.ui.Format
import com.podcastmbab.ui.components.Artwork
import com.podcastmbab.ui.components.CenteredMessage
import kotlinx.coroutines.launch
import java.io.File

/** Spec 04 — onglet Téléchargements : en cours / en attente / échecs, puis téléchargés. */
@Composable
fun DownloadsScreen(container: AppContainer, playerState: PlayerUiState, onOpenEpisode: (Long) -> Unit) {
    val all by remember { container.podcasts.observeDownloads() }.collectAsStateWithLifecycle(emptyList())
    val active = all.filter { it.episode.downloadState != DownloadState.DONE }
    val done = all.filter { it.episode.downloadState == DownloadState.DONE }
    val sizes = remember(done.map { it.episode.localPath }) {
        done.associate { it.episode.id to (it.episode.localPath?.let { p -> File(p).length() } ?: 0L) }
    }
    val totalBytes = sizes.values.sum()
    val ctx = LocalContext.current
    var confirmDeleteAll by remember { mutableStateOf(false) }
    val steps by container.ads.progress.steps.collectAsStateWithLifecycle()
    val analysisSteps = steps.values.sortedBy { it.key }
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    LazyColumn(Modifier.fillMaxSize()) {
        item { Text("Téléchargements", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(16.dp)) }
        if (all.isEmpty() && analysisSteps.isEmpty()) item { CenteredMessage("Aucun téléchargement. Utilisez l'icône ⬇ sur un épisode.") }

        if (active.isNotEmpty()) {
            item { SectionHeader("En cours (${active.size})") }
            items(active, key = { it.episode.id }) { ewp -> ActiveRow(container, ewp, onOpenEpisode) }
        }

        // Spec 09 AC19 : téléchargements et décodages faits pour l'analyse des pubs (sinon ça paraît bloqué)
        if (analysisSteps.isNotEmpty()) {
            item { SectionHeader("Pour l'analyse des pubs (${analysisSteps.size})") }
            items(analysisSteps, key = { it.key }) { st ->
                com.podcastmbab.ui.ads.AnalysisItem(st.title, st.label, st) {
                    val id = st.key.substringAfter('-').toLongOrNull()
                    if (id != null) scope.launch {
                        if (st.key.startsWith("boot-")) container.downloads.cancelBootstrap(id) else container.downloads.cancelAnalysis(id)
                    }
                }
            }
        }

        if (done.isNotEmpty()) {
            item {
                Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        SectionHeader("Téléchargés (${done.size})")
                        Text(
                            "${Formatter.formatShortFileSize(ctx, totalBytes)} utilisés",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                    }
                    TextButton(onClick = { confirmDeleteAll = true }) { Text("Tout supprimer") }
                }
            }
            items(done, key = { it.episode.id }) { ewp ->
                DoneRow(
                    container, ewp, sizes[ewp.episode.id] ?: 0L,
                    isCurrent = playerState.episodeId == ewp.episode.id, isPlaying = playerState.isPlaying,
                    onOpenEpisode = onOpenEpisode,
                )
            }
        }
        item {
            val kept by remember { container.db.episodeDao().observeAllAnalysisKept() }.collectAsStateWithLifecycle(emptyList())
            if (kept.isNotEmpty()) Text(
                "Corbeille d'analyse : ${kept.size} fichier(s), ${Formatter.formatShortFileSize(ctx, kept.sumOf { e -> e.analysisPath?.let { File(it).length() } ?: 0L })}" +
                    " — gardés pour reconnaître les pubs. Réglages › Bibliothèque de pubs pour les supprimer définitivement.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
            Spacer(Modifier.height(16.dp))
        }
    }

    if (confirmDeleteAll) AlertDialog(
        onDismissRequest = { confirmDeleteAll = false },
        title = { Text("Supprimer tous les téléchargements ?") },
        text = { Text("${done.size} fichiers, ${Formatter.formatShortFileSize(ctx, totalBytes)}. La progression d'écoute est conservée.") },
        confirmButton = {
            TextButton(onClick = {
                confirmDeleteAll = false
                val ids = done.map { it.episode.id }
                container.appScope.launch { ids.forEach { container.downloads.delete(it) } }
            }) { Text("Supprimer") }
        },
        dismissButton = { TextButton(onClick = { confirmDeleteAll = false }) { Text("Annuler") } },
    )
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun ActiveRow(container: AppContainer, ewp: EpisodeWithPodcast, onOpenEpisode: (Long) -> Unit) {
    val e = ewp.episode
    Row(
        Modifier.fillMaxWidth().clickable { onOpenEpisode(e.id) }.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(e.imageUrl ?: ewp.podcast.artworkUrl, 48.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                listOf(ewp.podcast.title, Format.date(e.pubDate)).filter { it.isNotEmpty() }.joinToString(" · "),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
            )
            Text(e.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            when (e.downloadState) {
                DownloadState.RUNNING -> {
                    LinearProgressIndicator(progress = { e.downloadProgress / 100f }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                    Text("${e.downloadProgress} %", style = MaterialTheme.typography.labelSmall)
                }
                DownloadState.QUEUED -> Text(
                    "En attente (réseau ou Wi-Fi requis)", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                DownloadState.FAILED -> Text("Échec", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                else -> {}
            }
        }
        if (e.downloadState == DownloadState.FAILED) {
            IconButton(onClick = { container.appScope.launch { container.downloads.enqueue(e.id) } }) {
                Icon(Icons.Filled.Refresh, "Réessayer")
            }
        }
        IconButton(onClick = { container.appScope.launch { container.downloads.cancel(e.id) } }) {
            Icon(Icons.Filled.Close, "Annuler")
        }
    }
    HorizontalDivider(Modifier.padding(start = 76.dp))
}

@Composable
private fun DoneRow(
    container: AppContainer, ewp: EpisodeWithPodcast, bytes: Long,
    isCurrent: Boolean, isPlaying: Boolean, onOpenEpisode: (Long) -> Unit,
) {
    val e = ewp.episode
    val ctx = LocalContext.current
    Row(
        Modifier.fillMaxWidth().clickable { onOpenEpisode(e.id) }.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(e.imageUrl ?: ewp.podcast.artworkUrl, 48.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(ewp.podcast.title, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            Text(e.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(
                    Format.date(e.pubDate).takeIf { it.isNotEmpty() },
                    Formatter.formatShortFileSize(ctx, bytes),
                    if (e.durationMs > 0) Format.minutes(e.durationMs) else null,
                    when {
                        e.completed -> "écouté"
                        e.isStarted -> "${Format.minutes(e.durationMs - e.positionMs)} restantes"
                        else -> null
                    },
                ).joinToString(" · "),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = { if (isCurrent) container.player.togglePlayPause() else container.player.play(e.id) }) {
            Icon(if (isCurrent && isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, "Lire")
        }
        IconButton(onClick = { container.appScope.launch { container.downloads.delete(e.id) } }) {
            Icon(Icons.Outlined.Delete, "Supprimer le fichier")
        }
    }
}
