package com.podcastmbab.data.repo

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.NetworkType
import com.podcastmbab.MainActivity
import com.podcastmbab.PodcastMbabApp
import com.podcastmbab.R
import com.podcastmbab.data.db.AdAnalysisState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Spec 09 AC20 — file d'analyse des pubs, traitée épisode par épisode (le plus récent d'abord).
 * Vidée par [AnalysisService] (premier plan, continue hors de l'app) ou, à défaut, par [AnalysisQueueWorker].
 */
class AnalysisQueue(private val context: Context) {
    private val c get() = (context.applicationContext as PodcastMbabApp).container
    private val mutex = Mutex()

    /** Qui vide la file : « service » (premier plan), « worker » (tâche ordinaire, ralentie hors de l'app) ou null. */
    private val _runner = MutableStateFlow<String?>(null)
    val runner: StateFlow<String?> = _runner

    /** Vide la file. Renvoie le réseau à attendre pour les comparaisons reportées (ou null). */
    suspend fun drain(runnerName: String, isStopped: () -> Boolean): NetworkType? = mutex.withLock {
        _runner.value = runnerName
        try {
            val dao = c.db.episodeDao()
            val tried = HashSet<Long>()
            var waitFor: NetworkType? = null
            while (!isStopped()) {
                val next = dao.getAnalysesInProgress()
                    .filter { it.adAnalysis == AdAnalysisState.PENDING && it.id !in tried }
                    .maxByOrNull { it.pubDate } ?: break
                tried += next.id
                val s = c.settings.current()
                val compare = s.compareSecondDownload && c.downloads.wantsCompare(next.id)
                if (compare) {
                    val net = networkNow(context)
                    val needed = if (s.compareOnMobileData) NetworkType.CONNECTED else NetworkType.UNMETERED
                    val ok = if (needed == NetworkType.CONNECTED) net.online else net.unmetered
                    if (!ok) { waitFor = needed; continue }
                }
                try {
                    c.ads.analyze(next.id, allowCompare = compare) { c.player.state.value.episodeId }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    if (isStopped()) throw e // arrêt de la file ; sinon annulation de cet épisode seulement
                } catch (e: Exception) {
                    Log.w("AnalysisQueue", "analyse ${next.id}", e) // FAILED noté sur l'épisode
                }
                if (dao.get(next.id)?.adAnalysis == AdAnalysisState.PENDING) {
                    dao.setAdAnalysis(next.id, AdAnalysisState.FAILED) // rien à analyser (fichier absent)
                }
            }
            waitFor
        } finally {
            _runner.value = null
        }
    }

    suspend fun hasPending(): Boolean = c.db.episodeDao().getAnalysesInProgress().any { it.adAnalysis == AdAnalysisState.PENDING }
}

/**
 * Service au premier plan qui vide la file d'analyse : il continue quand on quitte l'app (le système ne le met pas en
 * pause ni ne le relègue sur les petits cœurs comme une tâche d'arrière-plan). Type « traitement média » (Android 15+),
 * sinon « synchronisation de données ».
 */
class AnalysisService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var lastText = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val ok = runCatching { startForegroundCompat(notification("Analyse des pubs…", null)) }
            .onFailure { Log.w(TAG, "premier plan refusé", it) }.isSuccess
        val c = (application as PodcastMbabApp).container
        if (!ok) {
            // Premier plan refusé (quota, restriction) : la tâche ordinaire prend le relais.
            c.downloads.enqueueQueueWorker()
            stopSelf()
            return START_NOT_STICKY
        }
        if (job?.isActive != true) {
            job = scope.launch {
                val progress = launch { followProgress() }
                try {
                    var wait = c.analysisQueue.drain("service") { !isActive }
                    // Épisodes ajoutés pendant la fin du passage
                    if (isActive && c.analysisQueue.hasPending()) wait = c.analysisQueue.drain("service") { !isActive } ?: wait
                    wait?.let { c.downloads.kickAnalysisQueueWhen(it) }
                } finally {
                    progress.cancel()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    /** Notification à jour : épisode et étape en cours. */
    private suspend fun followProgress() {
        val c = (application as PodcastMbabApp).container
        c.ads.progress.steps.collect { steps ->
            val st = steps.values.firstOrNull { it.key.startsWith("ep-") } ?: steps.values.firstOrNull()
            val text = st?.let { s -> s.label + (s.fraction?.let { " · ${(it * 100).toInt()} %" } ?: "") } ?: "Analyse des pubs…"
            if (text != lastText) {
                lastText = text
                runCatching { NotificationManagerCompat.from(this@AnalysisService).notify(NOTIF_ID, notification(text, st?.title)) }
            }
        }
    }

    private fun startForegroundCompat(n: Notification) {
        when {
            Build.VERSION.SDK_INT >= 35 -> startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
            Build.VERSION.SDK_INT >= 29 -> startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else -> startForeground(NOTIF_ID, n)
        }
    }

    private fun notification(text: String, title: String?): Notification {
        DownloadWorker.ensureChannel(this)
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, DownloadWorker.CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title ?: "Analyse des pubs")
            .setContentText(text)
            .setProgress(0, 0, true)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .build()
    }

    /** Android 15 : limite de durée du premier plan atteinte → on s'arrête proprement, la tâche ordinaire reprend. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        (application as PodcastMbabApp).container.downloads.enqueueQueueWorker()
        job?.cancel()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AnalysisService"
        private const val NOTIF_ID = 3001

        /** Démarre le service ; false si Android refuse (app en arrière-plan sans exemption). */
        fun start(ctx: Context): Boolean = runCatching {
            val i = Intent(ctx, AnalysisService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }.onFailure { Log.w(TAG, "démarrage refusé", it) }.isSuccess
    }
}
