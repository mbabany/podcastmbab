package com.podcastmbab.data.repo

import androidx.room.withTransaction
import com.podcastmbab.data.db.AppDatabase
import com.podcastmbab.data.db.EpisodeEntity
import com.podcastmbab.data.db.PodcastEntity
import com.podcastmbab.data.remote.Http
import com.podcastmbab.data.remote.ParsedFeed
import com.podcastmbab.data.remote.RssParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class PodcastRepository(
    private val db: AppDatabase,
    private val rss: RssParser,
    private val downloads: () -> DownloadRepository,
) {
    private val podcasts = db.podcastDao()
    private val episodes = db.episodeDao()

    fun observeSubscriptions() = podcasts.observeAll()
    fun observeSubscribedFeeds() = podcasts.observeFeedUrls()
    fun observePodcast(id: Long) = podcasts.observe(id)
    fun observeEpisodes(podcastId: Long) = episodes.observeForPodcast(podcastId)
    fun observeLatest() = episodes.observeLatest()
    fun observeInbox() = episodes.observeInbox()
    suspend fun clearInbox() = episodes.clearInbox()
    suspend fun removeFromInbox(id: Long) = episodes.removeFromInbox(id)
    fun observeInProgress() = episodes.observeInProgress()
    fun observeEpisode(id: Long) = episodes.observeWithPodcast(id)
    fun observeDownloads() = episodes.observeDownloads()
    fun observeNewCounts() = podcasts.observeNewCounts()

    /** Pastille : effacée quand on ouvre le podcast (spec 03 AC6). */
    suspend fun clearNew(podcastId: Long) = episodes.clearNew(podcastId)

    suspend fun fetchFeed(feedUrl: String): Pair<ParsedFeed, String> = withContext(Dispatchers.IO) {
        val (xml, finalUrl) = Http.getText(feedUrl)
        rss.parse(xml) to finalUrl
    }

    /** Spec 02 AC3/AC4. Renvoie l'id du podcast. */
    suspend fun subscribe(feedUrl: String, fallbackArtwork: String? = null): Long {
        podcasts.getByFeed(feedUrl)?.let { return it.id }
        val (feed, _) = fetchFeed(feedUrl)
        val id = podcasts.insert(
            PodcastEntity(
                feedUrl = feedUrl,
                title = feed.title.ifEmpty { feedUrl },
                author = feed.author,
                artworkUrl = feed.imageUrl ?: fallbackArtwork,
                description = feed.description,
                lastRefreshAt = System.currentTimeMillis(),
            )
        )
        upsertEpisodes(id, feed, markNew = false) // spec 03 AC6 : rien n'est « nouveau » à l'abonnement
        return id
    }

    suspend fun unsubscribe(podcastId: Long) {
        // AC4 : on supprime aussi les fichiers téléchargés
        episodes.getForPodcast(podcastId).forEach { e ->
            downloads().cancel(e.id)
            e.localPath?.let { File(it).delete() }
            e.analysisPath?.let { File(it).delete() } // corbeille d'analyse
        }
        podcasts.delete(podcastId)
    }

    /** Rafraîchit un podcast ; renvoie les épisodes nouvellement insérés. */
    suspend fun refresh(podcast: PodcastEntity, markNew: Boolean = true): List<EpisodeEntity> {
        val (feed, finalUrl) = fetchFeed(podcast.feedUrl)
        val updated = podcast.copy(
            title = feed.title.ifEmpty { podcast.title },
            author = feed.author.ifEmpty { podcast.author },
            artworkUrl = feed.imageUrl ?: podcast.artworkUrl,
            description = feed.description.ifEmpty { podcast.description },
            lastRefreshAt = System.currentTimeMillis(),
            feedUrl = if (finalUrl != podcast.feedUrl && podcasts.getByFeed(finalUrl) == null) finalUrl else podcast.feedUrl,
        )
        podcasts.update(updated)
        return upsertEpisodes(podcast.id, feed, markNew = markNew)
    }

    suspend fun refreshAll(): List<EpisodeEntity> =
        podcasts.getAll().flatMap { p -> runCatching { refresh(p) }.getOrDefault(emptyList()) }

    private suspend fun upsertEpisodes(podcastId: Long, feed: ParsedFeed, markNew: Boolean): List<EpisodeEntity> {
        val inserted = mutableListOf<EpisodeEntity>()
        db.withTransaction {
            for (e in feed.episodes) {
                val existing = episodes.getByGuid(podcastId, e.guid)
                if (existing == null) {
                    val entity = EpisodeEntity(
                        podcastId = podcastId, guid = e.guid, title = e.title, description = e.description,
                        pubDate = e.pubDate, durationMs = e.durationMs, audioUrl = e.audioUrl,
                        chaptersUrl = e.chaptersUrl, imageUrl = e.imageUrl, isNew = markNew, inInbox = markNew,
                    )
                    val id = episodes.insert(entity)
                    if (id > 0) inserted += entity.copy(id = id)
                } else {
                    // AC2 : ne jamais écraser la position / l'état de téléchargement
                    episodes.updateFeedFields(
                        existing.id, e.title, e.description, e.pubDate, e.durationMs,
                        e.audioUrl, e.chaptersUrl, e.imageUrl,
                    )
                }
            }
        }
        return inserted
    }

    suspend fun setCompleted(episodeId: Long, completed: Boolean) = episodes.setCompleted(episodeId, completed)

    suspend fun updatePodcast(p: PodcastEntity) = podcasts.update(p)
}
