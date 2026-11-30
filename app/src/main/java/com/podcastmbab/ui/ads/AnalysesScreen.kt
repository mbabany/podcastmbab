package com.podcastmbab.ui.ads

import android.text.format.Formatter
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
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.podcastmbab.AppContainer
import com.podcastmbab.data.db.AdSource
import com.podcastmbab.data.db.FingerprintStatus
import com.podcastmbab.data.db.LogTotals
import com.podcastmbab.data.db.PodcastEntity
import com.podcastmbab.data.repo.DownloadRepository
import com.podcastmbab.ui.Format
import com.podcastmbab.ui.theme.AdSegmentColor
import kotlinx.coroutines.launch
import java.io.File
import java.text.DateFormat
import java.util.Date

/** Onglet Analyses (spec 09) : analyses en cours, statistiques, méthodes par podcast, historique. */
@Composable
fun AnalysesScreen(container: AppContainer, onOpenEpisode: (Long) -> Unit, onOpenAdLibrary: () -> Unit) {
    val ctx = LocalContext.current
    val adDao = container.db.adDao()
    val running by remember { container.db.episodeDao().observeAnalysesInProgress() }.collectAsStateWithLifecycle(emptyList())
    val captures by container.streams.progress.collectAsStateWithLifecycle()
    val bootstraps by remember { WorkManager.getInstance(ctx).getWorkInfosByTagFlow(DownloadRepository.BOOTSTRAP_TAG) }
        .collectAsStateWithLifecycle(emptyList())
    val podcasts by remember { container.podcasts.observeSubscriptions() }.collectAsStateWithLifecycle(emptyList())
    val totals by remember { adDao.observeLogTotals() }.collectAsStateWithLifecycle(LogTotals(0, 0, 0, 0))
    val bySource by remember { adDao.observeSourceStats() }.collectAsStateWithLifecycle(emptyList())
    val byPodcast by remember { adDao.observePodcastStats() }.collectAsStateWithLifecycle(emptyList())
    val statuses by remember { adDao.observeStatusCounts() }.collectAsStateWithLifecycle(emptyList())
    val logs by remember { adDao.observeLogs() }.collectAsStateWithLifecycle(emptyList())
    val kept by remember { container.db.episodeDao().observeAllAnalysisKept() }.collectAsStateWithLifecycle(emptyList())
    val titles = podcasts.associate { it.id to it.title }

    // Hébergeur de chaque podcast (d'après son dernier épisode)
    var hosts by remember { mutableStateOf(emptyMap<Long, String>()) }
    LaunchedEffect(podcasts.map { it.id }) {
        hosts = podcasts.associate { p ->
            p.id to (container.db.episodeDao().getRecent(p.id, 1).firstOrNull()?.let { container.ads.hostOf(it.audioUrl) } ?: "?")
        }
    }
    // Noms des épisodes capturés en streaming
    var captureTitles by remember { mutableStateOf(emptyMap<Long, String>()) }
    LaunchedEffect(captures.keys) {
        captureTitles = captures.keys.associateWith { id -> container.db.episodeDao().get(id)?.title ?: "Épisode $id" }
    }

    // Raison réelle de l'attente de chaque analyse (file d'attente, réseau, Wi-Fi)
    val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java)
    val online = cm?.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    val unmetered = online && cm?.isActiveNetworkMetered == false
    val settingsNow by container.settings.settings.collectAsStateWithLifecycle(null)
    fun queueLabel(episodeId: Long): String {
        val st = settingsNow ?: return "dans la file"
        val compare = st.compareSecondDownload && container.downloads.wantsCompare(episodeId)
        return when {
            compare && !online -> "en attente de réseau (comparaison)"
            compare && !st.compareOnMobileData && !unmetered -> "en attente du Wi-Fi (comparaison en données mobiles désactivée)"
            else -> "dans la file (une analyse à la fois)"
        }
    }
    fun waitLabel(w: WorkInfo?): String = when {
        w == null -> "dans la file"
        w.state == WorkInfo.State.RUNNING -> "dans la file (une analyse à la fois)"
        w.constraints.requiredNetworkType == androidx.work.NetworkType.UNMETERED && !unmetered ->
            if (online) "en attente du Wi-Fi (comparaison en données mobiles désactivée)" else "en attente de réseau"
        w.constraints.requiredNetworkType != androidx.work.NetworkType.NOT_REQUIRED && !online -> "en attente de réseau"
        else -> "dans la file"
    }
    val runningNow = running.filter { it.episode.adAnalysis == com.podcastmbab.data.db.AdAnalysisState.RUNNING }
    val queued = running.filter { it.episode.adAnalysis != com.podcastmbab.data.db.AdAnalysisState.RUNNING }
    val shownQueue = queued.take(MAX_QUEUE_SHOWN)

    val steps by container.ads.progress.steps.collectAsStateWithLifecycle()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var confirmCancelAll by remember { mutableStateOf(false) }

    val activeCaptures = captures.filter { !it.value.done && it.value.error == null }
    val activeBoots = bootstraps.filter { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }

    if (confirmCancelAll) androidx.compose.material3.AlertDialog(
        onDismissRequest = { confirmCancelAll = false },
        title = { Text("Annuler toutes les analyses ?") },
        text = { Text("${running.size} analyse(s) et ${activeBoots.size} initialisation(s). Elles ne seront pas relancées automatiquement ; « Analyser » les relance pour un podcast.") },
        confirmButton = { TextButton(onClick = { confirmCancelAll = false; scope.launch { container.downloads.cancelAllAnalyses() } }) { Text("Tout annuler") } },
        dismissButton = { TextButton(onClick = { confirmCancelAll = false }) { Text("Non") } },
    )

    LazyColumn(Modifier.fillMaxSize()) {
        item { Text("Analyses", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(16.dp)) }

        // ---------------------------------------------------------------- En cours
        item {
            Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Header("En cours") }
                if (running.isNotEmpty() || activeBoots.isNotEmpty()) TextButton(onClick = { confirmCancelAll = true }) { Text("Tout annuler") }
            }
        }
        // Spec 09 AC20 : analyse au premier plan, sinon ralentie / en pause hors de l'app
        item { BackgroundAnalysisCard(container) }
        if (running.isEmpty() && activeCaptures.isEmpty() && activeBoots.isEmpty()) item {
            Muted("Aucune analyse en cours.")
        }
        items(activeCaptures.entries.toList(), key = { "cap${it.key}" }) { (id, p) ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                Text("Streaming analysé · ${captureTitles[id] ?: ""}", style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (p.total > 0) LinearProgressIndicator(progress = { p.written.toFloat() / p.total }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                Muted(
                    Formatter.formatShortFileSize(ctx, p.written) + (if (p.total > 0) " / " + Formatter.formatShortFileSize(ctx, p.total) else "") +
                        " reçus — la bibliothèque s'applique dès 3 Mo, l'analyse complète à la fin",
                    padding = false,
                )
            }
        }
        items(activeBoots, key = { it.id.toString() }) { w ->
            val pid = w.tags.firstNotNullOfOrNull { t -> t.removePrefix("${DownloadRepository.BOOTSTRAP_TAG}-").takeIf { it != t }?.toLongOrNull() }
            val step = pid?.let { steps[com.podcastmbab.ads.AnalysisProgress.boot(it)] }
            AnalysisItem(
                title = "Initialisation · ${pid?.let { titles[it] } ?: "podcast"}",
                status = if (w.state == WorkInfo.State.RUNNING) step?.label ?: "3 derniers épisodes : téléchargement et comparaison entre eux…"
                else waitLabel(w).replaceFirstChar { it.uppercase() },
                step = step,
                onCancel = { if (pid != null) container.downloads.cancelBootstrap(pid) else WorkManager.getInstance(ctx).cancelWorkById(w.id) },
            )
        }
        items(runningNow + shownQueue, key = { "ep${it.episode.id}" }) { ewp ->
            val isRunning = ewp.episode.adAnalysis == com.podcastmbab.data.db.AdAnalysisState.RUNNING
            val step = steps[com.podcastmbab.ads.AnalysisProgress.ep(ewp.episode.id)]
            AnalysisItem(
                title = ewp.episode.title,
                status = "${ewp.podcast.title} · " + if (isRunning) step?.label ?: "analyse en cours" else queueLabel(ewp.episode.id),
                step = if (isRunning) step else null,
                onCancel = { scope.launch { container.downloads.cancelAnalysis(ewp.episode.id) } },
            )
        }
        if (queued.size > shownQueue.size) item {
            Muted("… et ${queued.size - shownQueue.size} autre(s) dans la file (une analyse à la fois)")
        }

        // ---------------------------------------------------------------- Statistiques
        item {
            Header("Statistiques")
            val totalAd = bySource.sumOf { it.totalMs }
            val counts = statuses.associate { it.status to it.count }
            val keptBytes = kept.sumOf { e -> e.analysisPath?.let { File(it).length() } ?: 0L }
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Stat("Pubs repérées", "${bySource.sumOf { it.count }} · ${Format.minutes(totalAd)}")
                    for (s in bySource.sortedByDescending { it.totalMs }) {
                        Stat("   ${sourceLabel(s.source)}", "${s.count} · ${Format.minutes(s.totalMs)}")
                    }
                    Stat("Analyses effectuées", "${totals.analyses} (dont ${totals.compared} par comparaison)")
                    Stat("Données pour comparer", Formatter.formatShortFileSize(ctx, totals.compareBytes))
                    Stat("Temps de calcul", Format.clock(totals.tookMs))
                    Stat(
                        "Bibliothèque",
                        "${counts[FingerprintStatus.AD] ?: 0} pubs · ${counts[FingerprintStatus.JINGLE] ?: 0} génériques" +
                            ((counts[FingerprintStatus.UNKNOWN] ?: 0).takeIf { it > 0 }?.let { " · $it à confirmer" } ?: ""),
                    )
                    Stat("Corbeille d'analyse", "${kept.size} fichier(s) · ${Formatter.formatShortFileSize(ctx, keptBytes)}")
                    TextButton(onClick = onOpenAdLibrary) { Text("Ouvrir la bibliothèque de pubs") }
                }
            }
        }

        // ---------------------------------------------------------------- Par podcast
        item { Header("Par podcast") }
        val stats = byPodcast.associateBy { it.podcastId }
        items(podcasts, key = { "p${it.id}" }) { p ->
            val host = hosts[p.id] ?: "?"
            val st = stats[p.id]
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Muted("Hébergeur : $host · ${methodFor(host)}", padding = false)
                        Muted(
                            if (st == null) "Aucune pub repérée pour l'instant"
                            else "${st.count} pub(s) sur ${st.episodes} épisode(s) · ${Format.minutes(st.totalMs)}",
                            padding = false,
                        )
                    }
                    TextButton(onClick = {
                        container.appScope.launch {
                            container.db.podcastDao().setAdInit(p.id, PodcastEntity.AD_INIT_ACCEPTED)
                            container.downloads.enqueueBootstrap(p.id)
                        }
                    }) { Text("Analyser") }
                }
            }
        }

        // ---------------------------------------------------------------- Méthodes
        item {
            Header("Méthodes")
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Method("Version sans pubs", "Simplecast : l'app demande l'épisode sans les paramètres de la régie. Aucune pub insérée, rien à analyser.")
                Method("Comparaison", "Un second téléchargement avec un autre client : ce qui n'existe que dans une version est une pub insérée (Megaphone, Art19…).")
                Method("Bibliothèque", "Blocs audio identiques à l'octet d'un épisode à l'autre : au-dessus du seuil (20 s par défaut) = pub, en dessous = générique. Reconnus ensuite sur un seul téléchargement.")
                Method("Empreinte du son", "Même son, fichier différent : une pub enregistrée puis réencodée avec chaque épisode (ex. Zach Lowe, 2:10). L'audio est décodé sur le téléphone ; les passages de 10 s ou plus qui reviennent d'un épisode à l'autre entrent dans la bibliothèque.")
                Method("Streaming analysé", "La version écoutée est capturée entièrement : bibliothèque dès les premières minutes, comparaison à la fin.")
                Method("Chapitres et marquage", "Chapitres intitulés « pub » ou « sponsor », et pubs marquées à la main dans le lecteur.")
            }
        }

        // ---------------------------------------------------------------- Historique
        item { Header("Historique") }
        if (logs.isEmpty()) item { Muted("Aucune analyse pour l'instant.") }
        items(logs, key = { "log${it.log.id}" }) { l ->
            val log = l.log
            val ep = l.episode
            Column(
                Modifier.fillMaxWidth()
                    .then(if (ep != null) Modifier.padding(0.dp) else Modifier)
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                Row {
                    Text(
                        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(log.at)),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(kindLabel(log.kind), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                }
                Text(
                    ep?.title ?: "Épisode supprimé", style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = if (ep != null) Modifier.padding(0.dp) else Modifier,
                )
                val parts = buildList {
                    add(log.host)
                    if (log.cleanVersion && log.note == null) add("version sans pubs")
                    if (log.compared) add("comparée (${Formatter.formatShortFileSize(ctx, log.compareBytes)})")
                    if (log.daiZones > 0) add("${log.daiZones} pub(s) insérée(s)")
                    if (log.libraryMatches > 0) add("${log.libraryMatches} reconnue(s)")
                    if (log.newFingerprints > 0) add("${log.newFingerprints} nouveau(x) bloc(s)")
                    add("${Format.minutes(log.adMs)} sautées")
                    add("${log.tookMs / 1000.0} s")
                }
                Muted(parts.joinToString(" · "), padding = false)
                log.note?.let { Muted(it, padding = false) }
                log.error?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
                if (ep != null) TextButton(onClick = { onOpenEpisode(ep.id) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                    Text("Voir les pubs de l'épisode")
                }
            }
            HorizontalDivider(Modifier.padding(horizontal = 16.dp))
        }
        item { Spacer(Modifier.padding(16.dp)) }
    }
}

private fun sourceLabel(s: AdSource) = when (s) {
    AdSource.DAI -> "par comparaison"
    AdSource.FINGERPRINT -> "par la bibliothèque"
    AdSource.AUDIO -> "par l'empreinte du son"
    AdSource.CHAPTER -> "chapitres"
    AdSource.MANUAL -> "marquées à la main"
    AdSource.TRANSCRIPT -> "transcription"
    AdSource.MODEL -> "modèle"
}

private fun kindLabel(k: String) = when (k) {
    "download" -> "téléchargement"
    "stream" -> "streaming analysé"
    "bootstrap" -> "initialisation"
    "partial" -> "début du streaming"
    else -> k
}

private fun methodFor(host: String) = when (host) {
    "simplecast" -> "version sans pubs"
    "megaphone", "art19", "acast", "omny", "spotify" -> "comparaison + bibliothèque"
    else -> "bibliothèque + chapitres"
}

@Composable
private fun Header(text: String) {
    Text(
        text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 6.dp),
    )
}

@Composable
private fun Muted(text: String, padding: Boolean = true) {
    Text(
        text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = if (padding) Modifier.padding(horizontal = 16.dp) else Modifier,
    )
}

@Composable
private fun Stat(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, color = AdSegmentColor)
    }
}

@Composable
private fun Method(title: String, text: String) {
    Column {
        Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private const val MAX_QUEUE_SHOWN = 15

/** Une analyse en cours ou en file : titre, étape, barre de progression (octets ou %), bouton Annuler. Spec 09 AC19. */
@Composable
fun AnalysisItem(title: String, status: String, step: com.podcastmbab.ads.AnalysisProgress.Step?, onCancel: () -> Unit) {
    val ctx = LocalContext.current
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Muted(status, padding = false)
            val f = step?.fraction
            if (step != null) {
                if (f != null) LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                else LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                if (step.bytes) Muted(
                    Formatter.formatShortFileSize(ctx, step.done) + (if (step.total > 0) " / " + Formatter.formatShortFileSize(ctx, step.total) else ""),
                    padding = false,
                ) else if (f != null) Muted("${(f * 100).toInt()} %", padding = false)
            }
        }
        TextButton(onClick = onCancel) { Text("Annuler") }
    }
}

/**
 * Spec 09 AC20 — état de l'analyse en arrière-plan, toujours visible (onglet Analyses, Réglages › Pubs) :
 * exemption d'optimisation batterie, mode de la file (premier plan ou tâche ordinaire), réglage HONOR.
 */
@Composable
fun BackgroundAnalysisCard(container: AppContainer) {
    val ctx = LocalContext.current
    val runner by container.analysisQueue.runner.collectAsStateWithLifecycle()
    var exempt by remember { mutableStateOf(com.podcastmbab.data.repo.isBatteryExempt(ctx)) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        exempt = com.podcastmbab.data.repo.isBatteryExempt(ctx)
        onPauseOrDispose { }
    }
    fun open(vararg intents: android.content.Intent) {
        for (i in intents) if (runCatching { ctx.startActivity(i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
    }
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text("Analyse en arrière-plan", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                if (exempt) "✓ Optimisation de batterie désactivée pour l'app : l'analyse peut démarrer et continuer hors de l'app."
                else "Optimisation de batterie active : hors de l'app, Android ralentit ou met en pause l'analyse (sauf si elle a démarré app ouverte).",
                style = MaterialTheme.typography.bodySmall,
                color = if (exempt) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
            )
            Text(
                when (runner) {
                    "service" -> "En ce moment : analyse au premier plan (notification « Analyse des pubs »)."
                    "worker" -> "En ce moment : tâche ordinaire, plus lente hors de l'app. Ouvrir l'app la passe au premier plan."
                    else -> "En ce moment : aucune analyse en file."
                },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "Sur HONOR, en plus : Paramètres › Batterie › Lancement d'applications › podcastmbab › Gérer manuellement, tout activer.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            Row {
                if (!exempt) TextButton(onClick = {
                    open(
                        android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:${ctx.packageName}")),
                        android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                    )
                }) { Text("Autoriser") }
                TextButton(onClick = {
                    open(
                        // Gestionnaire de lancement HONOR / Huawei, sinon fiche de l'app
                        android.content.Intent().setClassName("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
                        android.content.Intent().setClassName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
                        android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${ctx.packageName}")),
                    )
                }) { Text("Lancement d'applications") }
            }
        }
    }
}
