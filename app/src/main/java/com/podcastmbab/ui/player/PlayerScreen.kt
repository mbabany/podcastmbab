package com.podcastmbab.ui.player

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.podcastmbab.AppContainer
import com.podcastmbab.data.db.ChapterEntity
import com.podcastmbab.data.db.EpisodeWithPodcast
import com.podcastmbab.data.remote.ChapterUtils
import com.podcastmbab.data.repo.Settings
import com.podcastmbab.player.PlayerUiState
import com.podcastmbab.player.SleepTimer
import com.podcastmbab.ui.Format
import com.podcastmbab.ui.components.Artwork
import com.podcastmbab.ui.episode.currentChapterIndex
import com.podcastmbab.ui.theme.AdSegmentColor
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/** Lecteur plein écran (spec 05 + vue chapitres spec 06). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(container: AppContainer, state: PlayerUiState, onBack: () -> Unit, onOpenEpisode: (Long) -> Unit) {
    val id = state.episodeId
    val ewp by remember(id) { if (id != null) container.podcasts.observeEpisode(id) else flowOf(null) }.collectAsStateWithLifecycle(null)
    val chapters by remember(id) { if (id != null) container.chapters.observe(id) else flowOf(emptyList()) }.collectAsStateWithLifecycle(emptyList())
    // Spec 09 — segments de pub, pub probable sous la tête de lecture, marquage manuel
    val segments by remember(id) { if (id != null) container.db.adDao().observeSegments(id) else flowOf(emptyList()) }.collectAsStateWithLifecycle(emptyList())
    val adOffer by container.playback.adOffer.collectAsStateWithLifecycle()
    var markStart by remember(id) { mutableStateOf<Long?>(null) }
    val settings by remember { container.settings.settings }.collectAsStateWithLifecycle(Settings())
    val sleep by container.playback.sleepTimer.collectAsStateWithLifecycle()

    var showChapters by remember { mutableStateOf(false) }
    var showSpeed by remember { mutableStateOf(false) }
    var showBoost by remember { mutableStateOf(false) }
    var showSleep by remember { mutableStateOf(false) }

    val data = ewp
    Column(
        Modifier.fillMaxSize().padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Filled.KeyboardArrowDown, "Réduire") }
            Text(
                data?.podcast?.title ?: "", Modifier.weight(1f), textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(48.dp))
        }
        if (data == null) {
            Spacer(Modifier.weight(1f))
            Text("Aucun épisode en cours", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.weight(1f))
            return@Column
        }
        val e = data.episode
        val duration = state.durationMs.takeIf { it > 0 } ?: e.durationMs
        val starts = chapters.map { it.startMs }
        val chapterIdx = currentChapterIndex(chapters, state.positionMs)
        val chapter = chapters.getOrNull(chapterIdx)

        Spacer(Modifier.weight(0.5f))
        // Image du chapitre à la place de la pochette si elle existe (spec 06)
        Crossfade(targetState = chapter?.imageUrl ?: e.imageUrl ?: data.podcast.artworkUrl, label = "art") { url ->
            AsyncImage(
                model = url, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().widthIn(max = 360.dp).aspectRatio(1f).clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            )
        }
        Spacer(Modifier.height(20.dp))
        Text(
            e.title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, maxLines = 2,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.clickable { onOpenEpisode(e.id) },
        )
        if (chapter != null) {
            Text(
                "§ ${chapterIdx + 1} · ${chapter.title}",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp).clickable { showChapters = true },
            )
        }
        Spacer(Modifier.height(16.dp))

        val settingsNow = settings
        val isLocal = e.localPath != null || e.streamPath != null
        SeekBar(
            positionMs = state.positionMs, durationMs = duration, bufferedMs = state.bufferedMs,
            chapters = chapters, onSeek = container.player::seekTo,
            ads = segments.filter { it.enabled }.mapNotNull { s -> adZoneFor(s, settingsNow, isLocal) },
        )
        Row(Modifier.fillMaxWidth()) {
            Text(Format.clock(state.positionMs), style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.weight(1f))
            Text(Format.remaining(state.positionMs, duration, state.speed), style = MaterialTheme.typography.labelMedium)
        }
        Spacer(Modifier.height(12.dp))

        // Pub probable (à confirmer) sous la tête de lecture
        val offerSeg = adOffer?.let { o -> segments.firstOrNull { it.id == o.id } }
        if (adOffer != null && offerSeg != null) {
            val o = adOffer!!
            androidx.compose.material3.Card(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Text("Pub probable · ${Format.clock(o.endMs - o.startMs)}", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Bloc identique dans plusieurs épisodes. Ta réponse s'applique à tous les épisodes.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { container.player.seekTo(o.endMs) }) { Text("Passer") }
                        TextButton(onClick = {
                            container.appScope.launch { o.fingerprintId?.let { container.ads.confirm(it, isAd = true) } }
                            container.player.seekTo(o.endMs)
                        }) { Text("C'est une pub") }
                        TextButton(onClick = { container.appScope.launch { container.ads.keepSegment(offerSeg) } }) { Text("Garder") }
                    }
                }
            }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            IconButton(enabled = starts.isNotEmpty(), onClick = {
                ChapterUtils.previousTarget(starts, state.positionMs)?.let(container.player::seekTo)
            }) { Icon(Icons.Filled.SkipPrevious, "Chapitre précédent") }
            SkipButton(settings.skipBackSec, forward = false) { container.player.seekBack() }
            FilledIconButton(
                onClick = container.player::togglePlayPause, modifier = Modifier.size(72.dp),
                colors = IconButtonDefaults.filledIconButtonColors(),
            ) {
                Icon(if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, "Lecture / pause", Modifier.size(40.dp))
            }
            SkipButton(settings.skipForwardSec, forward = true) { container.player.seekForward() }
            IconButton(enabled = ChapterUtils.nextTarget(starts, state.positionMs) != null, onClick = {
                ChapterUtils.nextTarget(starts, state.positionMs)?.let(container.player::seekTo)
            }) { Icon(Icons.Filled.SkipNext, "Chapitre suivant") }
        }
        Spacer(Modifier.height(16.dp))

        Row(
            Modifier.fillMaxWidth().horizontalScroll(androidx.compose.foundation.rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        ) {
            AssistChip(onClick = { showSpeed = true }, label = { Text(Format.speed(state.speed)) }, leadingIcon = { Icon(Icons.Filled.Speed, null) })
            AssistChip(
                onClick = { showBoost = true },
                label = { Text(settings.volumeFor(data.podcast).let { if (it == 0) "Volume" else Format.db(it) }) },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.VolumeUp, null) },
            )
            if (chapters.isNotEmpty()) AssistChip(
                onClick = { showChapters = true }, label = { Text("Chapitres") },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.List, null) },
            )
            // Marquage manuel d'une pub : « Pub » au début, « Fin » à la fin (spec 09)
            AssistChip(
                onClick = {
                    val start = markStart
                    val pos = state.positionMs
                    if (start == null) markStart = pos
                    else {
                        markStart = null
                        if (pos > start + 3_000) container.appScope.launch {
                            container.db.adDao().insertSegments(
                                listOf(com.podcastmbab.data.db.AdSegmentEntity(episodeId = e.id, startMs = start, endMs = pos, source = com.podcastmbab.data.db.AdSource.MANUAL))
                            )
                            runCatching { container.ads.learnManual(e.id, start, pos) }
                        }
                    }
                },
                label = { Text(markStart?.let { "Fin pub (${Format.clock(state.positionMs - it)})" } ?: "Pub") },
                leadingIcon = { Icon(Icons.Filled.Flag, null) },
            )
            Box {
                AssistChip(
                    onClick = { showSleep = true },
                    label = { Text(sleepLabel(sleep)) },
                    leadingIcon = { Icon(Icons.Filled.Bedtime, null) },
                )
                DropdownMenu(expanded = showSleep, onDismissRequest = { showSleep = false }) {
                    listOf(15, 30, 45, 60).forEach { min ->
                        DropdownMenuItem(text = { Text("$min min") }, onClick = {
                            showSleep = false
                            container.playback.setSleepTimer(SleepTimer(endsAtElapsedMs = android.os.SystemClock.elapsedRealtime() + min * 60_000L))
                        })
                    }
                    DropdownMenuItem(text = { Text("Fin de l'épisode") }, onClick = {
                        showSleep = false; container.playback.setSleepTimer(SleepTimer(endOfEpisode = true))
                    })
                    if (sleep != null) DropdownMenuItem(text = { Text("Désactiver") }, onClick = {
                        showSleep = false; container.playback.setSleepTimer(null)
                    })
                }
            }
        }
        Spacer(Modifier.weight(1f))

        if (showChapters) {
            ModalBottomSheet(onDismissRequest = { showChapters = false }, sheetState = rememberModalBottomSheetState()) {
                Text("Chapitres", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 16.dp))
                ChapterList(chapters, chapterIdx, Modifier.padding(horizontal = 16.dp), onSelect = {
                    container.player.seekTo(it.startMs)
                    showChapters = false
                })
                Spacer(Modifier.height(24.dp))
            }
        }
        if (showSpeed) SpeedDialog(container, data, settings, state.speed) { showSpeed = false }
        if (showBoost) VolumeDialog(container, data, settings) { showBoost = false }
    }
}

private fun sleepLabel(t: SleepTimer?): String = when {
    t == null -> "Minuterie"
    t.endOfEpisode -> "Fin d'ép."
    t.endsAtElapsedMs != null -> {
        val left = (t.endsAtElapsedMs - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0)
        "${(left / 60_000) + 1} min"
    }
    else -> "Minuterie"
}

@Composable
private fun SkipButton(seconds: Int, forward: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(56.dp)) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                Icons.Filled.Replay, if (forward) "Avancer de $seconds s" else "Reculer de $seconds s",
                Modifier.size(40.dp).graphicsLayer { if (forward) scaleX = -1f },
            )
            Text("$seconds", fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 3.dp))
        }
    }
}

/** Zone de pub affichée sur la barre : [auto] = sautée automatiquement, sinon à confirmer. */
data class AdZoneUi(val startMs: Long, val endMs: Long, val auto: Boolean)

/** Même règle que le service : segments « comparaison / empreinte » valables seulement pour le fichier téléchargé. */
fun adZoneFor(s: com.podcastmbab.data.db.AdSegmentEntity, settings: Settings, isLocal: Boolean): AdZoneUi? {
    val auto = when (s.source) {
        com.podcastmbab.data.db.AdSource.CHAPTER -> if (settings.skipAdChapters) true else return null
        com.podcastmbab.data.db.AdSource.MANUAL -> true
        com.podcastmbab.data.db.AdSource.DAI, com.podcastmbab.data.db.AdSource.FINGERPRINT, com.podcastmbab.data.db.AdSource.AUDIO -> if (!isLocal) return null else s.confidence >= 0.8f
        else -> false
    }
    return AdZoneUi(s.startMs, s.endMs, auto)
}

/** Barre de progression avec repères de chapitres (spec 06) et zones de pub (spec 09). */
@Composable
fun SeekBar(
    positionMs: Long, durationMs: Long, bufferedMs: Long, chapters: List<ChapterEntity>, onSeek: (Long) -> Unit,
    ads: List<AdZoneUi> = emptyList(),
) {
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    val primary = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.surfaceVariant
    val buffered = MaterialTheme.colorScheme.outlineVariant
    val tick = MaterialTheme.colorScheme.onSurface
    val fraction = dragFraction ?: if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f

    Canvas(
        Modifier.fillMaxWidth().height(36.dp)
            .pointerInput(durationMs) {
                detectTapGestures { o -> if (durationMs > 0) onSeek((o.x / size.width * durationMs).toLong().coerceIn(0, durationMs)) }
            }
            .pointerInput(durationMs) {
                detectHorizontalDragGestures(
                    onDragStart = { o -> dragFraction = (o.x / size.width).coerceIn(0f, 1f) },
                    onDragEnd = {
                        dragFraction?.let { if (durationMs > 0) onSeek((it * durationMs).toLong()) }
                        dragFraction = null
                    },
                    onDragCancel = { dragFraction = null },
                    onHorizontalDrag = { change, _ -> dragFraction = (change.position.x / size.width).coerceIn(0f, 1f) },
                )
            },
    ) {
        val cy = size.height / 2
        val h = 4.dp.toPx()
        drawLine(track, Offset(0f, cy), Offset(size.width, cy), strokeWidth = h)
        if (durationMs > 0) {
            drawLine(buffered, Offset(0f, cy), Offset(size.width * (bufferedMs.toFloat() / durationMs).coerceIn(0f, 1f), cy), strokeWidth = h)
        }
        drawLine(primary, Offset(0f, cy), Offset(size.width * fraction, cy), strokeWidth = h)
        // Zones de pub : orange plein = sautée, orange pâle = à confirmer
        if (durationMs > 0) ads.forEach { z ->
            drawLine(
                if (z.auto) AdSegmentColor else AdSegmentColor.copy(alpha = 0.4f),
                Offset(size.width * z.startMs / durationMs, cy), Offset(size.width * z.endMs.coerceAtMost(durationMs) / durationMs, cy),
                strokeWidth = h * 1.6f,
            )
        }
        if (durationMs > 0) chapters.drop(1).forEach { c ->
            val x = size.width * c.startMs / durationMs
            drawLine(tick, Offset(x, cy - 6.dp.toPx()), Offset(x, cy + 6.dp.toPx()), strokeWidth = 1.5.dp.toPx())
        }
        drawCircle(primary, radius = if (dragFraction != null) 10.dp.toPx() else 7.dp.toPx(), center = Offset(size.width * fraction, cy))
    }
    // Aperçu du temps pendant le glissement
    dragFraction?.let {
        Text(Format.clock((it * durationMs).toLong()), style = MaterialTheme.typography.labelLarge, color = primary)
    }
}

/** Liste des chapitres (bottom sheet du lecteur et page épisode) — spec 06 AC7. */
@Composable
fun ChapterList(chapters: List<ChapterEntity>, currentIndex: Int, modifier: Modifier = Modifier, onSelect: (ChapterEntity) -> Unit) {
    val uriHandler = LocalUriHandler.current
    val listState = rememberLazyListState()
    LaunchedEffect(currentIndex) { if (currentIndex > 2) listState.animateScrollToItem(currentIndex - 2) }
    LazyColumn(modifier.heightIn(max = 480.dp), state = listState) {
        itemsIndexed(chapters, key = { _, c -> c.id }) { i, c ->
            val current = i == currentIndex
            Row(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (current) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface)
                    .clickable { onSelect(c) }
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (c.imageUrl != null) {
                    Artwork(c.imageUrl, 40.dp, corner = 6.dp)
                    Spacer(Modifier.width(10.dp))
                } else {
                    Box(
                        Modifier.size(28.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center,
                    ) { Text("${i + 1}", style = MaterialTheme.typography.labelMedium) }
                    Spacer(Modifier.width(10.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        c.title, style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (current) FontWeight.Bold else FontWeight.Normal, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = if (c.isAd) AdSegmentColor else MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        "${Format.clock(c.startMs)} · ${Format.minutes(c.endMs - c.startMs)}" + if (c.isAd) " · pub" else "",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                c.url?.let { url ->
                    IconButton(onClick = { runCatching { uriHandler.openUri(url) } }) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, "Ouvrir le lien du chapitre")
                    }
                }
            }
        }
    }
}

@Composable
private fun SpeedDialog(container: AppContainer, data: EpisodeWithPodcast, settings: Settings, current: Float, onDismiss: () -> Unit) {
    var speed by remember { mutableFloatStateOf(current) }
    var onlyThisPodcast by remember { mutableStateOf(data.podcast.speedOverride != null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Vitesse · ${Format.speed(speed)}") },
        text = {
            Column {
                Slider(value = speed, onValueChange = { speed = Math.round(it * 10) / 10f }, valueRange = Settings.MIN_SPEED..Settings.MAX_SPEED, steps = 24)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(1.0f, 1.2f, 1.5f, 1.8f, 2.0f).forEach { v ->
                        TextButton(onClick = { speed = v }) { Text(Format.speed(v)) }
                    }
                }
                Row(Modifier.clickable { onlyThisPodcast = !onlyThisPodcast }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(onlyThisPodcast, { onlyThisPodcast = it })
                    Text("Seulement pour « ${data.podcast.title} »", maxLines = 2)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                container.appScope.launch {
                    if (onlyThisPodcast) {
                        container.podcasts.updatePodcast(data.podcast.copy(speedOverride = speed))
                    } else {
                        if (data.podcast.speedOverride != null) container.podcasts.updatePodcast(data.podcast.copy(speedOverride = null))
                        container.settings.update { it.copy(defaultSpeed = speed) }
                    }
                }
                onDismiss()
            }) { Text("OK") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } },
    )
}

/** Volume -15..+15 dB, global ou pour ce podcast seulement (spec 05). */
@Composable
private fun VolumeDialog(container: AppContainer, data: EpisodeWithPodcast, settings: Settings, onDismiss: () -> Unit) {
    var db by remember { mutableFloatStateOf(settings.volumeFor(data.podcast).toFloat()) }
    var onlyThisPodcast by remember { mutableStateOf(data.podcast.volumeDbOverride != null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Volume · ${Format.db(db.toInt())}") },
        text = {
            Column {
                Slider(
                    value = db, onValueChange = { db = it },
                    valueRange = Settings.MIN_VOLUME_DB.toFloat()..Settings.MAX_VOLUME_DB.toFloat(),
                    steps = Settings.MAX_VOLUME_DB - Settings.MIN_VOLUME_DB - 1,
                )
                Row {
                    Text("Plus bas", style = MaterialTheme.typography.labelSmall)
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { db = 0f }) { Text("0 dB") }
                    Spacer(Modifier.weight(1f))
                    Text("Amplifié", style = MaterialTheme.typography.labelSmall)
                }
                Row(Modifier.clickable { onlyThisPodcast = !onlyThisPodcast }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(onlyThisPodcast, { onlyThisPodcast = it })
                    Text("Seulement pour « ${data.podcast.title} »", maxLines = 2)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val v = db.toInt()
                container.appScope.launch {
                    if (onlyThisPodcast) {
                        container.podcasts.updatePodcast(data.podcast.copy(volumeDbOverride = v))
                    } else {
                        if (data.podcast.volumeDbOverride != null) container.podcasts.updatePodcast(data.podcast.copy(volumeDbOverride = null))
                        container.settings.update { it.copy(volumeDb = v) }
                    }
                }
                onDismiss()
            }) { Text("OK") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } },
    )
}

/** Mini-lecteur persistant (spec 05). Sans lecture en cours, propose de reprendre le dernier épisode entamé. */
@Composable
fun MiniPlayer(container: AppContainer, state: PlayerUiState, onOpen: () -> Unit) {
    val inProgress by remember { container.podcasts.observeInProgress() }.collectAsStateWithLifecycle(emptyList())
    val id = state.episodeId ?: inProgress.firstOrNull()?.episode?.id ?: return
    val ewp by remember(id) { container.podcasts.observeEpisode(id) }.collectAsStateWithLifecycle(null)
    val data = ewp ?: return
    val active = state.episodeId == id
    val duration = if (active && state.durationMs > 0) state.durationMs else data.episode.durationMs
    val position = if (active) state.positionMs else data.episode.positionMs

    Column(Modifier.background(MaterialTheme.colorScheme.surfaceContainer)) {
        LinearProgressIndicator(
            progress = { if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f },
            modifier = Modifier.fillMaxWidth().height(2.dp),
        )
        Row(
            Modifier.fillMaxWidth().clickable { if (active) onOpen() else { container.player.play(id); onOpen() } }
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Artwork(data.episode.imageUrl ?: data.podcast.artworkUrl, 44.dp, corner = 6.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(data.episode.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (active) data.podcast.title else "Reprendre · ${Format.remaining(position, duration, 1f)}",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                )
            }
            if (active) IconButton(onClick = container.player::seekBack) {
                Icon(Icons.Filled.Replay, "Reculer")
            }
            IconButton(onClick = { if (active) container.player.togglePlayPause() else container.player.play(id) }) {
                Icon(if (active && state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, "Lecture / pause")
            }
        }
    }
}
