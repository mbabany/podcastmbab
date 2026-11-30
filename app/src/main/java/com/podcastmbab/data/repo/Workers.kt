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
