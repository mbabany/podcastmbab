package com.podcastmbab.data.remote

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URLEncoder
import java.util.Locale

@Serializable
data class ITunesResponse(val resultCount: Int = 0, val results: List<ITunesPodcast> = emptyList())

@Serializable
data class ITunesPodcast(
    val collectionId: Long = 0,
    val collectionName: String = "",
    val artistName: String = "",
    val artworkUrl600: String? = null,
    val artworkUrl100: String? = null,
    val feedUrl: String? = null,
    val trackCount: Int = 0,
    val primaryGenreName: String? = null,
)

/** Spec 02 — recherche via Apple iTunes Search API (sans clé). */
class ITunesApi {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun search(term: String, country: String = Locale.getDefault().country.ifBlank { "FR" }): List<ITunesPodcast> {
        val q = URLEncoder.encode(term.trim(), "UTF-8")
        val url = "https://itunes.apple.com/search?media=podcast&entity=podcast&limit=50&term=$q&country=$country"
        val (body, _) = Http.getText(url)
        return parse(body)
    }

    fun parse(body: String): List<ITunesPodcast> =
        json.decodeFromString<ITunesResponse>(body).results.filter { !it.feedUrl.isNullOrBlank() } // AC2
}
