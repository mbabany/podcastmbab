package com.podcastmbab.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

data class NewCount(val podcastId: Long, val count: Int)

/** Statistiques (onglet Analyses). */
data class SourceStat(val source: AdSource, val count: Int, val totalMs: Long)
data class PodcastAdStat(val podcastId: Long, val count: Int, val totalMs: Long, val episodes: Int)
data class StatusCount(val status: FingerprintStatus, val count: Int)
data class LogTotals(val analyses: Int, val compared: Int, val compareBytes: Long, val tookMs: Long)

@Dao
interface PodcastDao {
    @Query("SELECT * FROM podcast ORDER BY title COLLATE NOCASE")
    fun observeAll(): Flow<List<PodcastEntity>>

    @Query("SELECT * FROM podcast")
    suspend fun getAll(): List<PodcastEntity>

    @Query("SELECT * FROM podcast WHERE id = :id")
    fun observe(id: Long): Flow<PodcastEntity?>

    @Query("SELECT * FROM podcast WHERE id = :id")
    suspend fun get(id: Long): PodcastEntity?

    @Query("SELECT * FROM podcast WHERE feedUrl = :feedUrl")
    suspend fun getByFeed(feedUrl: String): PodcastEntity?

    /** Nombre de nouveaux épisodes par podcast (pastilles de la grille). */
    @Query("SELECT podcastId AS podcastId, COUNT(*) AS count FROM episode WHERE isNew = 1 GROUP BY podcastId")
    fun observeNewCounts(): Flow<List<NewCount>>

    /** Spec 09 étape 3 : podcasts pour lesquels l'analyse des pubs n'a pas encore été proposée. */
    @Query("SELECT * FROM podcast WHERE adInitState = 0 ORDER BY subscribedAt DESC")
    fun observePendingAdInit(): Flow<List<PodcastEntity>>

    @Query("UPDATE podcast SET adInitState = :state WHERE id = :id")
    suspend fun setAdInit(id: Long, state: Int)

    @Query("SELECT feedUrl FROM podcast")
    fun observeFeedUrls(): Flow<List<String>>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(p: PodcastEntity): Long

    @Update
    suspend fun update(p: PodcastEntity)

    @Query("DELETE FROM podcast WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface EpisodeDao {
    @Query("SELECT * FROM episode WHERE podcastId = :podcastId ORDER BY pubDate DESC")
    fun observeForPodcast(podcastId: Long): Flow<List<EpisodeEntity>>

    @Transaction
    @Query("SELECT * FROM episode ORDER BY pubDate DESC LIMIT :limit")
    fun observeLatest(limit: Int = 200): Flow<List<EpisodeWithPodcast>>

    /** Onglet Nouveautés : uniquement les épisodes arrivés après l'abonnement et pas encore retirés. */
    @Transaction
    @Query("SELECT * FROM episode WHERE inInbox = 1 ORDER BY pubDate DESC")
    fun observeInbox(): Flow<List<EpisodeWithPodcast>>

    @Query("UPDATE episode SET inInbox = 0 WHERE inInbox = 1")
    suspend fun clearInbox()

    @Query("UPDATE episode SET inInbox = 0 WHERE id = :id")
    suspend fun removeFromInbox(id: Long)

    @Transaction
    @Query("SELECT * FROM episode WHERE positionMs > 0 AND completed = 0 ORDER BY lastPlayedAt DESC")
    fun observeInProgress(): Flow<List<EpisodeWithPodcast>>

    /** Spec 04 — onglet Téléchargements : tout ce qui n'est pas à l'état NONE. */
    @Transaction
    @Query(
        """SELECT * FROM episode WHERE downloadState != 'NONE'
           ORDER BY CASE downloadState WHEN 'RUNNING' THEN 0 WHEN 'QUEUED' THEN 1 WHEN 'FAILED' THEN 2 ELSE 3 END,
           pubDate DESC"""
    )
    fun observeDownloads(): Flow<List<EpisodeWithPodcast>>

    @Transaction
    @Query("SELECT * FROM episode WHERE id = :id")
    fun observeWithPodcast(id: Long): Flow<EpisodeWithPodcast?>

    @Transaction
    @Query("SELECT * FROM episode WHERE id = :id")
    suspend fun getWithPodcast(id: Long): EpisodeWithPodcast?

    @Query("SELECT * FROM episode WHERE id = :id")
    suspend fun get(id: Long): EpisodeEntity?

    @Query("SELECT * FROM episode WHERE podcastId = :podcastId")
    suspend fun getForPodcast(podcastId: Long): List<EpisodeEntity>

    @Query("SELECT * FROM episode WHERE podcastId = :podcastId AND guid = :guid")
    suspend fun getByGuid(podcastId: Long, guid: String): EpisodeEntity?

    @Query("SELECT * FROM episode WHERE completed = 1 AND localPath IS NOT NULL AND playedAt < :before")
    suspend fun getCompletedDownloadedBefore(before: Long): List<EpisodeEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(e: EpisodeEntity): Long

    /** Mise à jour des métadonnées issues du flux sans toucher l'état de lecture / téléchargement (spec 03 AC2). */
    @Query(
        """UPDATE episode SET title = :title, description = :description, pubDate = :pubDate,
           durationMs = CASE WHEN :durationMs > 0 THEN :durationMs ELSE durationMs END,
           audioUrl = :audioUrl, chaptersUrl = :chaptersUrl, imageUrl = :imageUrl
           WHERE id = :id"""
    )
    suspend fun updateFeedFields(
        id: Long, title: String, description: String, pubDate: Long, durationMs: Long,
        audioUrl: String, chaptersUrl: String?, imageUrl: String?,
    )

    @Query("UPDATE episode SET streamPath = :path, streamComplete = :complete, streamAt = :at WHERE id = :id")
    suspend fun setStream(id: Long, path: String?, complete: Boolean, at: Long)

    @Query("SELECT * FROM episode WHERE streamPath IS NOT NULL ORDER BY streamAt DESC")
    suspend fun getStreamed(): List<EpisodeEntity>

    @Transaction
    @Query("SELECT * FROM episode WHERE adAnalysis IN ('PENDING', 'RUNNING') ORDER BY adAnalysis DESC")
    fun observeAnalysesInProgress(): Flow<List<EpisodeWithPodcast>>

    @Query("SELECT * FROM episode WHERE adAnalysis IN ('PENDING', 'RUNNING')")
    suspend fun getAnalysesInProgress(): List<EpisodeEntity>

    @Query("UPDATE episode SET sourceUrl = :url WHERE id = :id")
    suspend fun setSourceUrl(id: Long, url: String?)

    /** Fichiers audio présents dont l'URL d'origine est inconnue (téléchargés avant la v0.6.2). */
    @Query("SELECT * FROM episode WHERE sourceUrl IS NULL AND (localPath IS NOT NULL OR analysisPath IS NOT NULL)")
    suspend fun getFilesWithUnknownSource(): List<EpisodeEntity>

    /** Épisodes dont un fichier audio est présent (téléchargé, corbeille d'analyse, streaming complet). */
    @Query("SELECT * FROM episode WHERE localPath IS NOT NULL OR analysisPath IS NOT NULL OR (streamPath IS NOT NULL AND streamComplete = 1)")
    suspend fun getWithAudioFiles(): List<EpisodeEntity>

    @Query("SELECT * FROM episode WHERE localPath IS NOT NULL AND adAnalysis = 'NONE'")
    suspend fun getDownloadedNotAnalyzed(): List<EpisodeEntity>

    @Query("UPDATE episode SET adAnalysis = :state WHERE id = :id")
    suspend fun setAdAnalysis(id: Long, state: AdAnalysisState)

    @Query("UPDATE episode SET analysisPath = :path, analysisKeptAt = :keptAt WHERE id = :id")
    suspend fun setAnalysisPath(id: Long, path: String?, keptAt: Long)

    @Query("SELECT * FROM episode WHERE analysisPath IS NOT NULL AND podcastId = :podcastId ORDER BY analysisKeptAt DESC")
    suspend fun getAnalysisKept(podcastId: Long): List<EpisodeEntity>

    @Query("SELECT * FROM episode WHERE analysisPath IS NOT NULL")
    suspend fun getAllAnalysisKept(): List<EpisodeEntity>

    @Query("SELECT * FROM episode WHERE analysisPath IS NOT NULL")
    fun observeAllAnalysisKept(): Flow<List<EpisodeEntity>>

    @Query("SELECT * FROM episode WHERE podcastId = :podcastId ORDER BY pubDate DESC LIMIT :limit")
    suspend fun getRecent(podcastId: Long, limit: Int): List<EpisodeEntity>

    @Query("UPDATE episode SET isNew = 0 WHERE podcastId = :podcastId AND isNew = 1")
    suspend fun clearNew(podcastId: Long)

    @Query("UPDATE episode SET isNew = 0 WHERE id = :id AND isNew = 1")
    suspend fun clearNewEpisode(id: Long)

    @Query("UPDATE episode SET positionMs = :positionMs, lastPlayedAt = :now WHERE id = :id")
    suspend fun updatePosition(id: Long, positionMs: Long, now: Long = System.currentTimeMillis())

    @Query("UPDATE episode SET completed = :completed, playedAt = :playedAt, positionMs = CASE WHEN :completed THEN 0 ELSE positionMs END WHERE id = :id")
    suspend fun setCompleted(id: Long, completed: Boolean, playedAt: Long? = if (completed) System.currentTimeMillis() else null)

    @Query("UPDATE episode SET durationMs = :durationMs WHERE id = :id AND durationMs != :durationMs")
    suspend fun updateDuration(id: Long, durationMs: Long)

    @Query("UPDATE episode SET downloadState = :state, downloadProgress = :progress, localPath = :localPath WHERE id = :id")
    suspend fun updateDownload(id: Long, state: DownloadState, progress: Int, localPath: String?)

    @Query("UPDATE episode SET downloadProgress = :progress, downloadState = 'RUNNING' WHERE id = :id")
    suspend fun updateDownloadProgress(id: Long, progress: Int)
}

@Dao
interface ChapterDao {
    @Query("SELECT * FROM chapter WHERE episodeId = :episodeId ORDER BY idx")
    fun observe(episodeId: Long): Flow<List<ChapterEntity>>

    @Query("SELECT * FROM chapter WHERE episodeId = :episodeId ORDER BY idx")
    suspend fun get(episodeId: Long): List<ChapterEntity>

    @Query("DELETE FROM chapter WHERE episodeId = :episodeId")
    suspend fun deleteFor(episodeId: Long)

    @Insert
    suspend fun insertAll(chapters: List<ChapterEntity>)

    @Transaction
    suspend fun replace(episodeId: Long, chapters: List<ChapterEntity>) {
        deleteFor(episodeId)
        insertAll(chapters)
    }
}

@Dao
interface AdDao {
    // ---- Segments
    @Query("SELECT * FROM ad_segment WHERE episodeId = :episodeId ORDER BY startMs")
    fun observeSegments(episodeId: Long): Flow<List<AdSegmentEntity>>

    @Query("SELECT * FROM ad_segment WHERE episodeId = :episodeId ORDER BY startMs")
    suspend fun getSegments(episodeId: Long): List<AdSegmentEntity>

    @Insert
    suspend fun insertSegments(segments: List<AdSegmentEntity>)

    @Query("DELETE FROM ad_segment WHERE episodeId = :episodeId AND source = :source")
    suspend fun deleteSegments(episodeId: Long, source: AdSource)

    @Query("DELETE FROM ad_segment WHERE id = :id")
    suspend fun deleteSegment(id: Long)

    @Query("UPDATE ad_segment SET enabled = :enabled WHERE id = :id")
    suspend fun setSegmentEnabled(id: Long, enabled: Boolean)

    /** Confirmation d'une empreinte : tous ses segments suivent (saut auto si pub, désactivés si générique). */
    @Query("UPDATE ad_segment SET confidence = :confidence, enabled = :enabled WHERE fingerprintId = :fingerprintId")
    suspend fun updateForFingerprint(fingerprintId: Long, confidence: Float, enabled: Boolean)

    @Transaction
    suspend fun replaceSegments(episodeId: Long, source: AdSource, segments: List<AdSegmentEntity>) {
        deleteSegments(episodeId, source)
        if (segments.isNotEmpty()) insertSegments(segments)
    }

    // ---- Bibliothèque d'empreintes
    @Query("SELECT * FROM ad_fingerprint")
    suspend fun getFingerprints(): List<AdFingerprintEntity>

    @Query("SELECT * FROM ad_fingerprint ORDER BY CASE status WHEN 'UNKNOWN' THEN 0 WHEN 'AD' THEN 1 ELSE 2 END, lastSeenAt DESC")
    fun observeFingerprints(): Flow<List<AdFingerprintEntity>>

    @Query("SELECT COUNT(*) FROM ad_fingerprint WHERE status = 'UNKNOWN'")
    fun observeUnknownCount(): Flow<Int>

    @Insert
    suspend fun insertFingerprint(fp: AdFingerprintEntity): Long

    @Query("UPDATE ad_fingerprint SET occurrences = occurrences + 1, lastSeenAt = :now WHERE id = :id")
    suspend fun bumpFingerprint(id: Long, now: Long = System.currentTimeMillis())

    @Query("UPDATE ad_fingerprint SET status = :status WHERE id = :id")
    suspend fun setFingerprintStatus(id: Long, status: FingerprintStatus)

    @Query("UPDATE ad_fingerprint SET clipPath = :clipPath WHERE id = :id")
    suspend fun setClip(id: Long, clipPath: String?)

    @Query("DELETE FROM ad_fingerprint WHERE id = :id")
    suspend fun deleteFingerprint(id: Long)

    @Query("DELETE FROM ad_fingerprint")
    suspend fun deleteAllFingerprints()

    @Query("DELETE FROM ad_segment WHERE source IN ('FINGERPRINT', 'AUDIO')")
    suspend fun deleteAllFingerprintSegments()

    // ---- Journal et statistiques (onglet Analyses)
    @Insert
    suspend fun insertLog(log: AdAnalysisLogEntity)

    @Transaction
    @Query("SELECT * FROM ad_analysis_log ORDER BY at DESC LIMIT :limit")
    fun observeLogs(limit: Int = 100): Flow<List<AnalysisLogWithEpisode>>

    @Query("SELECT COUNT(*) AS analyses, COALESCE(SUM(compared), 0) AS compared, COALESCE(SUM(compareBytes), 0) AS compareBytes, COALESCE(SUM(tookMs), 0) AS tookMs FROM ad_analysis_log WHERE kind != 'partial'")
    fun observeLogTotals(): Flow<LogTotals>

    @Query("SELECT source, COUNT(*) AS count, COALESCE(SUM(endMs - startMs), 0) AS totalMs FROM ad_segment WHERE enabled = 1 GROUP BY source")
    fun observeSourceStats(): Flow<List<SourceStat>>

    @Query(
        """SELECT e.podcastId AS podcastId, COUNT(s.id) AS count, COALESCE(SUM(s.endMs - s.startMs), 0) AS totalMs,
           COUNT(DISTINCT s.episodeId) AS episodes
           FROM ad_segment s JOIN episode e ON e.id = s.episodeId WHERE s.enabled = 1 GROUP BY e.podcastId"""
    )
    fun observePodcastStats(): Flow<List<PodcastAdStat>>

    @Query("SELECT status, COUNT(*) AS count FROM ad_fingerprint GROUP BY status")
    fun observeStatusCounts(): Flow<List<StatusCount>>
}
