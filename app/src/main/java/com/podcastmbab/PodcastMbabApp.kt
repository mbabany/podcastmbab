package com.podcastmbab

import android.app.Application
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class PodcastMbabApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        CrashReporter.install(this)
        container = AppContainer(this)
        MainScope().launch {
            // Spec 09 : migrations ponctuelles, puis épisodes téléchargés jamais analysés.
            runCatching { container.ads.promoteSharedUnknownToAds() }
            runCatching { container.ads.fixFalsePositivesV061() }
            runCatching { container.ads.recheckUnknownSourcesV062 { container.downloads.enqueueAnalysis(it) } }
            runCatching { container.ads.printExistingV07 { container.downloads.enqueueAnalysis(it, compare = false) } }
            runCatching {
                container.db.episodeDao().getDownloadedNotAnalyzed().forEach { container.downloads.enqueueAnalysis(it.id) }
            }
            // Réglages réseau des pubs (et démarrage) → analyses en attente remises d'accord avec les réglages.
            var first = true
            container.settings.settings.map { it.compareOnMobileData to it.compareSecondDownload }.distinctUntilChanged().collect {
                runCatching { container.downloads.resumeAnalyses(atStartup = first) }
                first = false
            }
        }
        MainScope().launch {
            container.settings.settings.map { it.refreshIntervalH }.distinctUntilChanged().collect {
                runCatching { container.downloads.schedulePeriodicRefresh(it) }
            }
        }
    }
}
