package com.podcastmbab.ui.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.podcastmbab.AppContainer
import com.podcastmbab.data.remote.DescriptionTimestamps
import com.podcastmbab.data.remote.ParsedFeed
import com.podcastmbab.ui.Format
import com.podcastmbab.ui.components.Artwork
import com.podcastmbab.ui.components.CenteredMessage
import kotlinx.coroutines.launch

/** Aperçu d'un flux avant abonnement (spec 02). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedPreviewScreen(container: AppContainer, feedUrl: String, artwork: String?, onBack: () -> Unit, onSubscribed: (Long) -> Unit) {
    var feed by remember { mutableStateOf<ParsedFeed?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var subscribing by remember { mutableStateOf(false) }

    LaunchedEffect(feedUrl) {
        container.db.podcastDao().getByFeed(feedUrl)?.let { onSubscribed(it.id); return@LaunchedEffect }
        runCatching { container.podcasts.fetchFeed(feedUrl).first }
            .onSuccess { feed = it }
            .onFailure { error = "Flux illisible (${it.message})" }
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(feed?.title ?: "Aperçu", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour") } },
        )
        val f = feed
        when {
            error != null -> CenteredMessage(error!!)
            f == null -> Row(Modifier.fillMaxWidth().padding(32.dp), horizontalArrangement = Arrangement.Center) { CircularProgressIndicator() }
            else -> LazyColumn(Modifier.fillMaxSize()) {
                item {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Artwork(f.imageUrl ?: artwork, 96.dp)
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text(f.title, style = MaterialTheme.typography.titleMedium)
                            Text(f.author, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.padding(4.dp))
                            Button(enabled = !subscribing, onClick = {
                                subscribing = true
                                container.appScope.launch {
                                    runCatching { container.podcasts.subscribe(feedUrl, artwork) }
                                        .onSuccess(onSubscribed)
                                        .onFailure { error = "Abonnement impossible (${it.message})"; subscribing = false }
                                }
                            }) { Text(if (subscribing) "Abonnement…" else "S'abonner") }
                        }
                    }
                    Text(
                        DescriptionTimestamps.htmlToLines(f.description).joinToString("\n").trim(),
                        modifier = Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium,
                        maxLines = 6, overflow = TextOverflow.Ellipsis,
                    )
                    HorizontalDivider(Modifier.padding(top = 12.dp))
                    Text("Derniers épisodes", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(16.dp))
                }
                items(f.episodes.take(10)) { e ->
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Text(
                            listOf(Format.date(e.pubDate), if (e.durationMs > 0) Format.minutes(e.durationMs) else "").filter { it.isNotEmpty() }.joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(e.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
