package com.podcastmbab.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.TextButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.podcastmbab.AppContainer
import com.podcastmbab.player.PlayerUiState
import com.podcastmbab.ui.Format
import com.podcastmbab.ui.components.Artwork
import com.podcastmbab.ui.components.CenteredMessage
import com.podcastmbab.ui.components.EpisodeRow
import kotlinx.coroutines.launch

/** Spec 03 — grille des abonnements + « Reprendre ». */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(container: AppContainer, onOpenPodcast: (Long) -> Unit, onOpenEpisode: (Long) -> Unit) {
    val podcasts by remember { container.podcasts.observeSubscriptions() }.collectAsStateWithLifecycle(emptyList())
    val inProgress by remember { container.podcasts.observeInProgress() }.collectAsStateWithLifecycle(emptyList())
    val newCounts by remember { container.podcasts.observeNewCounts() }.collectAsStateWithLifecycle(emptyList())
    val newByPodcast = newCounts.associate { it.podcastId to it.count }
    var refreshing by remember { mutableStateOf(false) }

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = {
            refreshing = true
            container.appScope.launch { container.podcasts.refreshAll(); refreshing = false }
        },
        modifier = Modifier.fillMaxSize(),
    ) {
        LazyVerticalGrid(GridCells.Adaptive(110.dp), Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp)) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text("Bibliothèque", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(4.dp, 8.dp))
            }
            if (inProgress.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column {
                        Text("Reprendre", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(4.dp))
                        LazyRow {
                            items(inProgress.take(10), key = { it.episode.id }) { ewp ->
                                Column(
                                    Modifier.width(140.dp).padding(4.dp).clickable { onOpenEpisode(ewp.episode.id) },
                                ) {
                                    Artwork(ewp.episode.imageUrl ?: ewp.podcast.artworkUrl, 132.dp)
                                    Text(ewp.episode.title, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        "${Format.minutes(ewp.episode.durationMs - ewp.episode.positionMs)} restantes",
                                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (podcasts.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    CenteredMessage("Aucun abonnement. Utilisez l'onglet Recherche pour trouver des podcasts.")
                }
            }
            items(podcasts, key = { it.id }) { p ->
                Column(Modifier.padding(4.dp).clickable { onOpenPodcast(p.id) }) {
                    Box {
                        AsyncImage(
                            model = p.artworkUrl, contentDescription = p.title, contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(10.dp)),
                        )
                        // Pastille « nouveaux épisodes » (spec 03 AC7)
                        val n = newByPodcast[p.id] ?: 0
                        if (n > 0) Badge(
                            modifier = Modifier.align(Alignment.TopEnd).padding(4.dp),
                            containerColor = MaterialTheme.colorScheme.primary,
                        ) { Text(if (n > 99) "99+" else "$n", style = MaterialTheme.typography.labelMedium) }
                    }
                    Text(p.title, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** Onglet Nouveautés (spec 03) : épisodes arrivés après l'abonnement, jusqu'à ce qu'on les retire. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InboxScreen(container: AppContainer, playerState: PlayerUiState, onOpenEpisode: (Long) -> Unit) {
    val episodes by remember { container.podcasts.observeInbox() }.collectAsStateWithLifecycle(emptyList())
    var refreshing by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = {
            refreshing = true
            container.appScope.launch { container.podcasts.refreshAll(); refreshing = false }
        },
        modifier = Modifier.fillMaxSize(),
    ) {
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Nouveautés", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                    if (episodes.isNotEmpty()) TextButton(onClick = { confirmClear = true }) { Text("Tout effacer") }
                }
            }
            if (episodes.isEmpty()) item {
                CenteredMessage("Aucune nouveauté. Les épisodes publiés après ton abonnement apparaîtront ici.")
            }
            items(episodes, key = { it.episode.id }) { ewp ->
                EpisodeRow(
                    container, ewp.episode, ewp.podcast,
                    isCurrent = playerState.episodeId == ewp.episode.id,
                    isPlaying = playerState.isPlaying,
                    onRemoveFromInbox = { container.appScope.launch { container.podcasts.removeFromInbox(ewp.episode.id) } },
                    onOpen = { onOpenEpisode(ewp.episode.id) },
                )
            }
        }
    }
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("Effacer les nouveautés ?") },
        text = { Text("Les épisodes restent disponibles dans la page de chaque podcast.") },
        confirmButton = {
            TextButton(onClick = {
                confirmClear = false
                container.appScope.launch { container.podcasts.clearInbox() }
            }) { Text("Effacer") }
        },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Annuler") } },
    )
}
