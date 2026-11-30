package com.podcastmbab.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.DownloadForOffline
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.podcastmbab.AppContainer
import com.podcastmbab.player.PlayerEvent
import com.podcastmbab.ui.downloads.DownloadsScreen
import com.podcastmbab.ui.episode.EpisodeScreen
import com.podcastmbab.ui.library.InboxScreen
import com.podcastmbab.ui.library.LibraryScreen
import com.podcastmbab.ui.player.MiniPlayer
import com.podcastmbab.ui.player.PlayerScreen
import com.podcastmbab.ui.podcast.PodcastScreen
import com.podcastmbab.ui.podcast.PodcastSettingsScreen
import com.podcastmbab.ui.search.FeedPreviewScreen
import com.podcastmbab.ui.search.SearchScreen
import com.podcastmbab.ui.settings.SettingsScreen
import java.net.URLDecoder
import java.net.URLEncoder

object Routes {
    const val LIBRARY = "library"
    const val INBOX = "inbox"
    const val SEARCH = "search"
    const val DOWNLOADS = "downloads"
    const val SETTINGS = "settings"
    const val PLAYER = "player"
    const val AD_LIBRARY = "adlibrary"
    const val ANALYSES = "analyses"
    fun podcast(id: Long) = "podcast/$id"
    fun podcastSettings(id: Long) = "podcast/$id/settings"
    fun episode(id: Long) = "episode/$id"
    fun preview(feedUrl: String, artwork: String?) =
        "preview?feed=${URLEncoder.encode(feedUrl, "UTF-8")}&art=${URLEncoder.encode(artwork ?: "", "UTF-8")}"
}

private data class Tab(val route: String, val label: String, val icon: ImageVector)

private val tabs = listOf(
    Tab(Routes.LIBRARY, "Bibliothèque", Icons.Filled.GridView),
    Tab(Routes.INBOX, "Nouveautés", Icons.AutoMirrored.Filled.List),
    Tab(Routes.DOWNLOADS, "Téléchargés", Icons.Filled.DownloadForOffline),
    Tab(Routes.ANALYSES, "Analyses", Icons.Filled.Insights),
    Tab(Routes.SEARCH, "Recherche", Icons.Filled.Search),
    Tab(Routes.SETTINGS, "Réglages", Icons.Filled.Settings),
)

@Composable
fun PodcastMbabRoot(container: AppContainer) {
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route
    val playerState by container.player.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

    // Événements du service : « Intro sautée · Annuler » (spec 08 AC4)
    LaunchedEffect(Unit) {
        container.playback.events.collect { e ->
            when (e) {
                is PlayerEvent.IntroSkipped -> {
                    val r = snackbar.showSnackbar(
                        "Intro sautée (${(e.toMs - e.fromMs) / 1000} s)", actionLabel = "Annuler",
                        duration = SnackbarDuration.Short,
                    )
                    if (r == SnackbarResult.ActionPerformed) container.player.seekTo(e.fromMs)
                }
                is PlayerEvent.OutroSkipped -> snackbar.showSnackbar("Fin d'épisode sautée", duration = SnackbarDuration.Short)
                is PlayerEvent.AdSkipped -> {
                    // Spec 09 : « Annuler » ramène au début de la pub, qui ne sera plus sautée dans cette écoute.
                    val r = snackbar.showSnackbar(
                        "Pub sautée (${Format.clock(e.toMs - e.startMs)})", actionLabel = "Annuler",
                        duration = SnackbarDuration.Short,
                    )
                    if (r == SnackbarResult.ActionPerformed) container.player.seekTo(e.startMs)
                }
                is PlayerEvent.Error -> snackbar.showSnackbar(e.message)
            }
        }
    }

    // Rapport du dernier plantage, s'il y en a un (CrashReporter)
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var crash by remember { androidx.compose.runtime.mutableStateOf(com.podcastmbab.CrashReporter.read(ctx)) }
    crash?.let { report ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { },
            title = { Text("L'app a planté la dernière fois") },
            text = {
                Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                    Text("Envoie ce rapport pour qu'on corrige le bug :", style = androidx.compose.material3.MaterialTheme.typography.bodyMedium)
                    Text(report.take(4000), style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND)
                        .setType("text/plain")
                        .putExtra(android.content.Intent.EXTRA_SUBJECT, "Plantage podcastmbab")
                        .putExtra(android.content.Intent.EXTRA_TEXT, report)
                    ctx.startActivity(android.content.Intent.createChooser(send, "Partager le rapport"))
                    com.podcastmbab.CrashReporter.clear(ctx); crash = null
                }) { Text("Partager") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { com.podcastmbab.CrashReporter.clear(ctx); crash = null }) { Text("Ignorer") }
            },
        )
    }

    // Spec 09 étape 3 : proposer l'analyse des pubs pour chaque abonnement (une fois).
    val pendingInit by remember { container.db.podcastDao().observePendingAdInit() }.collectAsStateWithLifecycle(emptyList())
    pendingInit.firstOrNull()?.let { p -> AdInitDialog(container, p) }

    val showChrome = route != Routes.PLAYER
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (showChrome) Column {
                MiniPlayer(container, playerState) { nav.navigate(Routes.PLAYER) }
                NavigationBar {
                    tabs.forEach { tab ->
                        NavigationBarItem(
                            selected = backStack?.destination?.hierarchy?.any { it.route == tab.route } == true,
                            onClick = {
                                nav.navigate(tab.route) {
                                    popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(tab.icon, null) },
                            label = { Text(tab.label, maxLines = 1) },
                            alwaysShowLabel = false, // 6 onglets : seul le libellé de l'onglet actif s'affiche
                        )
                    }
                }
            }
        },
    ) { padding ->
        NavHost(nav, startDestination = Routes.LIBRARY, modifier = Modifier.padding(padding)) {
            composable(Routes.LIBRARY) {
                LibraryScreen(container, onOpenPodcast = { nav.navigate(Routes.podcast(it)) }, onOpenEpisode = { nav.navigate(Routes.episode(it)) })
            }
            composable(Routes.INBOX) {
                InboxScreen(container, playerState, onOpenEpisode = { nav.navigate(Routes.episode(it)) })
            }
            composable(Routes.DOWNLOADS) {
                DownloadsScreen(container, playerState, onOpenEpisode = { nav.navigate(Routes.episode(it)) })
            }
            composable(Routes.SEARCH) {
                SearchScreen(container, onPreview = { feed, art -> nav.navigate(Routes.preview(feed, art)) }, onOpenPodcast = { nav.navigate(Routes.podcast(it)) })
            }
            composable(Routes.SETTINGS) { SettingsScreen(container, onOpenAdLibrary = { nav.navigate(Routes.AD_LIBRARY) }) }
            composable(Routes.ANALYSES) {
                com.podcastmbab.ui.ads.AnalysesScreen(
                    container,
                    onOpenEpisode = { nav.navigate(Routes.episode(it)) },
                    onOpenAdLibrary = { nav.navigate(Routes.AD_LIBRARY) },
                )
            }
            composable(Routes.AD_LIBRARY) { com.podcastmbab.ui.ads.AdLibraryScreen(container, onBack = { nav.popBackStack() }) }
            composable(
                "preview?feed={feed}&art={art}",
                arguments = listOf(navArgument("feed") { type = NavType.StringType }, navArgument("art") { type = NavType.StringType; defaultValue = "" }),
            ) { entry ->
                val feed = URLDecoder.decode(entry.arguments?.getString("feed").orEmpty(), "UTF-8")
                val art = URLDecoder.decode(entry.arguments?.getString("art").orEmpty(), "UTF-8").ifEmpty { null }
                FeedPreviewScreen(container, feed, art, onBack = { nav.popBackStack() }, onSubscribed = { id ->
                    nav.navigate(Routes.podcast(id)) { popUpTo(Routes.SEARCH) }
                })
            }
            composable("podcast/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
                val id = entry.arguments!!.getLong("id")
                PodcastScreen(
                    container, id, playerState,
                    onBack = { nav.popBackStack() },
                    onOpenEpisode = { nav.navigate(Routes.episode(it)) },
                    onOpenSettings = { nav.navigate(Routes.podcastSettings(id)) },
                    onUnsubscribed = { nav.popBackStack() },
                )
            }
            composable("podcast/{id}/settings", arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
                PodcastSettingsScreen(container, entry.arguments!!.getLong("id"), onBack = { nav.popBackStack() })
            }
            composable("episode/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
                EpisodeScreen(
                    container, entry.arguments!!.getLong("id"), playerState,
                    onBack = { nav.popBackStack() },
                    onOpenPodcast = { nav.navigate(Routes.podcast(it)) },
                    onOpenPlayer = { nav.navigate(Routes.PLAYER) },
                )
            }
            composable(Routes.PLAYER) {
                PlayerScreen(container, playerState, onBack = { nav.popBackStack() }, onOpenEpisode = { nav.navigate(Routes.episode(it)) })
            }
        }
    }
}

/** Spec 09 étape 3 : « Analyser les pubs de ce podcast ? » à l'abonnement. */
@Composable
private fun AdInitDialog(container: AppContainer, podcast: com.podcastmbab.data.db.PodcastEntity) {
    var sizeMb by remember(podcast.id) { androidx.compose.runtime.mutableStateOf<Long?>(null) }
    LaunchedEffect(podcast.id) {
        val eps = container.db.episodeDao().getRecent(podcast.id, com.podcastmbab.data.repo.AdBootstrapWorker.EPISODES)
        // ~128 kbit/s = 16 Ko/s
        sizeMb = eps.sumOf { it.durationMs } / 1000 * 16 / 1024
    }
    fun answer(accept: Boolean) {
        container.appScope.launch {
            container.db.podcastDao().setAdInit(
                podcast.id,
                if (accept) com.podcastmbab.data.db.PodcastEntity.AD_INIT_ACCEPTED else com.podcastmbab.data.db.PodcastEntity.AD_INIT_DECLINED,
            )
            if (accept) container.downloads.enqueueBootstrap(podcast.id)
        }
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { },
        title = { Text("Analyser les pubs de « ${podcast.title} » ?") },
        text = {
            Text(
                "L'app télécharge les ${com.podcastmbab.data.repo.AdBootstrapWorker.EPISODES} derniers épisodes" +
                    (sizeMb?.let { " (environ $it Mo)" } ?: "") +
                    " et les compare pour repérer dès maintenant les pubs qui reviennent d'un épisode à l'autre. " +
                    "Les fichiers vont ensuite dans la corbeille d'analyse (2 au plus)."
            )
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { answer(true) }) { Text("Analyser") } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = { answer(false) }) { Text("Non merci") } },
    )
}
