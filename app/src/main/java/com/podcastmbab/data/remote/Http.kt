package com.podcastmbab.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

object Http {
    const val USER_AGENT = "podcastmbab/0.1 (Android podcast player)"

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().header("User-Agent", USER_AGENT).build())
        }
        .build()

    /** Renvoie le corps texte et l'URL finale (après redirections). */
    suspend fun getText(url: String): Pair<String, String> = withContext(Dispatchers.IO) {
        client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code} pour $url")
            resp.body!!.string() to resp.request.url.toString()
        }
    }

    suspend fun getBytes(url: String, rangeEnd: Long? = null): ByteArray? = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url).apply {
            if (rangeEnd != null) header("Range", "bytes=0-$rangeEnd")
        }.build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val body = resp.body ?: return@use null
            if (rangeEnd != null && resp.code == 200) {
                // Le serveur ignore Range : on ne lit que ce qui est nécessaire.
                body.byteStream().use { it.readNBytesCompat((rangeEnd + 1).toInt()) }
            } else body.bytes()
        }
    }
}

internal fun java.io.InputStream.readNBytesCompat(n: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    var remaining = n
    while (remaining > 0) {
        val r = read(buf, 0, minOf(buf.size, remaining))
        if (r < 0) break
        out.write(buf, 0, r)
        remaining -= r
    }
    return out.toByteArray()
}
