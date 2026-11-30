package com.podcastmbab.data.repo

import com.podcastmbab.data.db.AppDatabase
import com.podcastmbab.data.db.ChapterEntity
import com.podcastmbab.data.db.ChapterSource
import com.podcastmbab.data.db.EpisodeEntity
import com.podcastmbab.data.remote.ChapterJsonParser
import com.podcastmbab.data.remote.ChapterUtils
import com.podcastmbab.data.remote.DescriptionTimestamps
import com.podcastmbab.data.remote.Http
import com.podcastmbab.data.remote.Id3ChapterParser
import com.podcastmbab.data.remote.ParsedChapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile

/** Spec 06 — résolution des chapitres : JSON > ID3 > description. */
class ChapterRepository(private val db: AppDatabase, private val settings: SettingsRepository) {
    private val dao = db.chapterDao()
    private val mutex = Mutex()
    private val attempted = mutableSetOf<Long>()

    fun observe(episodeId: Long) = dao.observe(episodeId)

    suspend fun ensureChapters(episode: EpisodeEntity, force: Boolean = false) = mutex.withLock {
        if (!force && (episode.id in attempted || dao.get(episode.id).isNotEmpty())) return@withLock
        attempted += episode.id
        val (source, raw) = resolve(episode) ?: return@withLock
        val chapters = ChapterUtils.normalize(raw, episode.durationMs).mapIndexed { i, c ->
            ChapterEntity(
                episodeId = episode.id, idx = i, startMs = c.startMs, endMs = c.endMs ?: c.startMs,
                title = c.title, imageUrl = c.imageUrl, url = c.url, source = source,
                isAd = ChapterUtils.isAdTitle(c.title),
            )
        }
        dao.replace(episode.id, chapters)
        // Spec 09 : les chapitres « pub / sponsor » deviennent des segments de pub (saut selon skipAdChapters).
        db.adDao().replaceSegments(
            episode.id, com.podcastmbab.data.db.AdSource.CHAPTER,
            chapters.filter { it.isAd && it.endMs > it.startMs }.map {
                com.podcastmbab.data.db.AdSegmentEntity(
                    episodeId = episode.id, startMs = it.startMs, endMs = it.endMs,
                    source = com.podcastmbab.data.db.AdSource.CHAPTER,
                )
            },
        )
    }

    private suspend fun resolve(e: EpisodeEntity): Pair<ChapterSource, List<ParsedChapter>>? {
        e.chaptersUrl?.let { url ->
            runCatching { ChapterJsonParser.parse(Http.getText(url).first) }
                .getOrNull()?.takeIf { it.isNotEmpty() }?.let { return ChapterSource.JSON to it }
        }
        runCatching { readId3(e) }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?.let { return ChapterSource.ID3 to it }
        DescriptionTimestamps.extractChapters(e.description, e.durationMs)
            .takeIf { it.isNotEmpty() }?.let { return ChapterSource.DESCRIPTION to it }
        return null
    }

    private suspend fun readId3(e: EpisodeEntity): List<ParsedChapter> = withContext(Dispatchers.IO) {
        val local = e.localPath?.let(::File)?.takeIf { it.exists() }
        if (local != null) {
            RandomAccessFile(local, "r").use { f ->
                val header = ByteArray(10).also { f.readFully(it) }
                val size = Id3ChapterParser.tagSize(header) ?: return@withContext emptyList()
                val bytes = ByteArray(minOf(size, MAX_TAG, f.length().toInt()))
                f.seek(0); f.readFully(bytes)
                Id3ChapterParser.parse(bytes)
            }
        } else {
            if (!e.audioUrl.substringBefore('?').endsWith(".mp3", ignoreCase = true)) return@withContext emptyList()
            // Même URL que la lecture : les chapitres ID3 d'une version sans pubs insérées sont bien alignés.
            val url = settings.current().audioUrl(e.audioUrl)
            val header = Http.getBytes(url, rangeEnd = 9) ?: return@withContext emptyList()
            val size = Id3ChapterParser.tagSize(header) ?: return@withContext emptyList()
            val bytes = Http.getBytes(url, rangeEnd = minOf(size, MAX_TAG).toLong() - 1) ?: return@withContext emptyList()
            Id3ChapterParser.parse(bytes)
        }
    }

    private companion object { const val MAX_TAG = 4 * 1024 * 1024 }
}
