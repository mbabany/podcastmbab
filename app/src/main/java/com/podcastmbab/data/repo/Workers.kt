package com.podcastmbab.data.repo

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.podcastmbab.PodcastMbabApp
import com.podcastmbab.R
import com.podcastmbab.ads.copyWithProgress
import com.podcastmbab.data.db.DownloadState
import com.podcastmbab.data.remote.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** Spec 04 — téléchargement d'un épisode, avec reprise via Range. */
class DownloadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    private val container get() = (applicationContext as PodcastMbabApp).container

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val id = inputData.getLong(KEY_EPISODE, -1)
        val dao = container.db.episodeDao()
        val episode = dao.get(id) ?: return@withContext Result.failure()
        val dir = container.downloads.dir
        val ext = episode.audioUrl.substringBefore('?').substringAfterLast('.', "mp3").take(4).lowercase()
            .takeIf { it.matches(Regex("[a-z0-9]{2,4}")) } ?: "mp3"
        val part = File(dir, "$id.part")
        val target = File(dir, "$id.$ext")

        runCatching { setForeground(foregroundInfo(episode.title, 0)) }
        dao.updateDownload(id, DownloadState.RUNNING, 0, null)

        try {
            // Spec 09 : URL nettoyée (sans préfixes de mesure ni paramètres de pubs insérées).
            val cleanedUrl = container.settings.current().audioUrl(episode.audioUrl)
            val urlFile = File(dir, "$id.url")
            // Ne jamais reprendre un .part commencé avec une autre URL (versions différentes du fichier).
            if (part.exists() && urlFile.exists() && urlFile.readText() != cleanedUrl) part.delete()
            var url = cleanedUrl
            var already = if (part.exists()) part.length() else 0L
            fun call(u: String, from: Long) = Http.client.newCall(
                Request.Builder().url(u).apply { if (from > 0) header("Range", "bytes=$from-") }.build()
            ).execute()
            var response = call(url, already)
            if (!response.isSuccessful && response.code in 400..499 && url != episode.audioUrl) {
                // Repli : l'hébergeur refuse l'URL nettoyée → URL d'origine du flux.
                response.close()
                part.delete()
                url = episode.audioUrl
                already = 0
                response = call(url, 0)
            }
            urlFile.writeText(url)
            response.use { resp ->
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                val resumed = resp.code == 206 && already > 0
                val body = resp.body ?: throw IOException("Corps vide")
                val total = if (resumed) already + body.contentLength() else body.contentLength()
                var written = if (resumed) already else 0L
                var lastPct = -1
                FileOutputStream(part, resumed).use { out ->
                    body.byteStream().use { input ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (isStopped) return@withContext Result.failure()
                            val r = input.read(buf)
                            if (r < 0) break
                            out.write(buf, 0, r)
                            written += r
                            if (total > 0) {
                                val pct = (written * 100 / total).toInt()
                                if (pct != lastPct) {
                                    lastPct = pct
                                    dao.updateDownloadProgress(id, pct)
                                    setProgress(workDataOf(KEY_PROGRESS to pct))
                                    if (pct % 5 == 0) runCatching { setForeground(foregroundInfo(episode.title, pct)) }
                                }
                            }
                        }
                    }
                }
            }
            if (!part.renameTo(target)) throw IOException("Renommage impossible")
            File(dir, "$id.url").delete()
            dao.updateDownload(id, DownloadState.DONE, 100, target.absolutePath)
            dao.setSourceUrl(id, url)
            // Spec 09 : analyse des pubs (empreinte, comparaison, bibliothèque).
            runCatching { container.downloads.enqueueAnalysis(id) }
            // Les chapitres ID3 sont maintenant lisibles localement.
            dao.get(id)?.let { container.chapters.ensureChapters(it) }
            Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (runAttemptCount < 3 && e is IOException) {
                Result.retry()
            } else {
                dao.updateDownload(id, DownloadState.FAILED, 0, null)
                Result.failure()
            }
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo("Téléchargement", 0)

    private fun foregroundInfo(title: String, pct: Int): ForegroundInfo {
        ensureChannel(applicationContext)
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText("Téléchargement… $pct %")
            .setProgress(100, pct, pct == 0)
            .setOngoing(true)
            .setSilent(true)
            .build()
        val notifId = 2000 + (inputData.getLong(KEY_EPISODE, 0) % 1000).toInt()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(notifId, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else ForegroundInfo(notifId, n)
    }

    companion object {
        const val KEY_EPISODE = "episodeId"
        const val KEY_PROGRESS = "progress"
        const val CHANNEL = "downloads"

        fun ensureChannel(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "Téléchargements", NotificationManager.IMPORTANCE_LOW))
            }
        }
    }
}

/** Spec 03 AC5 + 04 : rafraîchissement périodique, auto-download, auto-suppression. */
class RefreshWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as PodcastMbabApp).container
        val newEpisodes = c.podcasts.refreshAll()
        val autoPodcasts = c.db.podcastDao().getAll().filter { it.autoDownload }.map { it.id }.toSet()
        newEpisodes.filter { it.podcastId in autoPodcasts }.forEach { c.downloads.enqueue(it.id) }
        c.downloads.cleanupPlayed()
        return Result.success()
    }
}

/** Spec 09 — analyse des pubs d'un épisode téléchargé. */
class AdAnalysisWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as PodcastMbabApp).container
        val id = inputData.getLong(KEY_EPISODE, -1)
        // Premier plan : pas de limite de 10 min (décodage du son, file d'analyses une à une).
        runCatching { setForeground(analysisForeground(applicationContext, "Analyse des pubs…")) }
        return try {
            c.ads.analyze(id, allowCompare = inputData.getBoolean(KEY_COMPARE, true)) { c.player.state.value.episodeId }
            Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (runAttemptCount < 2) Result.retry() else Result.failure()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = analysisForeground(applicationContext, "Analyse des pubs…")

    companion object {
        const val KEY_EPISODE = "episodeId"
        const val KEY_COMPARE = "compare"
    }
}

/**
 * Spec 09 AC19 — file d'analyse des pubs : une seule tâche traite les épisodes « en attente » un par un (le plus récent
 * d'abord). Les comparaisons qui exigent un réseau absent (Wi-Fi seul) sont reportées : la file est relancée quand il revient.
 */
class AnalysisQueueWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as PodcastMbabApp).container
        val dao = c.db.episodeDao()
        runCatching { setForeground(analysisForeground(applicationContext, "Analyse des pubs…")) }
        val tried = HashSet<Long>()
        var waitFor: androidx.work.NetworkType? = null
        while (!isStopped) {
            val next = dao.getAnalysesInProgress()
                .filter { it.adAnalysis == com.podcastmbab.data.db.AdAnalysisState.PENDING && it.id !in tried }
                .maxByOrNull { it.pubDate } ?: break
            tried += next.id
            val s = c.settings.current()
            val compare = s.compareSecondDownload && c.downloads.wantsCompare(next.id)
            if (compare) {
                val net = networkNow(applicationContext)
                val needed = if (s.compareOnMobileData) androidx.work.NetworkType.CONNECTED else androidx.work.NetworkType.UNMETERED
                val ok = when (needed) {
                    androidx.work.NetworkType.CONNECTED -> net.online
                    else -> net.unmetered
                }
                if (!ok) { waitFor = needed; continue }
            }
            try {
                c.ads.analyze(next.id, allowCompare = compare) { c.player.state.value.episodeId }
            } catch (e: kotlinx.coroutines.CancellationException) {
                if (isStopped) throw e // arrêt de la file ; sinon annulation de cet épisode seulement
            } catch (e: Exception) {
                // L'échec est noté sur l'épisode (FAILED) ; on passe au suivant.
            }
            if (dao.get(next.id)?.adAnalysis == com.podcastmbab.data.db.AdAnalysisState.PENDING) {
                dao.setAdAnalysis(next.id, com.podcastmbab.data.db.AdAnalysisState.FAILED) // rien à analyser (fichier absent)
            }
        }
        if (isStopped) return Result.retry()
        waitFor?.let { c.downloads.kickAnalysisQueueWhen(it) }
        return Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = analysisForeground(applicationContext, "Analyse des pubs…")
}

data class NetworkNow(val online: Boolean, val unmetered: Boolean)

fun networkNow(ctx: Context): NetworkNow {
    val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java) ?: return NetworkNow(false, false)
    val online = cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    return NetworkNow(online, online && !cm.isActiveNetworkMetered)
}

/**
 * Spec 09 étape 3 — initialisation de la bibliothèque à l'abonnement (si acceptée) : télécharge les
 * [EPISODES] derniers épisodes en corbeille d'analyse, enregistre leurs empreintes et cherche les blocs communs.
 */
class AdBootstrapWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val c = (applicationContext as PodcastMbabApp).container
        val podcastId = inputData.getLong(KEY_PODCAST, -1)
        runCatching { setForeground(analysisForeground(applicationContext, "Initialisation de la bibliothèque de pubs…")) }
        val dao = c.db.episodeDao()
        val recent = dao.getRecent(podcastId, EPISODES).reversed() // du plus ancien au plus récent
        val s = c.settings.current()
        val key = com.podcastmbab.ads.AnalysisProgress.boot(podcastId)
        val title = c.db.podcastDao().get(podcastId)?.title ?: "Podcast"
        try {
            for ((k, e) in recent.withIndex()) {
                if (isStopped) return@withContext Result.failure()
                if (c.ads.framesFile(e.id).exists()) continue
                val existing = (e.localPath ?: e.analysisPath)?.let(::File)?.takeIf { it.exists() }
                val file = existing ?: run {
                    val dest = File(c.downloads.analysisDir, "${e.id}.mp3")
                    val part = File(dest.path + ".part")
                    try {
                        Http.client.newCall(Request.Builder().url(s.audioUrl(e.audioUrl)).build()).execute().use { resp ->
                            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                            val total = resp.body!!.contentLength()
                            resp.body!!.byteStream().use { inp ->
                                part.outputStream().use { out ->
                                    inp.copyWithProgress(out, { isStopped }) { n ->
                                        c.ads.progress.set(
                                            com.podcastmbab.ads.AnalysisProgress.Step(
                                                key, title, "Initialisation : téléchargement de l'épisode ${k + 1}/${recent.size}", n, total, bytes = true,
                                            )
                                        )
                                    }
                                }
                            }
                        }
                    } catch (t: Throwable) { part.delete(); throw t }
                    part.renameTo(dest)
                    dao.setSourceUrl(e.id, s.audioUrl(e.audioUrl))
                    dest
                }
                com.podcastmbab.ads.Mp3Frames.parse(file).save(c.ads.framesFile(e.id))
                if (existing == null) c.downloads.keepForAnalysis(e.id, podcastId, file)
            }
            // Comparaisons entre épisodes, du plus récent au plus ancien (extraits pris dans les fichiers gardés).
            c.ads.progress.set(com.podcastmbab.ads.AnalysisProgress.Step(key, title, "Initialisation : analyse des ${recent.size} épisodes (voir ci-dessous)"))
            for (e in recent.reversed()) c.ads.analyze(e.id, allowCompare = true, kind = "bootstrap") { c.player.state.value.episodeId }
            Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isStopped) Result.failure() else if (runAttemptCount < 2) Result.retry() else Result.failure()
        } finally {
            c.ads.progress.clear(key)
        }
    }

    companion object {
        const val KEY_PODCAST = "podcastId"
        const val EPISODES = 3
    }
}

/** Notification unique (même identifiant) pour toutes les analyses de pubs en arrière-plan. */
fun analysisForeground(ctx: Context, text: String): ForegroundInfo {
    DownloadWorker.ensureChannel(ctx)
    val n = NotificationCompat.Builder(ctx, DownloadWorker.CHANNEL)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle("podcastmbab")
        .setContentText(text)
        .setProgress(0, 0, true)
        .setOngoing(true)
        .setSilent(true)
        .build()
    return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(ANALYSIS_NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    else ForegroundInfo(ANALYSIS_NOTIF_ID, n)
}

private const val ANALYSIS_NOTIF_ID = 3000
