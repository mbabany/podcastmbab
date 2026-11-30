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

    private suspend fun bootstrapNetwork(): NetworkType =
        if (settings.current().compareOnMobileData) NetworkType.CONNECTED else NetworkType.UNMETERED

    // ---------------------------------------------------------------- File d'analyse (v0.7.2)
    // Une seule tâche WorkManager traite les épisodes « en attente » un par un : des dizaines d'analyses en file
    // occupaient sinon les places du planificateur et retardaient les vrais téléchargements.

    private val queuePrefs get() = context.getSharedPreferences("analysis_queue", Context.MODE_PRIVATE)

    /** L'analyse en attente de cet épisode doit-elle comparer avec une seconde version ? */
    fun wantsCompare(episodeId: Long): Boolean =
        episodeId.toString() !in (queuePrefs.getStringSet(NO_COMPARE_KEY, emptySet()) ?: emptySet())

    private fun setCompare(episodeId: Long, compare: Boolean) {
        val set = HashSet(queuePrefs.getStringSet(NO_COMPARE_KEY, emptySet()) ?: emptySet())
        if (compare) set.remove(episodeId.toString()) else set.add(episodeId.toString())
        queuePrefs.edit().putStringSet(NO_COMPARE_KEY, set).apply()
    }

    /** Met un épisode dans la file d'analyse des pubs (comparaison réseau selon les réglages). */
    suspend fun enqueueAnalysis(episodeId: Long, compare: Boolean = true) {
        val current = episodes.get(episodeId)?.adAnalysis
        // Une comparaison déjà demandée pour une analyse en attente n'est pas retirée.
        if (!(current == com.podcastmbab.data.db.AdAnalysisState.PENDING && !compare && wantsCompare(episodeId))) setCompare(episodeId, compare)
        episodes.setAdAnalysis(episodeId, com.podcastmbab.data.db.AdAnalysisState.PENDING)
        kickAnalysisQueue()
    }

    /**
     * Démarre la file d'analyse : service au premier plan si Android l'accepte (app ouverte, ou exemptée de
     * l'optimisation batterie), sinon tâche ordinaire (ralentie ou mise en pause hors de l'app).
     */
    fun kickAnalysisQueue() {
        if (!AnalysisService.start(context)) enqueueQueueWorker()
    }

    fun enqueueQueueWorker(noService: Boolean = true) {
        val req = OneTimeWorkRequestBuilder<AnalysisQueueWorker>()
            .addTag(QUEUE_TAG)
            .setInputData(workDataOf(AnalysisQueueWorker.KEY_NO_SERVICE to noService))
            .setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).build())
            .build()
        wm.enqueueUniqueWork(QUEUE_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, req)
    }

    /** Relance la file quand le réseau exigé pour les comparaisons restantes sera là. */
    fun kickAnalysisQueueWhen(network: NetworkType) {
        val req = OneTimeWorkRequestBuilder<AnalysisQueueWorker>()
            .addTag(QUEUE_TAG)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(network).setRequiresStorageNotLow(true).build())
            .build()
        wm.enqueueUniqueWork(QUEUE_NET_NAME, ExistingWorkPolicy.REPLACE, req)
    }

    private val ads get() = (context.applicationContext as com.podcastmbab.PodcastMbabApp).container.ads

    /** Annule l'analyse d'un épisode (en file ou en cours) ; elle ne sera pas relancée automatiquement. */
    suspend fun cancelAnalysis(episodeId: Long) {
        episodes.setAdAnalysis(episodeId, com.podcastmbab.data.db.AdAnalysisState.CANCELLED)
        ads.cancelRunning(episodeId)
        wm.cancelUniqueWork("adanalysis-$episodeId") // tâches des versions précédentes
    }

    fun cancelBootstrap(podcastId: Long) { wm.cancelUniqueWork("adbootstrap-$podcastId") }

    /** Annule toutes les analyses et initialisations (en file ou en cours). */
    suspend fun cancelAllAnalyses() {
        wm.cancelAllWorkByTag(BOOTSTRAP_TAG)
        for (e in episodes.getAnalysesInProgress()) cancelAnalysis(e.id)
        wm.cancelAllWorkByTag(ANALYSIS_TAG)
        ads.cancelAllRunning()
    }

    /**
     * Démarrage et changement des réglages réseau des pubs : retire les tâches d'analyse individuelles des versions
     * précédentes (elles encombraient le planificateur), remet en file les analyses interrompues, relance la file,
     * et remet les initialisations en attente d'accord avec le réseau exigé.
     */
    suspend fun resumeAnalyses(atStartup: Boolean) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        wm.cancelAllWorkByTag(ANALYSIS_TAG)
        for (e in episodes.getAnalysesInProgress()) {
            wm.cancelUniqueWork("adanalysis-${e.id}")
            if (atStartup && e.adAnalysis == com.podcastmbab.data.db.AdAnalysisState.RUNNING) {
                episodes.setAdAnalysis(e.id, com.podcastmbab.data.db.AdAnalysisState.PENDING)
            }
        }
        kickAnalysisQueue()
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
        const val QUEUE_TAG = "adqueue"
        const val QUEUE_NAME = "adanalysis-queue"
        const val QUEUE_NET_NAME = "adanalysis-queue-net"
        private const val NO_COMPARE_KEY = "nocompare"
        const val TAG = "download"
        fun workName(id: Long) = "download-$id"
    }
}
