package com.podcastmbab.player

import android.content.Context
import android.util.Log
import com.podcastmbab.data.db.AppDatabase
import com.podcastmbab.data.remote.Http
import com.podcastmbab.data.repo.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Spec 09 — streaming analysé. À la lecture d'un épisode non téléchargé, on fige UNE version assemblée par le
 * serveur (URL finale après redirections), on la télécharge en entier en arrière-plan, et le lecteur lit ce même
 * fichier au fur et à mesure ([CaptureDataSource]). Les pubs détectées sur ce fichier valent donc pour l'écoute.
 */
class StreamCaptures(
    private val context: Context,
    private val db: AppDatabase,
    private val settings: SettingsRepository,
) {
    /** Une capture en cours ou terminée (accès concurrent : lecteur, téléchargement, analyse). */
    class Capture(val episodeId: Long, val file: File) {
        @Volatile var written = 0L
        @Volatile var totalLength = -1L
        @Volatile var done = false
        @Volatile var error: String? = null
        val headers = CountDownLatch(1)
        internal var job: Job? = null

        fun awaitHeaders(timeoutMs: Long) {
            if (!headers.await(timeoutMs, TimeUnit.MILLISECONDS)) throw IOException("Délai dépassé (en-têtes)")
            error?.let { throw IOException(it) }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Progression des captures en cours (onglet Analyses). */
    data class Progress(val written: Long, val total: Long, val done: Boolean, val error: String?)
    private val _progress = kotlinx.coroutines.flow.MutableStateFlow<Map<Long, Progress>>(emptyMap())
    val progress: kotlinx.coroutines.flow.StateFlow<Map<Long, Progress>> = _progress
    private fun publish(c: Capture) {
        _progress.value = _progress.value + (c.episodeId to Progress(c.written, c.totalLength, c.done, c.error))
    }
    private val captures = ConcurrentHashMap<Long, Capture>()

    /** Appelé quand assez de données (début) ou tout le fichier sont disponibles : analyse partielle / complète. */
    var onProgress: (suspend (episodeId: Long, file: File, complete: Boolean) -> Unit)? = null

    val dir: File get() = File(context.filesDir, "stream").apply { mkdirs() }

    private val pendingUrls = ConcurrentHashMap<Long, String>()

    fun get(episodeId: Long): Capture? = captures[episodeId]

    /** Enregistre l'URL à capturer ; la capture ne démarre qu'à l'ouverture par le lecteur ([ensure]). */
    fun register(episodeId: Long, url: String) { pendingUrls[episodeId] = url }

    /** Capture existante (sans erreur) ou démarrée maintenant à partir de l'URL enregistrée. */
    fun ensure(episodeId: Long): Capture? {
        captures[episodeId]?.takeIf { it.error == null }?.let { return it }
        val url = pendingUrls[episodeId] ?: return null
        return start(episodeId, url)
    }

    /** URI à donner au lecteur pour lire la capture. */
    fun uriFor(episodeId: Long) = "$SCHEME://$episodeId/episode.mp3"

    /** Démarre (ou réutilise) la capture de [url] pour l'épisode. */
    fun start(episodeId: Long, url: String): Capture {
        captures[episodeId]?.let { if (it.error == null) return it }
        val file = File(dir, "$episodeId.mp3")
        file.delete()
        val cap = Capture(episodeId, file)
        captures[episodeId] = cap
        cap.job = scope.launch {
            var partialDone = false
            try {
                Http.client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                    val body = resp.body ?: throw IOException("Corps vide")
                    cap.totalLength = body.contentLength()
                    db.episodeDao().setStream(episodeId, file.path, false, System.currentTimeMillis())
                    db.episodeDao().setSourceUrl(episodeId, url)
                    cap.headers.countDown()
                    FileOutputStream(file).use { out ->
                        body.byteStream().use { inp ->
                            val buf = ByteArray(64 * 1024)
                            while (isActive) {
                                val r = inp.read(buf)
                                if (r < 0) break
                                out.write(buf, 0, r)
                                cap.written += r
                                if (cap.written % (512 * 1024) < r) publish(cap)
                                if (!partialDone && cap.written >= PARTIAL_BYTES) {
                                    partialDone = true
                                    launch { runCatching { onProgress?.invoke(episodeId, file, false) } }
                                }
                            }
                        }
                    }
                }
                cap.done = true
                publish(cap)
                db.episodeDao().setStream(episodeId, file.path, true, System.currentTimeMillis())
                runCatching { onProgress?.invoke(episodeId, file, true) }
                    .onFailure { Log.w(TAG, "analyse du streaming", it) }
                trim()
            } catch (t: Throwable) {
                cap.error = t.message ?: t.javaClass.simpleName
                cap.headers.countDown()
                publish(cap)
                Log.w(TAG, "capture $episodeId", t)
            }
        }
        return cap
    }

    /**
     * Garde au plus [MAX_STREAMS] captures complètes (les plus récentes). Les plus anciennes partent dans la
     * corbeille d'analyse si elle est active (via [onEvict]), sinon sont supprimées.
     */
    var onEvict: (suspend (episodeId: Long, file: File) -> Unit)? = null

    suspend fun trim() {
        val streamed = db.episodeDao().getStreamed()
        streamed.drop(MAX_STREAMS).forEach { e ->
            if (captures[e.id]?.done == false) return@forEach
            val f = e.streamPath?.let(::File)
            db.episodeDao().setStream(e.id, null, false, 0)
            captures.remove(e.id)
            if (f != null && f.exists()) onEvict?.invoke(e.id, f) ?: f.delete()
        }
    }

    /** Adopte une capture complète comme téléchargement (évite de retélécharger). Renvoie le fichier déplacé. */
    suspend fun adopt(episodeId: Long, dest: File): File? {
        val e = db.episodeDao().get(episodeId) ?: return null
        if (!e.streamComplete) return null
        val f = e.streamPath?.let(::File)?.takeIf { it.exists() } ?: return null
        if (!f.renameTo(dest)) return null
        captures.remove(episodeId)
        db.episodeDao().setStream(episodeId, null, false, 0)
        return dest
    }

    companion object {
        const val SCHEME = "pmcache"
        private const val TAG = "StreamCaptures"
        /** ~3 min à 128 kbit/s : assez pour reconnaître un pré-roll de la bibliothèque. */
        const val PARTIAL_BYTES = 3L * 1024 * 1024
        const val MAX_STREAMS = 5
    }
}
