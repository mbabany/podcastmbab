package com.podcastmbab.ui.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.podcastmbab.AppContainer
import com.podcastmbab.data.remote.ITunesPodcast
import com.podcastmbab.ui.components.Artwork
import com.podcastmbab.ui.components.CenteredMessage
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException

data class SearchState(
    val query: String = "",
    val loading: Boolean = false,
    val results: List<ITunesPodcast> = emptyList(),
    val error: String? = null,
    val searched: Boolean = false,
)

@OptIn(FlowPreview::class)
class SearchViewModel(private val c: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(SearchState())
    val state: StateFlow<SearchState> = _state

    val subscribedFeeds = c.podcasts.observeSubscribedFeeds().map { it.toSet() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    private val queries = MutableStateFlow("")

    init {
        viewModelScope.launch {
            queries.debounce(400).distinctUntilChanged().collect { q -> search(q) }
        }
    }

    fun onQuery(q: String) {
        _state.update { it.copy(query = q) }
        queries.value = q
    }

    fun retry() = viewModelScope.launch { search(_state.value.query) }

    private suspend fun search(q: String) {
        val t = q.trim()
        if (t.length < 2 || t.startsWith("http://") || t.startsWith("https://")) {
            _state.update { it.copy(results = emptyList(), loading = false, error = null, searched = false) }
            return
        }
        _state.update { it.copy(loading = true, error = null) }
        try {
            val r = c.itunes.search(t)
            _state.update { it.copy(results = r, loading = false, searched = true) }
        } catch (e: IOException) {
            _state.update { it.copy(loading = false, error = "Pas de connexion") }
        } catch (e: Exception) {
            _state.update { it.copy(loading = false, error = "Erreur : ${e.message}") }
        }
    }
}

/** Spec 02. */
@Composable
fun SearchScreen(container: AppContainer, onPreview: (feedUrl: String, artwork: String?) -> Unit, onOpenPodcast: (Long) -> Unit) {
    val vm: SearchViewModel = viewModel { SearchViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val subscribed by vm.subscribedFeeds.collectAsStateWithLifecycle()
    val isUrl = state.query.trim().let { it.startsWith("http://") || it.startsWith("https://") }

    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = state.query,
            onValueChange = vm::onQuery,
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            placeholder = { Text("Podcast, auteur ou URL de flux RSS") },
            leadingIcon = { Icon(Icons.Filled.Search, null) },
            trailingIcon = {
                if (state.query.isNotEmpty()) IconButton(onClick = { vm.onQuery("") }) { Icon(Icons.Filled.Clear, "Effacer") }
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { if (isUrl) onPreview(state.query.trim(), null) }),
        )
        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())

        when {
            isUrl -> CenteredMessage("Flux RSS détecté") {
                Button(onClick = { onPreview(state.query.trim(), null) }) { Text("Ouvrir le flux") }
            }
            state.error != null -> CenteredMessage(state.error!!) {
                Button(onClick = { vm.retry() }) { Text("Réessayer") }
            }
            state.searched && state.results.isEmpty() -> CenteredMessage("Aucun résultat")
            !state.searched -> CenteredMessage("Cherchez un podcast par son nom ou son auteur, ou collez l'URL de son flux RSS.")
        }

        LazyColumn(Modifier.fillMaxSize()) {
            items(state.results, key = { it.collectionId }) { p ->
                val feed = p.feedUrl!!
                val art = p.artworkUrl600 ?: p.artworkUrl100
                val isSubscribed = feed in subscribed
                Row(
                    Modifier.fillMaxWidth().clickable { onPreview(feed, art) }.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Artwork(art, 56.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(p.collectionName, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            listOfNotNull(p.artistName, p.primaryGenreName, "${p.trackCount} épisodes".takeIf { p.trackCount > 0 }).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    SubscribeButton(container, feed, art, isSubscribed, onOpenPodcast)
                }
            }
        }
    }
}

@Composable
fun SubscribeButton(container: AppContainer, feedUrl: String, artwork: String?, isSubscribed: Boolean, onSubscribed: (Long) -> Unit) {
    if (isSubscribed) {
        FilledTonalButton(onClick = {
            container.appScope.launch { container.db.podcastDao().getByFeed(feedUrl)?.let { onSubscribed(it.id) } }
        }) {
            Icon(Icons.Filled.Check, null)
            Spacer(Modifier.width(4.dp))
            Text("Abonné")
        }
    } else {
        Button(onClick = {
            container.appScope.launch { runCatching { container.podcasts.subscribe(feedUrl, artwork) } }
        }) { Text("S'abonner") }
    }
}
