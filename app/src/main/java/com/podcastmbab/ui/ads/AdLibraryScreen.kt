package com.podcastmbab.ui.ads

import android.media.MediaPlayer
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.podcastmbab.AppContainer
import com.podcastmbab.data.db.AdFingerprintEntity
import com.podcastmbab.data.db.FingerprintStatus
import com.podcastmbab.ui.Format
import com.podcastmbab.ui.components.CenteredMessage
import com.podcastmbab.ui.theme.AdSegmentColor
import kotlinx.coroutines.launch
import java.io.File

/**
 * Spec 09 étape 3 — bibliothèque d'empreintes : écouter chaque bloc récurrent et dire « pub » ou « générique »,
 * corbeille d'analyse (fichiers gardés après suppression), remise à zéro.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdLibraryScreen(container: AppContainer, onBack: () -> Unit) {
    val fps by remember { container.db.adDao().observeFingerprints() }.collectAsStateWithLifecycle(emptyList())
    val kept by remember { container.db.episodeDao().observeAllAnalysisKept() }.collectAsStateWithLifecycle(emptyList())
    val podcasts by remember { container.podcasts.observeSubscriptions() }.collectAsStateWithLifecycle(emptyList())
    val titles = podcasts.associate { it.id to it.title }
    val ctx = LocalContext.current
    var playingId by remember { mutableStateOf<Long?>(null) }
    val mp = remember { arrayOfNulls<MediaPlayer>(1) }
    var confirmPurge by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }

    fun stop() { runCatching { mp[0]?.release() }; mp[0] = null; playingId = null }
    fun play(fp: AdFingerprintEntity) {
        stop()
        val path = fp.clipPath?.takeIf { File(it).exists() } ?: return
        mp[0] = MediaPlayer().apply {
            setDataSource(path)
            setOnCompletionListener { stop() }
            prepare()
            start()
        }
        playingId = fp.id
    }
    DisposableEffect(Unit) { onDispose { stop() } }

    val keptBytes = kept.sumOf { e -> e.analysisPath?.let { File(it).length() } ?: 0L }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Bibliothèque de pubs") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour") } },
        )
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        "Blocs audio identiques retrouvés dans plusieurs épisodes, ou pubs prouvées par comparaison. " +
                            "Par défaut : 20 s ou plus = pub (sautée), moins = générique (gardé) — réglable dans Réglages › Pubs. " +
                            "Ton choix s'applique à tous les épisodes.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(enabled = kept.isNotEmpty(), onClick = { confirmPurge = true }) {
                            Text("Corbeille : ${kept.size} · ${Formatter.formatShortFileSize(ctx, keptBytes)}")
                        }
                        OutlinedButton(enabled = fps.isNotEmpty(), onClick = { confirmReset = true }) { Text("Réinitialiser") }
                    }
                }
                HorizontalDivider()
            }
            if (fps.isEmpty()) item {
                CenteredMessage("Bibliothèque vide. Elle se remplit à chaque épisode téléchargé, ou avec l'analyse proposée à l'abonnement.")
            }
            items(fps, key = { it.id }) { fp ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(enabled = fp.clipPath != null, onClick = { if (playingId == fp.id) stop() else runCatching { play(fp) } }) {
                        Icon(if (playingId == fp.id) Icons.Filled.Stop else Icons.Filled.PlayArrow, "Écouter")
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            "${Format.clock(fp.durationMs)} · vu ${fp.occurrences} fois" + (fp.podcastId?.let { titles[it] }?.let { " · $it" } ?: ""),
                            style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                        )
                        Text(
                            when (fp.status) {
                                FingerprintStatus.UNKNOWN -> "à confirmer"
                                FingerprintStatus.AD -> if (fp.origin == "dai") "pub (insérée dynamiquement)" else "pub"
                                FingerprintStatus.JINGLE -> "générique / à garder"
                            } + " · vu le ${Format.date(fp.lastSeenAt)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = when (fp.status) {
                                FingerprintStatus.UNKNOWN -> MaterialTheme.colorScheme.primary
                                FingerprintStatus.AD -> AdSegmentColor
                                FingerprintStatus.JINGLE -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    if (fp.status != FingerprintStatus.AD) TextButton(onClick = {
                        container.appScope.launch { container.ads.confirm(fp.id, isAd = true) }
                    }) { Text("Pub") }
                    if (fp.status != FingerprintStatus.JINGLE) TextButton(onClick = {
                        container.appScope.launch { container.ads.confirm(fp.id, isAd = false) }
                    }) { Text("Garder") }
                }
            }
        }
    }

    if (confirmPurge) AlertDialog(
        onDismissRequest = { confirmPurge = false },
        title = { Text("Vider la corbeille d'analyse ?") },
        text = { Text("Les ${kept.size} fichiers audio gardés sont supprimés définitivement. Les empreintes et la bibliothèque restent.") },
        confirmButton = { TextButton(onClick = { confirmPurge = false; container.appScope.launch { container.downloads.purgeAnalysis() } }) { Text("Vider") } },
        dismissButton = { TextButton(onClick = { confirmPurge = false }) { Text("Annuler") } },
    )
    if (confirmReset) AlertDialog(
        onDismissRequest = { confirmReset = false },
        title = { Text("Réinitialiser la bibliothèque ?") },
        text = { Text("Toutes les pubs et génériques appris sont oubliés. Les pubs trouvées par comparaison et les chapitres restent.") },
        confirmButton = { TextButton(onClick = { confirmReset = false; container.appScope.launch { container.ads.resetLibrary() } }) { Text("Réinitialiser") } },
        dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Annuler") } },
    )
}
