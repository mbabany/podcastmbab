package com.podcastmbab.player

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import android.os.Bundle
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.podcastmbab.MainActivity
import com.podcastmbab.PodcastMbabApp
import com.podcastmbab.data.db.AdSegmentEntity
import com.podcastmbab.data.db.AdSource
import com.podcastmbab.data.db.EpisodeEntity
import com.podcastmbab.data.db.PodcastEntity
import com.podcastmbab.data.repo.Settings
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * Spec 05 — lecture en arrière-plan. Le service est la source de vérité de la position (décision D2)
 * et applique les sauts automatiques (D3).
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private val scope = MainScope()
    private val container get() = (application as PodcastMbabApp).container
    private val episodeDao get() = container.db.episodeDao()

    private lateinit var exo: ExoPlayer
    private lateinit var player: Player
    private var session: MediaSession? = null
    private val effects = AudioEffects()

    private var settings = Settings()
    private var currentEpisode: EpisodeEntity? = null
    private var currentPodcast: PodcastEntity? = null
    private var podcastJob: Job? = null

    /** mediaId dont la position de départ a déjà été calculée dans onSetMediaItems. */
    private var resolvedStartFor: String? = null
    private var lastKnownPositionMs = 0L
    private var lastSavedAt = 0L
    private var msPlayedSinceUserSeek = Long.MAX_VALUE / 2
    private var outroHandledFor: Long? = null

    // Spec 09 — segments de pub de l'épisode en cours
    private var rawSegments: List<AdSegmentEntity> = emptyList()
    private var adSpans: List<SkipEngine.AdSpan> = emptyList()
    private val adHandled = HashSet<Long>()
    private var adJob: Job? = null
    private var ownSeekTarget: Long? = null
    /** Départ explicite (timestamp, « Écouter » une pub) : la pub qui le contient n'est pas sautée. */
    private var explicitStartMs: Long? = null
    /** Spec 05 AC9 — échecs de lecture successifs par épisode (remis à zéro dès que la lecture est prête). */
    private val failures = HashMap<String, Int>()

    override fun onCreate() {
        super.onCreate()
        // Spec 09 : URI « pmcache:// » = capture de streaming lue pendant son téléchargement.
        val upstream = androidx.media3.datasource.DefaultDataSource.Factory(this)
        val dataSourceFactory = androidx.media3.datasource.DataSource.Factory {
            SchemeSwitchingDataSource(upstream.createDataSource(), CaptureDataSource(container.streams))
        }
        exo = ExoPlayer.Builder(this)
            .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(dataSourceFactory))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true) // AC7
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        player = object : ForwardingPlayer(exo) {
            override fun seekForward() = skipBy(settings.skipForwardSec * 1000L)
            override fun seekBack() = skipBy(-settings.skipBackSec * 1000L)
            override fun getSeekForwardIncrement() = settings.skipForwardSec * 1000L
            override fun getSeekBackIncrement() = settings.skipBackSec * 1000L
        }

        val sessionActivity = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, player)
            .setCallback(SessionCallback())
            .setSessionActivity(sessionActivity)
            .setCustomLayout(skipButtons())
            .build()

        exo.addListener(PlayerListener())
        effects.attach(exo.audioSessionId)

        scope.launch {
            container.settings.settings.collect { s ->
                val skipsChanged = s.skipBackSec != settings.skipBackSec || s.skipForwardSec != settings.skipForwardSec
                settings = s
                if (skipsChanged) session?.setCustomLayout(skipButtons())
                rebuildAdSpans()
                updatePauseAtEnd()
                applySpeed()
                applyVolume()
            }
        }
        scope.launch { container.playback.sleepTimer.collect { updatePauseAtEnd() } }
        scope.launch {
            while (isActive) {
                delay(TICK_MS)
                tick()
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        saveNow()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        runBlocking { saveNowSuspend() }
        effects.release()
        session?.release()
        session = null
        exo.release()
        scope.cancel()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- Actions

    private fun skipBy(deltaMs: Long) {
        val dur = exo.duration.takeIf { it != C.TIME_UNSET } ?: 0
        exo.seekTo(SkipEngine.seekBy(exo.currentPosition, deltaMs, dur))
    }

    /**
     * Boutons −Y s / +X s du mini-lecteur système (notification, écran de verrouillage, Bluetooth).
     * Ce sont des commandes personnalisées : comme « précédent / suivant » ne sont pas proposés
     * (voir onConnect), Android 13+ les place dans ces deux emplacements.
     */
    private fun skipButtons(): List<CommandButton> = listOf(
        CommandButton.Builder(backIcon(settings.skipBackSec))
            .setSessionCommand(CMD_SKIP_BACK)
            .setDisplayName("Reculer de ${settings.skipBackSec} s")
            .build(),
        CommandButton.Builder(forwardIcon(settings.skipForwardSec))
            .setSessionCommand(CMD_SKIP_FORWARD)
            .setDisplayName("Avancer de ${settings.skipForwardSec} s")
            .build(),
    )

    private fun backIcon(sec: Int) = when (sec) {
        5 -> CommandButton.ICON_SKIP_BACK_5
        10 -> CommandButton.ICON_SKIP_BACK_10
        15 -> CommandButton.ICON_SKIP_BACK_15
        30 -> CommandButton.ICON_SKIP_BACK_30
        else -> CommandButton.ICON_SKIP_BACK
    }

    private fun forwardIcon(sec: Int) = when (sec) {
        5 -> CommandButton.ICON_SKIP_FORWARD_5
        10 -> CommandButton.ICON_SKIP_FORWARD_10
        15 -> CommandButton.ICON_SKIP_FORWARD_15
        30 -> CommandButton.ICON_SKIP_FORWARD_30
        else -> CommandButton.ICON_SKIP_FORWARD
    }

    private fun applySpeed() {
        val speed = settings.speedFor(currentPodcast)
        if (exo.playbackParameters.speed != speed) exo.setPlaybackSpeed(speed)
    }

    /** Volume -15..+15 dB, réglage global ou par podcast (spec 05). */
    private fun applyVolume() {
        val db = settings.volumeFor(currentPodcast)
        effects.update(maxOf(0, db), settings.normalizeVoices)
        exo.volume = AudioEffects.linearGain(db)
    }

    private fun updatePauseAtEnd() {
        exo.pauseAtEndOfMediaItems = !settings.autoPlayNext || container.playback.sleepTimer.value?.endOfEpisode == true
    }

    private fun tick() {
        val ep = currentEpisode ?: return
        if (exo.currentMediaItem?.mediaId != ep.id.toString()) return
        val pos = exo.currentPosition
        lastKnownPositionMs = pos
        if (exo.isPlaying) msPlayedSinceUserSeek += TICK_MS

        // Reprise : sauvegarde toutes les 5 s (spec 05 AC2)
        if (exo.isPlaying && SystemClock.elapsedRealtime() - lastSavedAt >= SAVE_EVERY_MS) saveNow()

        // Outro (spec 08)
        val dur = exo.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: ep.durationMs
        val outroMs = settings.outroFor(currentPodcast) * 1000L
        if (exo.isPlaying && outroHandledFor != ep.id &&
            SkipEngine.shouldSkipOutro(pos, dur, outroMs, msPlayedSinceUserSeek)
        ) {
            outroHandledFor = ep.id
            container.playback.emit(PlayerEvent.OutroSkipped(ep.id))
            finishCurrent(ep)
        }

        // Pubs (spec 09)
        if (exo.playWhenReady) {
            when (val a = SkipEngine.adAction(pos, adSpans, adHandled)) {
                is SkipEngine.AdAction.Skip -> {
                    adHandled += a.span.id
                    ownSeekTarget = a.span.endMs
                    exo.seekTo(a.span.endMs)
                    container.playback.setAdOffer(null)
                    container.playback.emit(PlayerEvent.AdSkipped(ep.id, a.span.id, a.span.startMs, a.span.endMs))
                    if (settings.adSkipSound) playSkipSound()
                }
                is SkipEngine.AdAction.Offer -> container.playback.setAdOffer(a.span)
                SkipEngine.AdAction.None -> container.playback.setAdOffer(null)
            }
        }

        // Minuterie de sommeil
        val timer = container.playback.sleepTimer.value
        if (timer?.endsAtElapsedMs != null && SystemClock.elapsedRealtime() >= timer.endsAtElapsedMs) {
            exo.pause()
            container.playback.setSleepTimer(null)
        }
    }

    /** Petit bip discret sur le flux média (spec 09). */
    private fun playSkipSound() {
        runCatching {
            val tg = android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, 35)
            tg.startTone(android.media.ToneGenerator.TONE_PROP_ACK, 160)
            scope.launch { delay(400); tg.release() }
        }
    }

    /**
     * Segments applicables : ceux issus de la comparaison / des empreintes ne valent que pour le fichier
     * téléchargé (en streaming, les pubs dynamiques changent à chaque requête).
     */
    private fun rebuildAdSpans() {
        val local = exo.currentMediaItem?.localConfiguration?.uri?.scheme.let { it == "file" || it == StreamCaptures.SCHEME }
        adSpans = SkipEngine.mergeAds(rawSegments.filter { it.enabled && it.endMs > it.startMs }.mapNotNull { s ->
            val auto = when (s.source) {
                AdSource.CHAPTER -> if (settings.skipAdChapters) true else return@mapNotNull null
                AdSource.MANUAL -> true
                AdSource.DAI, AdSource.FINGERPRINT, AdSource.AUDIO -> {
                    if (!local) return@mapNotNull null
                    s.confidence >= 0.8f
                }
                AdSource.TRANSCRIPT, AdSource.MODEL -> false
            }
            SkipEngine.AdSpan(s.id, s.startMs, s.endMs, auto, s.fingerprintId)
        })
    }

    private fun finishCurrent(ep: EpisodeEntity) {
        scope.launch { episodeDao.setCompleted(ep.id, true) }
        val stopForTimer = container.playback.sleepTimer.value?.endOfEpisode == true
        if (stopForTimer) container.playback.setSleepTimer(null)
        if (settings.autoPlayNext && !stopForTimer && exo.hasNextMediaItem()) {
            exo.seekToNextMediaItem()
        } else {
            exo.pause()
            exo.seekTo(0)
        }
    }

    private fun saveNow() { scope.launch { saveNowSuspend() } }

    private suspend fun saveNowSuspend() {
        val ep = currentEpisode ?: return
        val pos = if (exo.currentMediaItem?.mediaId == ep.id.toString()) exo.currentPosition else lastKnownPositionMs
        savePosition(ep, pos)
    }

    private suspend fun savePosition(ep: EpisodeEntity, pos: Long) {
        lastSavedAt = SystemClock.elapsedRealtime()
        val dur = exo.duration.takeIf { it != C.TIME_UNSET && it > 0 && exo.currentMediaItem?.mediaId == ep.id.toString() } ?: ep.durationMs
        if (SkipEngine.isCompleted(pos, dur)) {
            if (!ep.completed) episodeDao.setCompleted(ep.id, true)
        } else if (pos > 0) {
            episodeDao.updatePosition(ep.id, pos)
        }
    }

    private suspend fun computeStart(ep: EpisodeEntity, podcast: PodcastEntity?, explicitStartMs: Long?): SkipEngine.StartDecision {
        val s = container.settings.current()
        return SkipEngine.startPosition(
            savedPositionMs = ep.positionMs,
            completed = ep.completed,
            durationMs = ep.durationMs,
            introMs = s.introFor(podcast) * 1000L,
            explicitStartMs = explicitStartMs,
            pausedForMs = if (ep.lastPlayedAt > 0) System.currentTimeMillis() - ep.lastPlayedAt else 0,
            rewindOnResumeMs = s.rewindOnResumeSec * 1000L,
        )
    }

    private suspend fun resolveItem(mediaId: String): MediaItem? {
        val id = mediaId.toLongOrNull() ?: return null
        val ewp = episodeDao.getWithPodcast(id) ?: return null
        val ep = ewp.episode
        val s = container.settings.current()
        val local = ep.localPath?.let(::File)?.takeIf { it.exists() }
            ?: ep.streamPath?.takeIf { ep.streamComplete }?.let(::File)?.takeIf { it.exists() }
        val uri = when {
            local != null -> Uri.fromFile(local)
            // Streaming analysé : on fige une version et on la lit pendant sa capture.
            s.analyzeWhileStreaming -> {
                container.streams.register(id, s.audioUrl(ep.audioUrl))
                Uri.parse(container.streams.uriFor(id))
            }
            else -> Uri.parse(s.audioUrl(ep.audioUrl))
        }
        val artwork = (ep.imageUrl ?: ewp.podcast.artworkUrl)?.let(Uri::parse)
        return MediaItem.Builder()
            .setMediaId(mediaId)
            .setUri(uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(ep.title)
                    .setArtist(ewp.podcast.title)
                    .setAlbumTitle(ewp.podcast.title)
                    .setArtworkUri(artwork)
                    .setIsPlayable(true)
                    .setIsBrowsable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE)
                    .build()
            )
            .build()
    }

    private fun onEpisodeChanged(item: MediaItem?) {
        val id = item?.mediaId?.toLongOrNull()
        outroHandledFor = null
        msPlayedSinceUserSeek = Long.MAX_VALUE / 2
        podcastJob?.cancel()
        adJob?.cancel()
        adHandled.clear()
        rawSegments = emptyList()
        adSpans = emptyList()
        container.playback.setAdOffer(null)
        if (id == null) { currentEpisode = null; currentPodcast = null; return }
        adJob = scope.launch {
            container.db.adDao().observeSegments(id).collect {
                rawSegments = it
                rebuildAdSpans()
                explicitStartMs?.let { start -> SkipEngine.spanAt(start, adSpans)?.let { s -> adHandled += s.id } }
                explicitStartMs = null
            }
        }
        val needsStart = item.mediaId != resolvedStartFor
        resolvedStartFor = null
        podcastJob = scope.launch {
            val ewp = episodeDao.getWithPodcast(id) ?: return@launch
            currentEpisode = ewp.episode
            currentPodcast = ewp.podcast
            applySpeed()
            applyVolume()
            if (needsStart) {
                // Transition automatique dans la file : on applique reprise / saut d'intro ici.
                val d = computeStart(ewp.episode, ewp.podcast, null)
                if (d.positionMs > 0) exo.seekTo(d.positionMs)
                d.introSkippedFromMs?.let { container.playback.emit(PlayerEvent.IntroSkipped(id, it, d.positionMs)) }
            }
            launch { runCatching { container.chapters.ensureChapters(ewp.episode) } }
            // Mises à jour (vitesse par podcast, chemin local…)
            container.db.podcastDao().observe(ewp.podcast.id).collectLatest { p ->
                currentPodcast = p
                applySpeed()
                applyVolume()
                currentEpisode = episodeDao.get(id) ?: currentEpisode
            }
        }
    }

    // ---------------------------------------------------------------- Listeners

    private inner class PlayerListener : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val previous = currentEpisode
            if (previous != null && previous.id.toString() != mediaItem?.mediaId) {
                val prevPos = lastKnownPositionMs
                scope.launch {
                    if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) episodeDao.setCompleted(previous.id, true)
                    else savePosition(previous, prevPos)
                }
            }
            onEpisodeChanged(mediaItem)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!isPlaying) saveNow() // AC1
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_READY) exo.currentMediaItem?.mediaId?.let { failures.remove(it) }
            val ep = currentEpisode ?: return
            when (state) {
                Player.STATE_READY -> {
                    val d = exo.duration
                    if (d != C.TIME_UNSET && d > 0 && kotlin.math.abs(d - ep.durationMs) > 1000) {
                        scope.launch { episodeDao.updateDuration(ep.id, d) }
                    }
                }
                Player.STATE_ENDED -> {
                    scope.launch { episodeDao.setCompleted(ep.id, true) }
                    if (container.playback.sleepTimer.value?.endOfEpisode == true) container.playback.setSleepTimer(null)
                }
            }
        }

        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                msPlayedSinceUserSeek = 0
                lastKnownPositionMs = new.positionMs
                // Spec 09 : se placer soi-même dans une pub = ne pas la sauter (sauf notre propre saut).
                val own = ownSeekTarget
                ownSeekTarget = null
                if (own == null || kotlin.math.abs(new.positionMs - own) > 1000) {
                    SkipEngine.spanAt(new.positionMs, adSpans)?.let { adHandled += it.id }
                }
            }
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) = effects.attach(audioSessionId)

        override fun onPlayerError(error: PlaybackException) {
            val item = exo.currentMediaItem
            val mediaId = item?.mediaId
            val attempt = mediaId?.let { failures[it] ?: 0 } ?: Int.MAX_VALUE
            val isCapture = item?.localConfiguration?.uri?.scheme == StreamCaptures.SCHEME
            val sourceError = error.errorCode in 2000..2999
            when (PlaybackRetry.next(attempt, sourceError, isCapture)) {
                PlaybackRetry.Action.RETRY -> {
                    failures[mediaId!!] = attempt + 1
                    // La capture en erreur est relancée par StreamCaptures.ensure() à la réouverture.
                    scope.launch { delay(RETRY_DELAY_MS); exo.prepare(); exo.play() }
                }
                PlaybackRetry.Action.DIRECT -> {
                    failures[mediaId!!] = attempt + 1
                    scope.launch { playDirect(item, mediaId) }
                }
                PlaybackRetry.Action.SHOW ->
                    container.playback.emit(PlayerEvent.Error(PlaybackRetry.message(error.cause?.message, error.errorCodeName)))
            }
        }
    }

    /** Repli : streaming direct de l'URL de l'épisode (sans capture, donc sans analyse pendant l'écoute). */
    private suspend fun playDirect(item: MediaItem, mediaId: String) {
        val ep = mediaId.toLongOrNull()?.let { episodeDao.get(it) } ?: return
        val pos = exo.currentPosition
        val direct = item.buildUpon().setUri(Uri.parse(container.settings.current().audioUrl(ep.audioUrl))).build()
        resolvedStartFor = mediaId // pas de recalcul de reprise : on garde la position actuelle
        exo.replaceMediaItem(exo.currentMediaItemIndex, direct)
        exo.seekTo(pos)
        exo.prepare()
        exo.play()
        container.playback.emit(PlayerEvent.Error("Lecture directe (capture impossible)"))
    }

    private inner class SessionCallback : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                .add(CMD_SKIP_BACK)
                .add(CMD_SKIP_FORWARD)
                .build()
            // Pas de « précédent / suivant » : leurs emplacements reçoivent nos boutons −15 / +30.
            val playerCommands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                .remove(Player.COMMAND_SEEK_TO_PREVIOUS)
                .remove(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                .remove(Player.COMMAND_SEEK_TO_NEXT)
                .remove(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(sessionCommands)
                .setAvailablePlayerCommands(playerCommands)
                .setCustomLayout(skipButtons())
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                CMD_SKIP_BACK.customAction -> skipBy(-settings.skipBackSec * 1000L)
                CMD_SKIP_FORWARD.customAction -> skipBy(settings.skipForwardSec * 1000L)
                else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = scope.future {
            mediaItems.mapNotNull { resolveItem(it.mediaId) }.toMutableList()
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            val resolved = mediaItems.mapNotNull { resolveItem(it.mediaId) }
            val idx = if (startIndex == C.INDEX_UNSET) 0 else startIndex.coerceIn(0, maxOf(0, resolved.size - 1))
            val first = resolved.getOrNull(idx)
            val ewp = first?.mediaId?.toLongOrNull()?.let { episodeDao.getWithPodcast(it) }
            var start = if (startPositionMs == C.TIME_UNSET) 0L else startPositionMs
            if (first != null && ewp != null) {
                val explicit = startPositionMs.takeIf { it != C.TIME_UNSET }
                explicitStartMs = explicit
                val d = computeStart(ewp.episode, ewp.podcast, explicit)
                start = d.positionMs
                resolvedStartFor = first.mediaId
                d.introSkippedFromMs?.let {
                    container.playback.emit(PlayerEvent.IntroSkipped(ewp.episode.id, it, d.positionMs))
                }
            }
            MediaSession.MediaItemsWithStartPosition(resolved, idx, start)
        }

        /** Boutons « suivant / précédent » des écouteurs = avancer / reculer (spec 05, réglable). */
        override fun onMediaButtonEvent(
            session: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
            intent: Intent,
        ): Boolean {
            if (!settings.headsetNextPrevAsSkip) return false
            val event: KeyEvent = (if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
            } else {
                @Suppress("DEPRECATION") intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT)
            }) ?: return false
            val delta = when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_NEXT -> settings.skipForwardSec * 1000L
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> -settings.skipBackSec * 1000L
                else -> return false
            }
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) skipBy(delta)
            return true
        }
    }

    private companion object {
        val CMD_SKIP_BACK = SessionCommand("com.podcastmbab.SKIP_BACK", Bundle.EMPTY)
        val CMD_SKIP_FORWARD = SessionCommand("com.podcastmbab.SKIP_FORWARD", Bundle.EMPTY)
        const val TICK_MS = 250L
        const val RETRY_DELAY_MS = 1_000L
        const val SAVE_EVERY_MS = 5_000L
    }
}
