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
        // Spec 09 : un épisode déjà entièrement capturé en streaming devient le téléchargement (pas de second transfert).
        val captured = File(dir, "$episodeId.mp3")
        (context.applicationContext as com.podcastmbab.PodcastMbabApp).container.streams.adopt(episodeId, captured)?.let {
            episodes.updateDownload(episodeId, DownloadState.DONE, 100, it.absolutePath)
            return
        }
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

    /** Corbeille d'analyse : fichiers supprimés gardés cachés pour la bibliothèque d'empreintes (spec 09 étape 3). */
    val analysisDir: File get() = File(context.filesDir, "analysis").apply { mkdirs() }

    /**
     * Supprime le téléchargement. Par défaut (réglage « Garder pour l'analyse »), le fichier part dans la
     * corbeille d'analyse : au plus [KEEP_PER_PODCAST] par podcast, les plus anciens sont effacés.
     * [permanent] = suppression définitive.
     */
    suspend fun delete(episodeId: Long, permanent: Boolean = false) {
        cancel(episodeId)
        val e = episodes.get(episodeId)
        val path = e?.localPath
        if (e != null && path != null) {
            val f = File(path)
            if (!permanent && settings.current().keepForAnalysis && f.exists()) {
                val dest = File(analysisDir, f.name)
                if (f.renameTo(dest)) {
                    e.analysisPath?.takeIf { it != dest.path }?.let { File(it).delete() }
                    episodes.setAnalysisPath(episodeId, dest.path, System.currentTimeMillis())
                    pruneAnalysis(e.podcastId)
                } else f.delete()
            } else f.delete()
        }
        episodes.updateDownload(episodeId, DownloadState.NONE, 0, null)
    }

    private suspend fun pruneAnalysis(podcastId: Long) {
        episodes.getAnalysisKept(podcastId).drop(KEEP_PER_PODCAST).forEach { old ->
            old.analysisPath?.let { File(it).delete() }
            episodes.setAnalysisPath(old.id, null, 0)
        }
    }

    /** Capture de streaming évincée : corbeille d'analyse (si active) ou suppression. */
    suspend fun keepStreamForAnalysis(episodeId: Long, file: File) {
        val e = episodes.get(episodeId)
        if (e == null || !settings.current().keepForAnalysis || e.localPath != null) { file.delete(); return }
        val dest = File(analysisDir, file.name)
        if (!file.renameTo(dest)) { file.delete(); return }
        e.analysisPath?.takeIf { it != dest.path }?.let { File(it).delete() }
        episodes.setAnalysisPath(episodeId, dest.path, System.currentTimeMillis())
        pruneAnalysis(e.podcastId)
    }

    /** Vide la corbeille d'analyse (suppression définitive des fichiers audio ; les empreintes restent). */
    suspend fun purgeAnalysis() {
        episodes.getAllAnalysisKept().forEach { e ->
            e.analysisPath?.let { File(it).delete() }
            episodes.setAnalysisPath(e.id, null, 0)
        }
    }

    /** Fichier téléchargé pour l'initialisation de la bibliothèque, mis directement en corbeille d'analyse. */
    suspend fun keepForAnalysis(episodeId: Long, podcastId: Long, file: File) {
        episodes.setAnalysisPath(episodeId, file.path, System.currentTimeMillis())
        pruneAnalysis(podcastId)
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

    /** Réseau exigé par une analyse, d'après les réglages ACTUELS (sans comparaison : aucun). */
    private suspend fun analysisNetwork(compare: Boolean): NetworkType {
        val s = settings.current()
        return when {
            !compare || !s.compareSecondDownload -> NetworkType.NOT_REQUIRED
            s.compareOnMobileData -> NetworkType.CONNECTED
            else -> NetworkType.UNMETERED
        }
    }

    private suspend fun bootstrapNetwork(): NetworkType =
        if (settings.current().compareOnMobileData) NetworkType.CONNECTED else NetworkType.UNMETERED

    /** Lance l'analyse des pubs d'un épisode téléchargé (comparaison réseau selon les réglages). */
    suspend fun enqueueAnalysis(episodeId: Long, compare: Boolean = true, replace: Boolean = false) {
        episodes.setAdAnalysis(episodeId, com.podcastmbab.data.db.AdAnalysisState.PENDING)
        val req = OneTimeWorkRequestBuilder<AdAnalysisWorker>()
            .setInputData(workDataOf(AdAnalysisWorker.KEY_EPISODE to episodeId, AdAnalysisWorker.KEY_COMPARE to compare))
            .addTag(ANALYSIS_TAG)
            .addTag("$ANALYSIS_TAG-$episodeId")
            .apply { if (!compare) addTag(NO_COMPARE_TAG) }
            .setConstraints(Constraints.Builder().setRequiredNetworkType(analysisNetwork(compare)).setRequiresStorageNotLow(true).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        wm.enqueueUniqueWork("adanalysis-$episodeId", if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, req)
    }

    /**
     * Remet les analyses en attente d'accord avec les réglages actuels (ex. données mobiles autorisées après coup :
     * une analyse mise en file avec « Wi-Fi requis » le gardait indéfiniment) et relance celles qui ont été perdues.
     * Appelé au démarrage et quand un réglage réseau des pubs change.
     */
    suspend fun reconcileAnalyses() = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        for (e in episodes.getAnalysesInProgress()) {
            val infos = runCatching { wm.getWorkInfosForUniqueWork("adanalysis-${e.id}").get() }.getOrDefault(emptyList())
            val live = infos.firstOrNull { !it.state.isFinished }
            when {
                live == null -> enqueueAnalysis(e.id, compare = true, replace = true)
                live.state == androidx.work.WorkInfo.State.ENQUEUED -> {
                    val compare = NO_COMPARE_TAG !in live.tags
                    if (live.constraints.requiredNetworkType != analysisNetwork(compare)) enqueueAnalysis(e.id, compare, replace = true)
                }
            }
        }
        val boots = runCatching { wm.getWorkInfosByTag(BOOTSTRAP_TAG).get() }.getOrDefault(emptyList())
        for (w in boots) {
            if (w.state != androidx.work.WorkInfo.State.ENQUEUED) continue
            if (w.constraints.requiredNetworkType == bootstrapNetwork()) continue
            val pid = w.tags.firstNotNullOfOrNull { t -> t.removePrefix("$BOOTSTRAP_TAG-").takeIf { it != t }?.toLongOrNull() } ?: continue
            enqueueBootstrap(pid, replace = true)
        }
    }

    /** Spec 09 étape 3 : initialisation de la bibliothèque d'un podcast (acceptée par l'utilisateur). */
    suspend fun enqueueBootstrap(podcastId: Long, replace: Boolean = false) {
        val req = OneTimeWorkRequestBuilder<AdBootstrapWorker>()
            .setInputData(workDataOf(AdBootstrapWorker.KEY_PODCAST to podcastId))
            .addTag(BOOTSTRAP_TAG)
            .addTag("$BOOTSTRAP_TAG-$podcastId")
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(bootstrapNetwork())
                    .setRequiresStorageNotLow(true).build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        wm.enqueueUniqueWork("adbootstrap-$podcastId", if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, req)
    }

    companion object {
        const val KEEP_PER_PODCAST = 2
        const val BOOTSTRAP_TAG = "adbootstrap"
        const val ANALYSIS_TAG = "adanalysis"
        const val NO_COMPARE_TAG = "adanalysis-nocompare"
        const val TAG = "download"
        fun workName(id: Long) = "download-$id"
    }
}
