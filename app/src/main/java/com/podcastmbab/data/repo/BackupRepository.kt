package com.podcastmbab.data.repo

import androidx.room.withTransaction
import com.podcastmbab.data.db.AppDatabase
import com.podcastmbab.data.db.EpisodeEntity
import com.podcastmbab.data.db.PodcastEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Spec 11 — export / import manuel de toutes les données utilisateur (abonnements, réglages par podcast,
 * progression d'écoute, réglages globaux) dans un fichier JSON. Les fichiers audio ne sont pas inclus.
 */
class BackupRepository(
    private val db: AppDatabase,
    private val settings: SettingsRepository,
    private val podcasts: PodcastRepository,
) {
    @Serializable
    data class Backup(
        val format: String = "podcastmbab-backup",
        val version: Int = 1,
        val exportedAt: Long = System.currentTimeMillis(),
        val settings: Settings,
        val podcasts: List<PodcastBackup>,
    )

    @Serializable
    data class PodcastBackup(
        val feedUrl: String,
        val title: String,
        val author: String = "",
        val artworkUrl: String? = null,
        val subscribedAt: Long = 0,
        val speedOverride: Float? = null,
        val skipIntroSecOverride: Int? = null,
        val skipOutroSecOverride: Int? = null,
        val volumeDbOverride: Int? = null,
        val autoDownload: Boolean = false,
        val episodes: List<EpisodeBackup> = emptyList(),
    )

    /** Seuls les épisodes avec un état (en cours / écoutés) sont exportés, avec de quoi les recréer hors ligne. */
    @Serializable
    data class EpisodeBackup(
        val guid: String,
        val title: String,
        val audioUrl: String,
        val pubDate: Long = 0,
        val durationMs: Long = 0,
        val positionMs: Long = 0,
        val lastPlayedAt: Long = 0,
        val playedAt: Long? = null,
        val completed: Boolean = false,
    )

    data class ImportResult(val podcasts: Int, val episodes: Int)

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }

    suspend fun exportJson(): String {
        val list = db.podcastDao().getAll().map { p ->
            PodcastBackup(
                feedUrl = p.feedUrl, title = p.title, author = p.author, artworkUrl = p.artworkUrl,
                subscribedAt = p.subscribedAt, speedOverride = p.speedOverride,
                skipIntroSecOverride = p.skipIntroSecOverride, skipOutroSecOverride = p.skipOutroSecOverride,
                volumeDbOverride = p.volumeDbOverride, autoDownload = p.autoDownload,
                episodes = db.episodeDao().getForPodcast(p.id)
                    .filter { it.positionMs > 0 || it.completed || it.playedAt != null }
                    .map {
                        EpisodeBackup(
                            guid = it.guid, title = it.title, audioUrl = it.audioUrl, pubDate = it.pubDate,
                            durationMs = it.durationMs, positionMs = it.positionMs, lastPlayedAt = it.lastPlayedAt,
                            playedAt = it.playedAt, completed = it.completed,
                        )
                    },
            )
        }
        return json.encodeToString(Backup(settings = settings.current(), podcasts = list))
    }

    /**
     * Fusionne une sauvegarde : ajoute les abonnements manquants, applique les réglages par podcast
     * et la progression (sans effacer une progression plus récente déjà présente), puis les réglages globaux.
     * Les épisodes non sauvegardés seront récupérés au prochain rafraîchissement (sans pastille « nouveau »).
     */
    suspend fun importJson(text: String): ImportResult {
        val backup = json.decodeFromString<Backup>(text)
        require(backup.format == "podcastmbab-backup") { "Ce fichier n'est pas une sauvegarde podcastmbab" }
        var episodeCount = 0
        val importedPodcasts = mutableListOf<PodcastEntity>()
        db.withTransaction {
            for (pb in backup.podcasts) {
                val existing = db.podcastDao().getByFeed(pb.feedUrl)
                val base = existing ?: PodcastEntity(
                    feedUrl = pb.feedUrl, title = pb.title, author = pb.author, artworkUrl = pb.artworkUrl,
                    subscribedAt = pb.subscribedAt.takeIf { it > 0 } ?: System.currentTimeMillis(),
                )
                val merged = base.copy(
                    speedOverride = pb.speedOverride, skipIntroSecOverride = pb.skipIntroSecOverride,
                    skipOutroSecOverride = pb.skipOutroSecOverride, volumeDbOverride = pb.volumeDbOverride,
                    autoDownload = pb.autoDownload,
                )
                val podcastId = if (existing == null) db.podcastDao().insert(merged) else { db.podcastDao().update(merged); existing.id }
                importedPodcasts += merged.copy(id = podcastId)

                for (eb in pb.episodes) {
                    val ep = db.episodeDao().getByGuid(podcastId, eb.guid)
                    if (ep == null) {
                        db.episodeDao().insert(
                            EpisodeEntity(
                                podcastId = podcastId, guid = eb.guid, title = eb.title, audioUrl = eb.audioUrl,
                                pubDate = eb.pubDate, durationMs = eb.durationMs, positionMs = eb.positionMs,
                                lastPlayedAt = eb.lastPlayedAt, playedAt = eb.playedAt, completed = eb.completed,
                            )
                        )
                    } else if (eb.lastPlayedAt >= ep.lastPlayedAt || eb.completed && !ep.completed) {
                        if (eb.completed) db.episodeDao().setCompleted(ep.id, true, eb.playedAt ?: System.currentTimeMillis())
                        else db.episodeDao().updatePosition(ep.id, eb.positionMs, eb.lastPlayedAt)
                    }
                    episodeCount++
                }
            }
        }
        settings.update { backup.settings }
        // Récupère les autres épisodes en ligne, sans les marquer « nouveaux ».
        importedPodcasts.forEach { p -> runCatching { podcasts.refresh(p, markNew = false) } }
        return ImportResult(backup.podcasts.size, episodeCount)
    }
}
