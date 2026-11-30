package com.podcastmbab.data.repo

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.podcastmbab.data.db.PodcastEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** Spec 07 — réglages globaux. */
@kotlinx.serialization.Serializable
data class Settings(
    val skipForwardSec: Int = 30,
    val skipBackSec: Int = 15,
    val headsetNextPrevAsSkip: Boolean = true,
    val defaultSpeed: Float = 1.0f,
    /** Volume en dB, de -15 (plus bas) à +15 (amplifié). */
    val volumeDb: Int = 0,
    val normalizeVoices: Boolean = false,
    val rewindOnResumeSec: Int = 3,
    val skipIntroSec: Int = 0,
    val skipOutroSec: Int = 0,
    val autoPlayNext: Boolean = true,
    val wifiOnlyDownloads: Boolean = true,
    val autoDeletePlayed: Boolean = true,
    val refreshIntervalH: Int = 24,
    /** Spec 09 : sauter les intermédiaires de mesure d'audience (Podtrac, Podsights…). */
    val skipTrackingPrefixes: Boolean = true,
    /** Spec 09 : demander la version sans pubs insérées quand l'hébergeur le permet (Simplecast). */
    val stripInsertedAds: Boolean = true,
    /** Spec 09 étape 2 : second téléchargement pour comparer (hébergeurs à pubs dynamiques). */
    val compareSecondDownload: Boolean = true,
    /** Autoriser ce second téléchargement (et l'initialisation) en données mobiles. */
    val compareOnMobileData: Boolean = true,
    /** Spec 09 étape 3 : garder les 2 derniers fichiers supprimés par podcast pour l'analyse. */
    val keepForAnalysis: Boolean = true,
    /** Sauter les chapitres intitulés « pub », « sponsor »… */
    val skipAdChapters: Boolean = true,
    /** Petit son quand une pub est sautée. */
    val adSkipSound: Boolean = true,
    /** Spec 09 : streaming analysé (l'épisode écouté est capturé en entier et analysé pendant l'écoute). */
    val analyzeWhileStreaming: Boolean = true,
    /** Bloc identique entre épisodes : au-dessus = pub, en dessous = générique (spec 09). */
    val sharedAdMinSec: Int = 20,
    /** v0.7 : empreinte du son (reconnaît une pub réencodée d'un épisode à l'autre ; décodage sur le téléphone). */
    val audioFingerprint: Boolean = true,
) {
    /** URL audio réellement utilisée pour lire / télécharger (l'URL du flux reste intacte en base). */
    fun audioUrl(feedUrl: String): String =
        com.podcastmbab.data.remote.AudioUrls.clean(feedUrl, skipTrackingPrefixes, stripInsertedAds).url

    fun speedFor(p: PodcastEntity?) = p?.speedOverride ?: defaultSpeed
    fun introFor(p: PodcastEntity?) = p?.skipIntroSecOverride ?: skipIntroSec
    fun outroFor(p: PodcastEntity?) = p?.skipOutroSecOverride ?: skipOutroSec
    fun volumeFor(p: PodcastEntity?) = p?.volumeDbOverride ?: volumeDb

    companion object {
        val SKIP_STEPS = listOf(5, 10, 15, 30, 45, 60, 90)
        val REFRESH_INTERVALS = listOf(1, 3, 6, 12, 24, 48)
        const val MIN_SPEED = 0.5f
        const val MAX_SPEED = 3.0f
        const val MIN_VOLUME_DB = -15
        const val MAX_VOLUME_DB = 15
        const val MAX_SKIP_INTRO_OUTRO = 300
    }
}

private val Context.dataStore by preferencesDataStore("settings")

class SettingsRepository(private val context: Context) {
    private object K {
        val skipForward = intPreferencesKey("skipForwardSec")
        val skipBack = intPreferencesKey("skipBackSec")
        val headset = booleanPreferencesKey("headsetNextPrevAsSkip")
        val speed = floatPreferencesKey("defaultSpeed")
        val volume = intPreferencesKey("boostDb") // clé historique conservée
        val normalize = booleanPreferencesKey("normalizeVoices")
        val rewind = intPreferencesKey("rewindOnResumeSec")
        val intro = intPreferencesKey("skipIntroSec")
        val outro = intPreferencesKey("skipOutroSec")
        val autoNext = booleanPreferencesKey("autoPlayNext")
        val wifi = booleanPreferencesKey("wifiOnlyDownloads")
        val autoDelete = booleanPreferencesKey("autoDeletePlayed")
        val refresh = intPreferencesKey("refreshIntervalH")
        val skipPrefixes = booleanPreferencesKey("skipTrackingPrefixes")
        val stripAds = booleanPreferencesKey("stripInsertedAds")
        val compare = booleanPreferencesKey("compareSecondDownload")
        val compareMobile = booleanPreferencesKey("compareOnMobileData")
        val keepAnalysis = booleanPreferencesKey("keepForAnalysis")
        val skipAdChapters = booleanPreferencesKey("skipAdChapters")
        val adSound = booleanPreferencesKey("adSkipSound")
        val streamAnalysis = booleanPreferencesKey("analyzeWhileStreaming")
        val sharedAdMin = intPreferencesKey("sharedAdMinSec")
        val audioPrint = booleanPreferencesKey("audioFingerprint")
    }

    val settings: Flow<Settings> = context.dataStore.data.map { it.toSettings() }

    suspend fun current(): Settings = settings.first()

    private fun Preferences.toSettings(): Settings {
        val d = Settings()
        return Settings(
            skipForwardSec = this[K.skipForward] ?: d.skipForwardSec,
            skipBackSec = this[K.skipBack] ?: d.skipBackSec,
            headsetNextPrevAsSkip = this[K.headset] ?: d.headsetNextPrevAsSkip,
            defaultSpeed = this[K.speed] ?: d.defaultSpeed,
            volumeDb = this[K.volume] ?: d.volumeDb,
            normalizeVoices = this[K.normalize] ?: d.normalizeVoices,
            rewindOnResumeSec = this[K.rewind] ?: d.rewindOnResumeSec,
            skipIntroSec = this[K.intro] ?: d.skipIntroSec,
            skipOutroSec = this[K.outro] ?: d.skipOutroSec,
            autoPlayNext = this[K.autoNext] ?: d.autoPlayNext,
            wifiOnlyDownloads = this[K.wifi] ?: d.wifiOnlyDownloads,
            autoDeletePlayed = this[K.autoDelete] ?: d.autoDeletePlayed,
            refreshIntervalH = this[K.refresh] ?: d.refreshIntervalH,
            skipTrackingPrefixes = this[K.skipPrefixes] ?: d.skipTrackingPrefixes,
            stripInsertedAds = this[K.stripAds] ?: d.stripInsertedAds,
            compareSecondDownload = this[K.compare] ?: d.compareSecondDownload,
            compareOnMobileData = this[K.compareMobile] ?: d.compareOnMobileData,
            keepForAnalysis = this[K.keepAnalysis] ?: d.keepForAnalysis,
            skipAdChapters = this[K.skipAdChapters] ?: d.skipAdChapters,
            adSkipSound = this[K.adSound] ?: d.adSkipSound,
            analyzeWhileStreaming = this[K.streamAnalysis] ?: d.analyzeWhileStreaming,
            sharedAdMinSec = this[K.sharedAdMin] ?: d.sharedAdMinSec,
            audioFingerprint = this[K.audioPrint] ?: d.audioFingerprint,
        )
    }

    suspend fun update(transform: (Settings) -> Settings) {
        context.dataStore.edit { prefs ->
            val s = transform(prefs.toSettings())
            prefs[K.skipForward] = s.skipForwardSec.coerceIn(5, 90)
            prefs[K.skipBack] = s.skipBackSec.coerceIn(5, 90)
            prefs[K.headset] = s.headsetNextPrevAsSkip
            prefs[K.speed] = s.defaultSpeed.coerceIn(Settings.MIN_SPEED, Settings.MAX_SPEED)
            prefs[K.volume] = s.volumeDb.coerceIn(Settings.MIN_VOLUME_DB, Settings.MAX_VOLUME_DB)
            prefs[K.normalize] = s.normalizeVoices
            prefs[K.rewind] = s.rewindOnResumeSec.coerceIn(0, 10)
            prefs[K.intro] = s.skipIntroSec.coerceIn(0, Settings.MAX_SKIP_INTRO_OUTRO)
            prefs[K.outro] = s.skipOutroSec.coerceIn(0, Settings.MAX_SKIP_INTRO_OUTRO)
            prefs[K.autoNext] = s.autoPlayNext
            prefs[K.wifi] = s.wifiOnlyDownloads
            prefs[K.autoDelete] = s.autoDeletePlayed
            prefs[K.refresh] = s.refreshIntervalH
            prefs[K.skipPrefixes] = s.skipTrackingPrefixes
            prefs[K.stripAds] = s.stripInsertedAds
            prefs[K.compare] = s.compareSecondDownload
            prefs[K.compareMobile] = s.compareOnMobileData
            prefs[K.keepAnalysis] = s.keepForAnalysis
            prefs[K.skipAdChapters] = s.skipAdChapters
            prefs[K.adSound] = s.adSkipSound
            prefs[K.streamAnalysis] = s.analyzeWhileStreaming
            prefs[K.sharedAdMin] = s.sharedAdMinSec.coerceIn(5, 90)
            prefs[K.audioPrint] = s.audioFingerprint
        }
    }
}
