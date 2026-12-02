package com.podcastmbab.ui.podcast

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.size
import com.podcastmbab.data.db.DownloadState
import com.podcastmbab.data.db.EpisodeEntity
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.podcastmbab.AppContainer
import com.podcastmbab.data.db.PodcastEntity
import com.podcastmbab.data.remote.DescriptionTimestamps
import com.podcastmbab.data.repo.Settings
import com.podcastmbab.player.PlayerUiState
import com.podcastmbab.ui.Format
import com.podcastmbab.ui.components.Artwork
import com.podcastmbab.ui.components.EpisodeRow
import com.podcastmbab.ui.settings.OverrideRow
import com.podcastmbab.ui.settings.SwitchRow
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PodcastScreen(
    container: AppContainer,
    podcastId: Long,
    playerState: PlayerUiState,
    onBack: () -> Unit,
    onOpenEpisode: (Long) -> Unit,
    onOpenSettings: () -> Unit,
    onUnsubscribed: () -> Unit,
) {
    val podcast by remember(podcastId) { container.podcasts.observePodcast(podcastId) }.collectAsStateWithLifecycle(null)
    val episodes by remember(podcastId) { container.podcasts.observeEpisodes(podcastId) }.collectAsStateWithLifecycle(emptyList())
    var refreshing by remember { mutableStateOf(false) }
    var confirmUnsub by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    var onlyDownloaded by rememberSaveable(podcastId) { mutableStateOf(false) }
    var onlyUnplayed by rememberSaveable(podcastId) { mutableStateOf(false) }
    val shown = remember(episodes, onlyDownloaded, onlyUnplayed) { filterEpisodes(episodes, onlyDownloaded, onlyUnplayed) }
    val p = podcast

    // Spec 03 AC7 : ouvrir le podcast efface sa pastille ; les épisodes restent marqués « Nouveau » pendant cette visite.
    var newIdsThisVisit by remember { mutableStateOf(emptySet<Long>()) }
    LaunchedEffect(podcastId) {
        newIdsThisVisit = container.db.episodeDao().getForPodcast(podcastId).filter { it.isNew }.map { it.id }.toSet()
        container.podcasts.clearNew(podcastId)
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(p?.title ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour") } },
            actions = { IconButton(onClick = onOpenSettings) { Icon(Icons.Filled.Settings, "Réglages du podcast") } },
        )
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = {
                val cur = p ?: return@PullToRefreshBox
                refreshing = true
                container.appScope.launch { runCatching { container.podcasts.refresh(cur) }; refreshing = false }
            },
            modifier = Modifier.fillMaxSize(),
        ) {
            LazyColumn(Modifier.fillMaxSize()) {
                if (p != null) item {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Artwork(p.artworkUrl, 96.dp)
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text(p.title, style = MaterialTheme.typography.titleMedium)
                            Text(p.author, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            OutlinedButton(onClick = { confirmUnsub = true }) { Text("Se désabonner") }
                        }
                    }
                    Text(
                        DescriptionTimestamps.htmlToLines(p.description).joinToString("\n").trim(),
                        modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = if (expanded) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
                    )
                    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.padding(horizontal = 8.dp)) {
                        Text(if (expanded) "Moins" else "Plus")
                    }
                    HorizontalDivider()
                }
                // Spec 03 AC9 : filtres combinables
                item {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                        FilterToggle("Téléchargés", onlyDownloaded) { onlyDownloaded = it }
                        Spacer(Modifier.width(8.dp))
                        FilterToggle("Non lus", onlyUnplayed) { onlyUnplayed = it }
                    }
                }
                if (shown.isEmpty() && episodes.isNotEmpty()) item {
                    Text(
                        "Aucun épisode ne correspond aux filtres",
                        modifier = Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                items(shown, key = { it.id }) { e ->
                    EpisodeRow(
                        container, e, null, showNew = e.id in newIdsThisVisit,
                        isCurrent = playerState.episodeId == e.id, isPlaying = playerState.isPlaying,
                        onOpen = { onOpenEpisode(e.id) },
                    )
                }
            }
        }
    }

    if (confirmUnsub) AlertDialog(
        onDismissRequest = { confirmUnsub = false },
        title = { Text("Se désabonner ?") },
        text = { Text("Les épisodes téléchargés et la progression de ce podcast seront supprimés.") },
        confirmButton = {
            TextButton(onClick = {
                confirmUnsub = false
                container.appScope.launch { container.podcasts.unsubscribe(podcastId); onUnsubscribed() }
            }) { Text("Se désabonner") }
        },
        dismissButton = { TextButton(onClick = { confirmUnsub = false }) { Text("Annuler") } },
    )
}

@Composable
private fun FilterToggle(label: String, selected: Boolean, onChange: (Boolean) -> Unit) {
    FilterChip(
        selected = selected,
        onClick = { onChange(!selected) },
        label = { Text(label) },
        leadingIcon = if (selected) { { Icon(Icons.Filled.Check, null, Modifier.size(18.dp)) } } else null,
    )
}

/** Spec 03 AC9 — « Téléchargés » : fichier présent ; « Non lus » : pas terminé (un épisode commencé reste). */
fun filterEpisodes(list: List<EpisodeEntity>, onlyDownloaded: Boolean, onlyUnplayed: Boolean): List<EpisodeEntity> =
    if (!onlyDownloaded && !onlyUnplayed) list
    else list.filter { (!onlyDownloaded || it.downloadState == DownloadState.DONE) && (!onlyUnplayed || !it.completed) }

/** Spec 07 — surcharges par podcast (null = réglage global). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PodcastSettingsScreen(container: AppContainer, podcastId: Long, onBack: () -> Unit) {
    val podcast by remember(podcastId) { container.podcasts.observePodcast(podcastId) }.collectAsStateWithLifecycle(null)
    val settings by remember { container.settings.settings }.collectAsStateWithLifecycle(Settings())
    val p = podcast ?: return
    fun save(transform: (PodcastEntity) -> PodcastEntity) {
        container.appScope.launch { container.podcasts.updatePodcast(transform(p)) }
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Réglages · ${p.title}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour") } },
        )
        Column(Modifier.verticalScroll(rememberScrollState())) {
            OverrideRow(
                title = "Vitesse", override = p.speedOverride, global = settings.defaultSpeed,
                range = Settings.MIN_SPEED..Settings.MAX_SPEED, steps = 24, format = Format::speed,
                onChange = { v -> save { it.copy(speedOverride = v?.let { x -> (Math.round(x * 10) / 10f) }) } },
            )
            OverrideRow(
                title = "Sauter les premières secondes", override = p.skipIntroSecOverride?.toFloat(), global = settings.skipIntroSec.toFloat(),
                range = 0f..Settings.MAX_SKIP_INTRO_OUTRO.toFloat(), steps = 59, format = { "${it.toInt()} s" },
                onChange = { v -> save { it.copy(skipIntroSecOverride = v?.toInt()) } },
            )
            OverrideRow(
                title = "Sauter les dernières secondes", override = p.skipOutroSecOverride?.toFloat(), global = settings.skipOutroSec.toFloat(),
                range = 0f..Settings.MAX_SKIP_INTRO_OUTRO.toFloat(), steps = 59, format = { "${it.toInt()} s" },
                onChange = { v -> save { it.copy(skipOutroSecOverride = v?.toInt()) } },
            )
            OverrideRow(
                title = "Volume", override = p.volumeDbOverride?.toFloat(), global = settings.volumeDb.toFloat(),
                range = Settings.MIN_VOLUME_DB.toFloat()..Settings.MAX_VOLUME_DB.toFloat(),
                steps = Settings.MAX_VOLUME_DB - Settings.MIN_VOLUME_DB - 1, format = { Format.db(it.toInt()) },
                onChange = { v -> save { it.copy(volumeDbOverride = v?.toInt()) } },
            )
            SwitchRow("Téléchargement automatique", "Télécharger les nouveaux épisodes", p.autoDownload) { v -> save { it.copy(autoDownload = v) } }
        }
    }
}
