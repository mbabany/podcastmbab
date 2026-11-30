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
            // Spec 09 : épisodes téléchargés avant la v0.5, jamais analysés.
            runCatching { container.ads.promoteSharedUnknownToAds() }
            runCatching { container.ads.fixFalsePositivesV061() }
            runCatching { container.ads.recheckUnknownSourcesV062 { container.downloads.enqueueAnalysis(it) } }
            runCatching { container.ads.printExistingV07 { container.downloads.enqueueAnalysis(it, compare = false) } }
            runCatching {
                container.db.episodeDao().getDownloadedNotAnalyzed().forEach { container.downloads.enqueueAnalysis(it.id) }
            }
        }
        MainScope().launch {
            container.settings.settings.map { it.refreshIntervalH }.distinctUntilChanged().collect {
                runCatching { container.downloads.schedulePeriodicRefresh(it) }
            }
        }
    }
}
