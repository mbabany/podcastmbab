package com.podcastmbab.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.podcastmbab.AppContainer
import com.podcastmbab.data.db.DownloadState
import com.podcastmbab.data.db.EpisodeEntity
import com.podcastmbab.data.db.PodcastEntity
import com.podcastmbab.data.remote.DescriptionTimestamps
import com.podcastmbab.ui.Format
import kotlinx.coroutines.launch

@Composable
fun Artwork(url: String?, size: Dp, modifier: Modifier = Modifier, corner: Dp = 8.dp) {
    AsyncImage(
        model = url,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(corner))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    )
}

/** Ligne d'épisode avec son état (spec 03) : nouveau, en cours, terminé, téléchargé. */
@Composable
fun EpisodeRow(
    container: AppContainer,
    episode: EpisodeEntity,
    podcast: PodcastEntity?,
    showNew: Boolean = episode.isNew,
    isCurrent: Boolean,
    isPlaying: Boolean,
    onRemoveFromInbox: (() -> Unit)? = null,
    onOpen: () -> Unit,
) {
    val scope = container.appScope
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .alpha(if (episode.completed) 0.55f else 1f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (podcast != null) {
            Artwork(episode.imageUrl ?: podcast.artworkUrl, 52.dp)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            val meta = buildList {
                podcast?.let { add(it.title) }
                Format.date(episode.pubDate).takeIf { it.isNotEmpty() }?.let(::add)
                if (episode.durationMs > 0) add(Format.minutes(episode.durationMs))
            }.joinToString(" · ")
            Text(meta, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                episode.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            when {
                episode.completed -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.CheckCircle, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(4.dp))
                    Text("Écouté", style = MaterialTheme.typography.labelSmall)
                }
                episode.isStarted && episode.durationMs > 0 -> Row(verticalAlignment = Alignment.CenterVertically) {
                    LinearProgressIndicator(
                        progress = { episode.positionMs.toFloat() / episode.durationMs },
                        modifier = Modifier.width(80.dp).height(3.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("${Format.minutes(episode.durationMs - episode.positionMs)} restantes", style = MaterialTheme.typography.labelSmall)
                }
                showNew -> Text(
                    "● Nouveau", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        DownloadButton(episode) {
            scope.launch {
                when (episode.downloadState) {
                    DownloadState.NONE, DownloadState.FAILED -> container.downloads.enqueue(episode.id)
                    DownloadState.QUEUED, DownloadState.RUNNING -> container.downloads.cancel(episode.id)
                    DownloadState.DONE -> container.downloads.delete(episode.id)
                }
            }
        }
        IconButton(onClick = {
            if (isCurrent) container.player.togglePlayPause() else container.player.play(episode.id)
        }) {
            Icon(if (isCurrent && isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, "Lire")
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Plus") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Lire ensuite") }, onClick = { menu = false; container.player.playNext(episode.id) })
                DropdownMenuItem(text = { Text("Ajouter à la file") }, onClick = { menu = false; container.player.addToQueue(episode.id) })
                onRemoveFromInbox?.let { remove ->
                    DropdownMenuItem(text = { Text("Retirer des nouveautés") }, onClick = { menu = false; remove() })
                }
                DropdownMenuItem(
                    text = { Text(if (episode.completed) "Marquer non lu" else "Marquer lu") },
                    onClick = { menu = false; scope.launch { container.podcasts.setCompleted(episode.id, !episode.completed) } },
                )
            }
        }
    }
}

@Composable
fun DownloadButton(episode: EpisodeEntity, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        when (episode.downloadState) {
            DownloadState.NONE -> Icon(Icons.Outlined.Download, "Télécharger")
            DownloadState.QUEUED -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            DownloadState.RUNNING -> CircularProgressIndicator(
                progress = { episode.downloadProgress / 100f }, modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp,
            )
            DownloadState.DONE -> Icon(Icons.Filled.DownloadDone, "Supprimer le téléchargement", tint = MaterialTheme.colorScheme.primary)
            DownloadState.FAILED -> Icon(Icons.Outlined.ErrorOutline, "Échec — réessayer", tint = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
fun CenteredMessage(text: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Column(
        modifier.fillMaxWidth().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        action?.invoke()
    }
}

/** Utilitaire partagé : timestamp cliquable → ms. */
fun timestampLinkToMs(url: String): Long? = DescriptionTimestamps.parseLink(url)
