package com.podcastmbab

import android.content.Context
import android.util.Xml
import com.podcastmbab.data.db.AppDatabase
import com.podcastmbab.data.remote.ITunesApi
import com.podcastmbab.data.remote.RssParser
import com.podcastmbab.data.repo.ChapterRepository
import com.podcastmbab.data.repo.DownloadRepository
import com.podcastmbab.data.repo.PodcastRepository
import com.podcastmbab.data.repo.SettingsRepository
import com.podcastmbab.player.PlaybackBridge
import com.podcastmbab.player.PlayerConnection

/** Injection manuelle (décision D1). */
class AppContainer(context: Context) {
    val db: AppDatabase = AppDatabase.build(context)
    val settings = SettingsRepository(context)
    val itunes = ITunesApi()
    val downloads = DownloadRepository(context, db, settings)
    val podcasts = PodcastRepository(db, RssParser { Xml.newPullParser() }) { downloads }
    val chapters = ChapterRepository(db, settings)
    val backup = com.podcastmbab.data.repo.BackupRepository(db, settings, podcasts)
    val ads = com.podcastmbab.ads.AdAnalyzer(context, db, settings)
    val analysisQueue = com.podcastmbab.data.repo.AnalysisQueue(context)
    /** Spec 09 — streaming analysé : capture de la version jouée, analysée pendant l'écoute. */
    val streams = com.podcastmbab.player.StreamCaptures(context, db, settings).apply {
        onProgress = { id, file, complete ->
            if (complete) ads.analyze(id, allowCompare = ads.compareAllowedNow(), kind = "stream") { player.state.value.episodeId }
            else ads.matchPartial(id, file)
        }
        onEvict = { id, file -> downloads.keepStreamForAnalysis(id, file) }
    }
    val playback = PlaybackBridge()
    val player = PlayerConnection(context)
    /** Portée applicative pour les écritures déclenchées depuis l'UI (survit aux changements d'écran). */
    val appScope = kotlinx.coroutines.MainScope()
}
