package com.podcastmbab.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.podcastmbab.AppContainer
import com.podcastmbab.data.repo.Settings
import com.podcastmbab.ui.Format
import kotlinx.coroutines.launch

/** Spec 07 — réglages globaux. */
@Composable
fun SettingsScreen(container: AppContainer, onOpenAdLibrary: () -> Unit = {}) {
    val s by remember { container.settings.settings }.collectAsStateWithLifecycle(Settings())
    fun update(t: (Settings) -> Settings) { container.appScope.launch { container.settings.update(t) } }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Text("Réglages", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(16.dp))

        Section("Lecture")
        ChoiceRow("Avancer de", s.skipForwardSec, Settings.SKIP_STEPS, { "$it s" }) { v -> update { it.copy(skipForwardSec = v) } }
        ChoiceRow("Reculer de", s.skipBackSec, Settings.SKIP_STEPS, { "$it s" }) { v -> update { it.copy(skipBackSec = v) } }
        SwitchRow("Boutons des écouteurs", "Suivant / précédent = avancer / reculer", s.headsetNextPrevAsSkip) { v -> update { it.copy(headsetNextPrevAsSkip = v) } }
        SliderRow("Vitesse par défaut", s.defaultSpeed, Settings.MIN_SPEED..Settings.MAX_SPEED, 24, Format::speed) { v ->
            update { it.copy(defaultSpeed = Math.round(v * 10) / 10f) }
        }
        SliderRow(
            "Volume", s.volumeDb.toFloat(), Settings.MIN_VOLUME_DB.toFloat()..Settings.MAX_VOLUME_DB.toFloat(),
            Settings.MAX_VOLUME_DB - Settings.MIN_VOLUME_DB - 1, { Format.db(it.toInt()) },
        ) { v -> update { it.copy(volumeDb = v.toInt()) } }
        SwitchRow("Normaliser les voix", "Compresse les écarts de volume (Android 9+)", s.normalizeVoices) { v -> update { it.copy(normalizeVoices = v) } }
        SliderRow("Reculer à la reprise", s.rewindOnResumeSec.toFloat(), 0f..10f, 9, { "${it.toInt()} s (après 5 min de pause)" }) { v ->
            update { it.copy(rewindOnResumeSec = v.toInt()) }
        }
        SwitchRow("Enchaîner l'épisode suivant", "Lire la suite de la file d'attente", s.autoPlayNext) { v -> update { it.copy(autoPlayNext = v) } }

        Section("Saut automatique")
        SliderRow("Sauter les N premières secondes", s.skipIntroSec.toFloat(), 0f..Settings.MAX_SKIP_INTRO_OUTRO.toFloat(), 59, { if (it < 1) "Désactivé" else "${it.toInt()} s" }) { v ->
            update { it.copy(skipIntroSec = v.toInt()) }
        }
        SliderRow("Sauter les N dernières secondes", s.skipOutroSec.toFloat(), 0f..Settings.MAX_SKIP_INTRO_OUTRO.toFloat(), 59, { if (it < 1) "Désactivé" else "${it.toInt()} s" }) { v ->
            update { it.copy(skipOutroSec = v.toInt()) }
        }
        Text(
            "Valeurs modifiables par podcast depuis l'icône ⚙ de sa page.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )

        Section("Téléchargements")
        SwitchRow("Wi-Fi uniquement", null, s.wifiOnlyDownloads) { v -> update { it.copy(wifiOnlyDownloads = v) } }
        SwitchRow("Supprimer les épisodes écoutés", "24 h après la fin d'écoute", s.autoDeletePlayed) { v -> update { it.copy(autoDeletePlayed = v) } }
        ChoiceRow("Rafraîchir les flux toutes les", s.refreshIntervalH, Settings.REFRESH_INTERVALS, { "$it h" }) { v -> update { it.copy(refreshIntervalH = v) } }

        Section("Sauvegarde")
        BackupSection(container)

        Section("Pubs")
        SwitchRow(
            "Version sans pubs insérées",
            "Quand l'hébergeur le permet (Simplecast : 99% Invisible, This American Life, Dunc'd On…). S'applique aux prochains téléchargements et lectures.",
            s.stripInsertedAds,
        ) { v -> update { it.copy(stripInsertedAds = v) } }
        SwitchRow(
            "Contourner les intermédiaires de mesure",
            "Va directement chez l'hébergeur sans passer par Podtrac, Podsights, Chartable…",
            s.skipTrackingPrefixes,
        ) { v -> update { it.copy(skipTrackingPrefixes = v) } }
        SwitchRow(
            "Comparer avec un second téléchargement",
            "Pour les hébergeurs à pubs dynamiques (Megaphone, Art19…) : les zones différentes sont des pubs.",
            s.compareSecondDownload,
        ) { v -> update { it.copy(compareSecondDownload = v) } }
        SwitchRow(
            "Streaming analysé",
            "En streaming, l'épisode est capturé en entier pendant l'écoute pour en sauter les pubs (Megaphone, Art19…).",
            s.analyzeWhileStreaming,
        ) { v -> update { it.copy(analyzeWhileStreaming = v) } }
        SwitchRow(
            "Autoriser en données mobiles",
            "Second téléchargement et analyse à l'abonnement aussi en 4G/5G.",
            s.compareOnMobileData,
        ) { v -> update { it.copy(compareOnMobileData = v) } }
        SwitchRow(
            "Garder pour l'analyse",
            "Les 2 derniers épisodes supprimés de chaque podcast restent cachés pour reconnaître les pubs qui reviennent.",
            s.keepForAnalysis,
        ) { v -> update { it.copy(keepForAnalysis = v) } }
        SliderRow(
            "Bloc commun = pub à partir de", s.sharedAdMinSec.toFloat(), 5f..90f, 16,
            { "${it.toInt()} s (en dessous : générique)" },
        ) { v -> update { it.copy(sharedAdMinSec = v.toInt()) } }
        SwitchRow(
            "Empreinte du son",
            "Reconnaît une pub réencodée d'un épisode à l'autre (pubs enregistrées intégrées à l'épisode). Décode l'audio sur le téléphone, en arrière-plan.",
            s.audioFingerprint,
        ) { v -> update { it.copy(audioFingerprint = v) } }
        SwitchRow("Sauter les chapitres « pub »", "Chapitres intitulés pub, sponsor, ad…", s.skipAdChapters) { v -> update { it.copy(skipAdChapters = v) } }
        SwitchRow("Son au saut d'une pub", "Petit bip discret quand une pub est sautée.", s.adSkipSound) { v -> update { it.copy(adSkipSound = v) } }
        com.podcastmbab.ui.ads.BackgroundAnalysisCard(container)
        val unknown by remember { container.db.adDao().observeUnknownCount() }.collectAsStateWithLifecycle(0)
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onOpenAdLibrary).padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Bibliothèque de pubs", style = MaterialTheme.typography.bodyLarge)
                Text(
                    if (unknown > 0) "$unknown bloc(s) à confirmer : pub ou générique ?" else "Pubs et génériques reconnus, corbeille d'analyse",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (unknown > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text("›", style = MaterialTheme.typography.titleLarge)
        }
    }
}

@Composable
fun Section(title: String) {
    HorizontalDivider(Modifier.padding(top = 8.dp))
    Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp))
}

@Composable
fun SwitchRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** Slider borné (spec 07 AC3) ; la valeur n'est enregistrée qu'au relâchement. */
@Composable
fun SliderRow(
    title: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int,
    format: (Float) -> String, enabled: Boolean = true, onChange: (Float) -> Unit,
) {
    var dragging by remember { mutableStateOf(false) }
    var local by remember { mutableFloatStateOf(value) }
    val shown = if (dragging) local else value
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row {
            Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(format(shown), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = shown, enabled = enabled,
            onValueChange = { dragging = true; local = it },
            onValueChangeFinished = { dragging = false; onChange(local) },
            valueRange = range, steps = steps,
        )
    }
}

@Composable
fun <T> ChoiceRow(title: String, value: T, choices: List<T>, format: (T) -> String, onChange: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable { open = true }.padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Column {
            Text(format(value), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                choices.forEach { c ->
                    DropdownMenuItem(text = { Text(format(c)) }, onClick = { open = false; onChange(c) })
                }
            }
        }
    }
}

/** Ligne de surcharge par podcast : interrupteur « réglage global » + slider. */
@Composable
fun OverrideRow(
    title: String, override: Float?, global: Float, range: ClosedFloatingPointRange<Float>, steps: Int,
    format: (Float) -> String, onChange: (Float?) -> Unit,
) {
    Column {
        SwitchRow(title, "Utiliser le réglage global (${format(global)})", override == null) { useGlobal ->
            onChange(if (useGlobal) null else global)
        }
        if (override != null) SliderRow("", override, range, steps, format) { onChange(it) }
    }
}

/** Spec 11 — export / import manuel des données (abonnements, progression, réglages). */
@Composable
private fun BackupSection(container: AppContainer) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var message by remember { mutableStateOf<String?>(null) }
    val exportLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        container.appScope.launch {
            message = runCatching {
                val text = container.backup.exportJson()
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    ctx.contentResolver.openOutputStream(uri)!!.use { it.write(text.toByteArray()) }
                }
                "Sauvegarde exportée."
            }.getOrElse { "Échec de l'export : ${it.message}" }
        }
    }
    val importLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        message = "Import en cours…"
        container.appScope.launch {
            message = runCatching {
                val text = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
                }
                val r = container.backup.importJson(text)
                "Importé : ${r.podcasts} podcasts, ${r.episodes} épisodes avec progression."
            }.getOrElse { "Échec de l'import : ${it.message}" }
        }
    }
    Column(Modifier.padding(horizontal = 16.dp)) {
        Text(
            "Tes abonnements, ta progression et tes réglages sont conservés quand tu installes une nouvelle version par-dessus. " +
                "Avant de désinstaller ou de changer de téléphone, exporte-les dans un fichier.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
            androidx.compose.material3.OutlinedButton(onClick = { exportLauncher.launch("podcastmbab-sauvegarde.json") }) { Text("Exporter") }
            androidx.compose.material3.OutlinedButton(onClick = { importLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) }) { Text("Importer") }
        }
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
    }
}
