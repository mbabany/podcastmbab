package com.podcastmbab.data.repo

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.podcastmbab.data.db.AppDatabase
import com.podcastmbab.data.db.DownloadState
import java.io.File
import java.util.concurrent.TimeUnit

/** Spec 04. */
class DownloadRepository(
    private val context: Context,
    private val db: AppDatabase,
    private val settings: SettingsRepository,
) {
    private val wm get() = WorkManager.getInstance(context)
    private val episodes = db.episodeDao()

    val dir: File get() = File(context.filesDir, "episodes").apply { mkdirs() }

    suspend fun enqueue(episodeId: Long) {
        val wifiOnly = settings.current().wifiOnlyDownloads
        val req = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf(DownloadWorker.KEY_EPISODE to episodeId))
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED) // AC4
                    .setRequiresStorageNotLow(true)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag(TAG)
            .build()
        episodes.updateDownload(episodeId, DownloadState.QUEUED, 0, null)
        wm.enqueueUniqueWork(workName(episodeId), ExistingWorkPolicy.KEEP, req)
    }

    suspend fun cancel(episodeId: Long) {
        wm.cancelUniqueWork(workName(episodeId))
        File(dir, "$episodeId.part").delete()
        val e = episodes.get(episodeId) ?: return
        if (e.downloadState != DownloadState.DONE) episodes.updateDownload(episodeId, DownloadState.NONE, 0, null)
    }

    suspend fun delete(episodeId: Long) {
        cancel(episodeId)
        episodes.get(episodeId)?.localPath?.let { File(it).delete() }
        episodes.updateDownload(episodeId, DownloadState.NONE, 0, null)
    }

    /** Spec 04 AC5 : supprime les épisodes terminés depuis plus de 24 h. */
    suspend fun cleanupPlayed() {
        if (!settings.current().autoDeletePlayed) return
        val before = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(24)
        episodes.getCompletedDownloadedBefore(before).forEach { delete(it.id) }
    }

    fun schedulePeriodicRefresh(intervalH: Int) {
        val req = PeriodicWorkRequestBuilder<RefreshWorker>(intervalH.toLong(), TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        wm.enqueueUniquePeriodicWork("refresh", ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    companion object {
        const val TAG = "download"
        fun workName(id: Long) = "download-$id"
    }
}
