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
    /** Spec 09 étape 3 : 0 = analyse des pubs jamais proposée, 1 = acceptée, 2 = refusée. */
    @androidx.room.ColumnInfo(defaultValue = "0")
    val adInitState: Int = 0,
) {
    companion object {
        const val AD_INIT_PENDING = 0
        const val AD_INIT_ACCEPTED = 1
        const val AD_INIT_DECLINED = 2
    }
}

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
    /** Corbeille d'analyse : fichier audio gardé caché après suppression (spec 09 étape 3). */
    val analysisPath: String? = null,
    @androidx.room.ColumnInfo(defaultValue = "0")
    val analysisKeptAt: Long = 0,
    /** État de l'analyse des pubs de cet épisode. */
    @androidx.room.ColumnInfo(defaultValue = "'NONE'")
    val adAnalysis: AdAnalysisState = AdAnalysisState.NONE,
    /** Streaming analysé (spec 09) : fichier capturé pendant l'écoute = exactement les octets joués. */
    val streamPath: String? = null,
    @androidx.room.ColumnInfo(defaultValue = "0")
    val streamComplete: Boolean = false,
    @androidx.room.ColumnInfo(defaultValue = "0")
    val streamAt: Long = 0,
    /** URL réellement téléchargée pour le fichier local / la capture (null = inconnue, avant la v0.6.2). */
    val sourceUrl: String? = null,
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

/** CANCELLED : annulée par l'utilisateur (pas relancée automatiquement). */
enum class AdAnalysisState { NONE, PENDING, RUNNING, DONE, FAILED, CANCELLED }

/** Origine d'un segment de pub (spec 09). */
/** AUDIO : reconnu par l'empreinte du son (passage réencodé), v0.7. */
enum class AdSource { CHAPTER, MANUAL, DAI, FINGERPRINT, TRANSCRIPT, MODEL, AUDIO }

@Entity(
    tableName = "ad_segment",
    foreignKeys = [ForeignKey(
        entity = EpisodeEntity::class, parentColumns = ["id"], childColumns = ["episodeId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index("episodeId"), Index("fingerprintId")],
)
data class AdSegmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val episodeId: Long,
    val startMs: Long,
    val endMs: Long,
    val source: AdSource,
    /** 0..1 ; ≥ 0,8 = saut automatique pour DAI / empreinte. */
    val confidence: Float = 1f,
    val enabled: Boolean = true,
    /** Empreinte de la bibliothèque à l'origine du segment, le cas échéant. */
    val fingerprintId: Long? = null,
) {
    val durationMs get() = endMs - startMs
}

enum class FingerprintStatus { UNKNOWN, AD, JINGLE }

/** Bibliothèque d'empreintes : un bloc audio récurrent (pub ou générique), suite d'empreintes de trames MP3. */
@Entity(tableName = "ad_fingerprint", indices = [Index("podcastId")])
data class AdFingerprintEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Podcast où le bloc a été vu en premier (une pub peut ensuite être reconnue ailleurs). */
    val podcastId: Long?,
    /** Empreintes de trames, 8 octets chacune (big-endian). */
    val frames: ByteArray,
    val frameDurationUs: Int,
    val status: FingerprintStatus = FingerprintStatus.UNKNOWN,
    val occurrences: Int = 1,
    val firstSeenAt: Long = System.currentTimeMillis(),
    val lastSeenAt: Long = System.currentTimeMillis(),
    /** Extrait audio pour écouter « pub ou générique ? ». */
    val clipPath: String? = null,
    /** Comment le bloc a été trouvé : « dai » (comparaison) ou « shared » (commun à plusieurs épisodes). */
    val origin: String = "shared",
    /** « frames » : trames MP3 identiques à l'octet ; « audio » : empreinte du son (mots de 32 bits stockés sur 8 octets). */
    @androidx.room.ColumnInfo(defaultValue = "'frames'")
    val method: String = METHOD_FRAMES,
) {
    val isAudio get() = method == METHOD_AUDIO
    companion object {
        const val METHOD_FRAMES = "frames"
        const val METHOD_AUDIO = "audio"
    }
    val frameCount get() = frames.size / 8
    val durationMs get() = frameCount.toLong() * frameDurationUs / 1000

    override fun equals(other: Any?) = other is AdFingerprintEntity && other.id == id
    override fun hashCode() = id.hashCode()
}

/** Journal des analyses de pubs (onglet Analyses). */
@Entity(
    tableName = "ad_analysis_log",
    foreignKeys = [ForeignKey(
        entity = EpisodeEntity::class, parentColumns = ["id"], childColumns = ["episodeId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index("episodeId")],
)
data class AdAnalysisLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val episodeId: Long,
    val at: Long = System.currentTimeMillis(),
    /** download | stream | bootstrap | partial */
    val kind: String,
    /** Hébergeur détecté (simplecast, megaphone, art19…). */
    val host: String,
    /** Version sans pubs demandée à l'hébergeur (Simplecast). */
    val cleanVersion: Boolean,
    val compared: Boolean,
    val daiZones: Int,
    val newFingerprints: Int,
    /** Segments « bibliothèque » appliqués. */
    val libraryMatches: Int,
    /** Durée de pub sautée automatiquement dans l'épisode après l'analyse. */
    val adMs: Long,
    /** Octets téléchargés pour la seconde version. */
    val compareBytes: Long,
    /** Durée de calcul. */
    val tookMs: Long,
    val error: String? = null,
    /** Pourquoi il y a eu (ou non) une comparaison. */
    val note: String? = null,
)

data class AnalysisLogWithEpisode(
    @androidx.room.Embedded val log: AdAnalysisLogEntity,
    @androidx.room.Relation(parentColumn = "episodeId", entityColumn = "id")
    val episode: EpisodeEntity?,
)

/** Données d'un épisode jointes à son podcast (pour les listes et le lecteur). */
data class EpisodeWithPodcast(
    @androidx.room.Embedded val episode: EpisodeEntity,
    @androidx.room.Relation(parentColumn = "podcastId", entityColumn = "id")
    val podcast: PodcastEntity,
)
