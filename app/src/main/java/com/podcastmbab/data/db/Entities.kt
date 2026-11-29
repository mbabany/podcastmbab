package com.podcastmbab.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "podcast", indices = [Index(value = ["feedUrl"], unique = true)])
data class PodcastEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val feedUrl: String,
    val title: String,
    val author: String = "",
    val artworkUrl: String? = null,
    val description: String = "",
    val subscribedAt: Long = System.currentTimeMillis(),
    val lastRefreshAt: Long = 0,
    // Surcharges par podcast (spec 07) — null = réglage global
    val speedOverride: Float? = null,
    val skipIntroSecOverride: Int? = null,
    val skipOutroSecOverride: Int? = null,
    val autoDownload: Boolean = false,
    /** Volume en dB (-15..+15), null = réglage global (spec 05/07). */
    val volumeDbOverride: Int? = null,
)

enum class DownloadState { NONE, QUEUED, RUNNING, DONE, FAILED }

@Entity(
    tableName = "episode",
    foreignKeys = [ForeignKey(
        entity = PodcastEntity::class, parentColumns = ["id"], childColumns = ["podcastId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index(value = ["podcastId", "guid"], unique = true), Index("pubDate")],
)
data class EpisodeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val podcastId: Long,
    val guid: String,
    val title: String,
    val description: String = "",
    val pubDate: Long = 0,
    val durationMs: Long = 0,
    val audioUrl: String,
    val chaptersUrl: String? = null,
    val imageUrl: String? = null,
    // État de lecture
    val positionMs: Long = 0,
    val lastPlayedAt: Long = 0,
    val playedAt: Long? = null,
    val completed: Boolean = false,
    // Téléchargement
    val downloadState: DownloadState = DownloadState.NONE,
    val downloadProgress: Int = 0,
    val localPath: String? = null,
    /** Nouvel épisode apparu après l'abonnement, pas encore vu (spec 03 : pastille). */
    @androidx.room.ColumnInfo(defaultValue = "0")
    val isNew: Boolean = false,
    /** Présent dans l'onglet Nouveautés (arrivé après l'abonnement, pas encore retiré). Spec 03. */
    @androidx.room.ColumnInfo(defaultValue = "0")
    val inInbox: Boolean = false,
) {
    val isStarted: Boolean get() = positionMs > 0 && !completed
}

enum class ChapterSource { JSON, ID3, DESCRIPTION }

@Entity(
    tableName = "chapter",
    foreignKeys = [ForeignKey(
        entity = EpisodeEntity::class, parentColumns = ["id"], childColumns = ["episodeId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index("episodeId")],
)
data class ChapterEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val episodeId: Long,
    val idx: Int,
    val startMs: Long,
    val endMs: Long,
    val title: String,
    val imageUrl: String? = null,
    val url: String? = null,
    val source: ChapterSource,
    val isAd: Boolean = false,
)

/** Données d'un épisode jointes à son podcast (pour les listes et le lecteur). */
data class EpisodeWithPodcast(
    @androidx.room.Embedded val episode: EpisodeEntity,
    @androidx.room.Relation(parentColumn = "podcastId", entityColumn = "id")
    val podcast: PodcastEntity,
)
