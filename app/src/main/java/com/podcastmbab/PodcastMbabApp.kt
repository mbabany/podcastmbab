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
            container.settings.settings.map { it.refreshIntervalH }.distinctUntilChanged().collect {
                runCatching { container.downloads.schedulePeriodicRefresh(it) }
            }
        }
    }
}
