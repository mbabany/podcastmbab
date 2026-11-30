package com.podcastmbab.ads

import android.content.Context
import android.util.Log
import com.podcastmbab.data.db.AdAnalysisState
import com.podcastmbab.data.db.AdFingerprintEntity
import com.podcastmbab.data.db.AdSegmentEntity
import com.podcastmbab.data.db.AdSource
import com.podcastmbab.data.db.AppDatabase
import com.podcastmbab.data.db.EpisodeEntity
import com.podcastmbab.data.db.FingerprintStatus
import com.podcastmbab.data.remote.AudioUrls
import com.podcastmbab.data.remote.Http
import com.podcastmbab.data.repo.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/**
 * Spec 09 — analyse des pubs d'un épisode téléchargé :
 * 1. empreinte des trames (gardée même après suppression de l'audio) ;
 * 2. comparaison avec un second téléchargement (hébergeurs à pubs dynamiques) ;
 * 3. blocs identiques avec les autres épisodes du podcast → bibliothèque d'empreintes ;
 * 4. application de la bibliothèque → segments de pub.
 */
class AdAnalyzer(
    private val context: Context,
    private val db: AppDatabase,
    private val settings: SettingsRepository,
) {
    private val episodes = db.episodeDao()
    private val ads = db.adDao()
    private val mutex = Mutex() // une analyse à la fois (mémoire, CPU)
    /** Étape en cours de chaque analyse (onglets Analyses et Téléchargés). */
    val progress = AnalysisProgress()
    /** Analyse en cours par épisode (annulation d'un seul épisode sans arrêter la file). */
    private val runningJobs = java.util.concurrent.ConcurrentHashMap<Long, kotlinx.coroutines.Job>()

    fun cancelRunning(episodeId: Long) { runningJobs[episodeId]?.cancel() }
    fun cancelAllRunning() { runningJobs.values.forEach { it.cancel() } }

    val framesDir get() = File(context.filesDir, "frames").apply { mkdirs() }
    val clipsDir get() = File(context.filesDir, "adclips").apply { mkdirs() }
    fun framesFile(episodeId: Long) = File(framesDir, "$episodeId.pmbf")
    val printsDir get() = File(context.filesDir, "audioprints").apply { mkdirs() }
    fun printFile(episodeId: Long) = File(printsDir, "$episodeId.pmap")

    data class Report(val compared: Boolean, val daiZones: Int, val newFingerprints: Int, val segments: Int)

    /** Fichier audio disponible pour l'analyse : téléchargement visible ou corbeille d'analyse. */
    private fun audioFile(e: EpisodeEntity): File? =
        (e.localPath ?: e.streamPath?.takeIf { e.streamComplete } ?: e.analysisPath)?.let(::File)?.takeIf { it.exists() }

    /** Comparaison réseau permise maintenant ? (Wi-Fi, ou données mobiles si le réglage l'autorise.) */
    suspend fun compareAllowedNow(): Boolean {
        if (settings.current().compareOnMobileData) return true
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return false
        return !cm.isActiveNetworkMetered
    }

    /**
     * Streaming : dès les premières minutes reçues, applique la bibliothèque (pré-roll) sur le début du fichier.
     * L'analyse complète remplacera ces segments une fois la capture terminée.
     */
    suspend fun matchPartial(episodeId: Long, file: File) = withContext(Dispatchers.IO) {
        runCatching {
            val t0 = System.currentTimeMillis()
            val n = applyLibrary(episodeId, Mp3Frames.parse(file))
            log(episodeId, "partial", compared = false, daiZones = 0, newFps = 0, matches = n, bytes = 0, tookMs = System.currentTimeMillis() - t0)
        }
    }

    /** Hébergeur détecté d'après l'URL réelle (sans préfixes de mesure). */
    fun hostOf(audioUrl: String): String = AudioUrls.hostLabel(AudioUrls.clean(audioUrl).url)

    private suspend fun log(
        episodeId: Long, kind: String, compared: Boolean, daiZones: Int, newFps: Int, matches: Int,
        bytes: Long, tookMs: Long, error: String? = null, note: String? = null,
    ) {
        val ep = episodes.get(episodeId) ?: return
        val s = settings.current()
        val local = ep.localPath != null || ep.streamPath != null
        val adMs = ads.getSegments(episodeId).filter { seg ->
            seg.enabled && when (seg.source) {
                AdSource.CHAPTER -> s.skipAdChapters
                AdSource.MANUAL -> true
                AdSource.DAI, AdSource.FINGERPRINT, AdSource.AUDIO -> local && seg.confidence >= 0.8f
                else -> false
            }
        }.sumOf { it.durationMs }
        ads.insertLog(
            com.podcastmbab.data.db.AdAnalysisLogEntity(
                episodeId = episodeId, kind = kind, host = hostOf(ep.audioUrl),
                cleanVersion = AudioUrls.clean(ep.audioUrl, s.skipTrackingPrefixes, s.stripInsertedAds).removedAdParams,
                compared = compared, daiZones = daiZones, newFingerprints = newFps, libraryMatches = matches,
                adMs = adMs, compareBytes = bytes, tookMs = tookMs, error = error, note = note,
            )
        )
    }

    suspend fun analyze(
        episodeId: Long, allowCompare: Boolean, kind: String = "download", currentlyPlaying: () -> Long?,
    ): Report = mutex.withLock {
        withContext(Dispatchers.IO) {
            val t0 = System.currentTimeMillis()
            val ep = episodes.get(episodeId) ?: return@withContext Report(false, 0, 0, 0)
            val file = audioFile(ep)
            // Sans audio (corbeille vidée), on peut encore travailler sur les empreintes sauvegardées.
            val saved = if (file == null) Mp3Frames.load(framesFile(episodeId)) else null
            if (file == null && saved == null) return@withContext Report(false, 0, 0, 0)
            episodes.setAdAnalysis(episodeId, AdAnalysisState.RUNNING)
            val key = AnalysisProgress.ep(episodeId)
            val job = coroutineContext[kotlinx.coroutines.Job]
            job?.let { runningJobs[episodeId] = it }
            val cancelled = { job?.isActive == false }
            progress.set(AnalysisProgress.Step(key, ep.title, "Empreintes des trames"))
            // Spec 09 AC21 : temps de chaque étape, affichés dans l'Historique
            val timings = ArrayList<String>()
            fun sec(ms: Long) = if (ms < 10_000) "%.1f s".format(ms / 1000.0) else "${(ms + 500) / 1000} s"
            try {
                val tFrames = System.currentTimeMillis()
                var frames = saved ?: Mp3Frames.parse(file!!)
                timings += "trames ${sec(System.currentTimeMillis() - tFrames)}"
                var compared = false
                var daiZones = 0
                var bytes = 0L
                var compareError: String? = null
                val s = settings.current()
                val decision = if (file != null && allowCompare && s.compareSecondDownload) comparisonDecision(ep, file) else null
                val note = decision?.note
                if (file != null && decision != null && decision.needed) {
                    val r = runCatching { compareWithSecondDownload(ep, file, frames, currentlyPlaying, cancelled) }
                        .onFailure { if (it is java.util.concurrent.CancellationException) throw it }
                        .onFailure { Log.w(TAG, "comparaison impossible", it); compareError = "comparaison : ${it.message}" }.getOrNull()
                    if (r != null) {
                        frames = r.frames; daiZones = r.zones; bytes = r.bytes; compared = true
                        timings += "seconde version ${sec(r.downloadMs)} (${bytes / 1_000_000} Mo)"
                        timings += "comparaison ${sec(r.compareMs)}"
                    }
                }
                frames.save(framesFile(episodeId))
                val keptFile = audioFile(episodes.get(episodeId) ?: ep)
                val tLib = System.currentTimeMillis()
                val newFps = discoverShared(ep, frames, keptFile)
                val segs = applyLibrary(episodeId, frames)
                timings += "bibliothèque ${sec(System.currentTimeMillis() - tLib)}"
                // v0.7 : empreinte du son (passages réencodés, pubs enregistrées intégrées à l'épisode)
                var audioNew = 0
                var audioSegs = 0
                var audioError: String? = null
                var audioNote: String? = null
                if (s.audioFingerprint) {
                    runCatching { analyzeAudio(episodes.get(episodeId) ?: ep, keptFile, frames, cancelled) }
                        .onFailure { if (it is java.util.concurrent.CancellationException) throw it }
                        .onSuccess { r ->
                            audioNew = r.created; audioSegs = r.segments
                            if (r.decodeMs > 0) timings += "son décodé ${sec(r.decodeMs)}"
                            timings += "bibliothèque son ${sec(r.matchMs)}"
                        }
                        .onFailure { Log.w(TAG, "empreinte du son", it); audioError = "empreinte du son : ${it.message ?: it.javaClass.simpleName}" }
                }
                episodes.setAdAnalysis(episodeId, AdAnalysisState.DONE)
                val err = listOfNotNull(compareError, audioError).joinToString(" ; ").ifEmpty { null }
                timings += "total ${sec(System.currentTimeMillis() - t0)}"
                val fullNote = listOfNotNull(note, audioNote, timings.joinToString(" · ")).joinToString(" — ").ifEmpty { null }
                log(episodeId, kind, compared, daiZones, newFps + audioNew, segs + audioSegs, bytes, System.currentTimeMillis() - t0, err, fullNote)
                Report(compared, daiZones, newFps + audioNew, segs + audioSegs)
            } catch (c: java.util.concurrent.CancellationException) {
                // Annulée par l'utilisateur (ou le système) : pas un échec, pas de relance automatique.
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    episodes.setAdAnalysis(episodeId, AdAnalysisState.CANCELLED)
                }
                throw c
            } catch (t: Throwable) {
                episodes.setAdAnalysis(episodeId, AdAnalysisState.FAILED)
                runCatching { log(episodeId, kind, false, 0, 0, 0, 0, System.currentTimeMillis() - t0, t.message ?: t.javaClass.simpleName) }
                throw t
            } finally {
                progress.clear(key)
                runningJobs.remove(episodeId)
            }
        }
    }

    /**
     * Faut-il comparer avec une seconde version ? Oui pour les hébergeurs à pubs insérées. Pour ceux qui donnent la
     * version d'origine (Simplecast nettoyé), seulement si le fichier local a été pris avec pubs (téléchargé avant le
     * nettoyage, ou repli sur l'URL d'origine) : la version propre révèle alors toutes ses pubs.
     */
    private suspend fun comparisonDecision(ep: EpisodeEntity, file: File): Decision {
        val s = settings.current()
        return decide(ep.audioUrl, ep.sourceUrl, file.length(), s.skipTrackingPrefixes, s.stripInsertedAds) { url ->
            runCatching {
                Http.client.newCall(Request.Builder().url(url).head().header("User-Agent", SECOND_UA).build()).execute()
                    .use { r -> if (r.isSuccessful) r.header("Content-Length")?.toLongOrNull() else null }
            }.getOrNull()
        }
    }

    /**
     * Télécharge une seconde version (autre User-Agent, sans cookies), compare les trames, garde la plus
     * courte si l'épisode n'a pas encore été écouté, crée les segments DAI et apprend les pubs trouvées.
     * Renvoie (empreintes du fichier gardé, nombre de zones de pub).
     */
    private suspend fun compareWithSecondDownload(
        ep: EpisodeEntity, file: File, frames: Mp3Frames, currentlyPlaying: () -> Long?, cancelled: () -> Boolean,
    ): CompareResult {
        val s = settings.current()
        val url = AudioUrls.clean(ep.audioUrl, s.skipTrackingPrefixes, s.stripInsertedAds).url
        val other = File(context.cacheDir, "compare_${ep.id}.mp3")
        val tDl = System.currentTimeMillis()
        try {
            Http.client.newCall(
                Request.Builder().url(url).header("User-Agent", SECOND_UA).build()
            ).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                val total = resp.body!!.contentLength()
                val key = AnalysisProgress.ep(ep.id)
                resp.body!!.byteStream().use { inp ->
                    other.outputStream().use { out ->
                        inp.copyWithProgress(out, cancelled) { n ->
                            progress.set(AnalysisProgress.Step(key, ep.title, "Comparaison : téléchargement d'une seconde version", n, total, bytes = true))
                        }
                    }
                }
            }
            progress.set(AnalysisProgress.Step(AnalysisProgress.ep(ep.id), ep.title, "Comparaison des deux versions"))
            val downloadMs = System.currentTimeMillis() - tDl
            val tCmp = System.currentTimeMillis()
            val otherBytes = other.length()
            val otherFrames = Mp3Frames.parse(other)
            val minRun = (2_000_000 / frames.frameDurationUs)
            val minAd = (MIN_DAI_US / frames.frameDurationUs).toInt()

            // Garder la version la plus courte (moins de pubs) si l'épisode n'est ni entamé ni en lecture.
            val swap = otherFrames.size + minAd < frames.size &&
                ep.positionMs == 0L && currentlyPlaying() != ep.id && ep.localPath == file.path
            val (keep, keepFile, drop, dropFile) =
                if (swap) Quad(otherFrames, other, frames, file) else Quad(frames, file, otherFrames, other)

            val blocks = FrameAligner.align(keep.hashes, drop.hashes, minRun)
            val zones = FrameAligner.adZones(FrameAligner.diffZones(blocks, keep.size, drop.size), minAd)

            // Les pubs de l'autre version vont dans la bibliothèque (confirmées : présentes d'un seul côté).
            for (z in zones) if (z.bLength >= minAd && z.bLength <= MAX_BLOCK_FRAMES) {
                learn(ep.podcastId, drop, dropFile, z.bStart, z.bLength, FingerprintStatus.AD, "dai")
            }
            // Les pubs restantes dans le fichier gardé → segments DAI + bibliothèque.
            val segs = ArrayList<AdSegmentEntity>()
            for (z in zones) if (z.aLength >= minAd) {
                val fpId = if (z.aLength <= MAX_BLOCK_FRAMES) {
                    learn(ep.podcastId, keep, keepFile, z.aStart, z.aLength, FingerprintStatus.AD, "dai")
                } else null
                segs += AdSegmentEntity(
                    episodeId = ep.id, startMs = keep.timeMs(z.aStart), endMs = keep.timeMs(z.aEnd),
                    source = AdSource.DAI, confidence = 0.9f, fingerprintId = fpId,
                )
            }
            ads.replaceSegments(ep.id, AdSource.DAI, segs)

            if (swap) {
                // Remplacement atomique du fichier téléchargé par la version sans (ou avec moins de) pubs.
                val tmp = File(file.path + ".swap")
                other.copyTo(tmp, overwrite = true)
                if (!tmp.renameTo(file)) tmp.delete() else { episodes.setSourceUrl(ep.id, url); printFile(ep.id).delete() }
                return CompareResult(Mp3Frames.parse(file), segs.size, otherBytes, downloadMs, System.currentTimeMillis() - tCmp)
            }
            return CompareResult(keep, segs.size, otherBytes, downloadMs, System.currentTimeMillis() - tCmp)
        } finally {
            other.delete()
        }
    }

    /**
     * Blocs identiques (3 s à 5 min) entre cet épisode et les autres épisodes analysés du podcast :
     * nouvelles empreintes « à confirmer » (ou occurrences en plus). Ré-applique la bibliothèque aux épisodes concernés.
     */
    private suspend fun discoverShared(ep: EpisodeEntity, frames: Mp3Frames, file: File?): Int {
        val minFrames = (MIN_AD_US / frames.frameDurationUs).toInt()
        val existing = ads.getFingerprints().filter { !it.isAudio }.associate { it.id to it.toHashes() }
        var created = 0
        val touched = HashSet<Long>()
        for (other in episodes.getRecent(ep.podcastId, RECENT_EPISODES)) {
            if (other.id == ep.id) continue
            val of = Mp3Frames.load(framesFile(other.id)) ?: continue
            if (of.frameDurationUs != frames.frameDurationUs) continue
            for (b in FrameAligner.sharedBlocks(frames.hashes, of.hashes, minFrames)) {
                if (b.length > MAX_BLOCK_FRAMES) continue // épisode republié, rediffusion…
                val block = frames.hashes.copyOfRange(b.aStart, b.aStart + b.length)
                val known = FrameAligner.findOccurrences(block, existing).firstOrNull()
                if (known != null) {
                    ads.bumpFingerprint(known.patternId)
                } else {
                    // Spec 09 : bloc commun ≥ 30 s = pub par défaut (sautée, « Garder » possible) ; < 30 s = générique.
                    val status = if (frames.timeMs(b.length) < settings.current().sharedAdMinSec * 1000L) FingerprintStatus.JINGLE else FingerprintStatus.AD
                    learn(ep.podcastId, frames, file, b.aStart, b.length, status, "shared")
                    created++
                }
                touched += other.id
            }
        }
        for (id in touched) Mp3Frames.load(framesFile(id))?.let { applyLibrary(id, it) }
        return created
    }

    /** Ajoute une empreinte (si elle n'existe pas déjà) avec un extrait audio pour l'écoute. */
    private suspend fun learn(
        podcastId: Long, frames: Mp3Frames, file: File?, start: Int, length: Int, status: FingerprintStatus, origin: String,
    ): Long {
        val block = frames.hashes.copyOfRange(start, start + length)
        val known = FrameAligner.findOccurrences(block, ads.getFingerprints().filter { !it.isAudio }.associate { it.id to it.toHashes() }).firstOrNull()
        if (known != null) {
            ads.bumpFingerprint(known.patternId)
            if (status == FingerprintStatus.AD) promoteToAd(known.patternId)
            return known.patternId
        }
        val id = ads.insertFingerprint(
            AdFingerprintEntity(
                podcastId = podcastId, frames = block.toBytes(), frameDurationUs = frames.frameDurationUs,
                status = status, origin = origin,
            )
        )
        if (file != null) extractClip(frames, file, start, length, File(clipsDir, "$id.mp3"))?.let { ads.setClip(id, it.path) }
        return id
    }

    private suspend fun promoteToAd(id: Long) {
        val fp = ads.getFingerprints().firstOrNull { it.id == id } ?: return
        if (fp.status == FingerprintStatus.UNKNOWN) {
            ads.setFingerprintStatus(id, FingerprintStatus.AD)
            ads.updateForFingerprint(id, 1f, true)
        }
    }

    /** Segments « empreinte » d'un épisode : pubs confirmées (saut auto) et blocs à confirmer. */
    suspend fun applyLibrary(episodeId: Long, frames: Mp3Frames): Int {
        val fps = ads.getFingerprints().filter { !it.isAudio && it.status != FingerprintStatus.JINGLE && it.frameDurationUs == frames.frameDurationUs }
        val occ = FrameAligner.findOccurrences(frames.hashes, fps.associate { it.id to it.toHashes() })
        val byId = fps.associateBy { it.id }
        val segs = occ.map { o ->
            val fp = byId.getValue(o.patternId)
            AdSegmentEntity(
                episodeId = episodeId, startMs = frames.timeMs(o.start), endMs = frames.timeMs(o.start + o.length),
                source = AdSource.FINGERPRINT, confidence = if (fp.status == FingerprintStatus.AD) 1f else 0.6f,
                fingerprintId = fp.id,
            )
        }
        ads.replaceSegments(episodeId, AdSource.FINGERPRINT, segs)
        return segs.size
    }

    /** « Garder » un segment (ce n'est pas une pub à sauter) ; s'il vient de la bibliothèque, pour tous les épisodes. */
    suspend fun keepSegment(segment: AdSegmentEntity) = withContext(Dispatchers.IO) {
        val fp = segment.fingerprintId
        if (fp != null && segment.source != AdSource.MANUAL) confirm(fp, isAd = false)
        else ads.setSegmentEnabled(segment.id, false)
    }

    /** Réponse « C'est une pub » / « C'est le générique » : tous les segments de cette empreinte suivent. */
    suspend fun confirm(fingerprintId: Long, isAd: Boolean) = withContext(Dispatchers.IO) {
        ads.setFingerprintStatus(fingerprintId, if (isAd) FingerprintStatus.AD else FingerprintStatus.JINGLE)
        ads.updateForFingerprint(fingerprintId, if (isAd) 1f else 0f, isAd)
    }

    suspend fun forget(fingerprintId: Long) = withContext(Dispatchers.IO) {
        ads.getFingerprints().firstOrNull { it.id == fingerprintId }?.clipPath?.let { File(it).delete() }
        ads.deleteFingerprint(fingerprintId)
        reapplyAll()
    }

    /** Efface toute la bibliothèque (empreintes, extraits, segments « empreinte »). */
    suspend fun resetLibrary() = withContext(Dispatchers.IO) {
        ads.deleteAllFingerprints()
        ads.deleteAllFingerprintSegments()
        clipsDir.listFiles()?.forEach { it.delete() }
    }

    /**
     * v0.6.1 : supprime les faux segments « comparaison » de moins de 10 s (artefacts de jonction) et requalifie
     * en pub les blocs communs classés génériques automatiquement mais au-dessus du nouveau seuil.
     */
    suspend fun fixFalsePositivesV061() = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences("ads_migrations", Context.MODE_PRIVATE)
        if (prefs.getBoolean("v061", false)) return@withContext
        db.openHelper.writableDatabase.execSQL("DELETE FROM ad_segment WHERE source = 'DAI' AND endMs - startMs < $MIN_DAI_MS")
        val minMs = settings.current().sharedAdMinSec * 1000L
        for (fp in ads.getFingerprints()) {
            if (fp.origin == "dai" && fp.durationMs < MIN_DAI_MS) forget(fp.id)
            else if (fp.origin == "shared" && fp.status == FingerprintStatus.JINGLE && fp.durationMs >= minMs) confirm(fp.id, isAd = true)
        }
        reapplyAll()
        prefs.edit().putBoolean("v061", true).apply()
    }

    /**
     * v0.6.2 : les fichiers pris avant le nettoyage des URL (Simplecast) peuvent contenir des pubs insérées
     * alors que l'analyse les croyait propres. On les réanalyse une fois (la décision fait un HEAD sur la version propre).
     */
    suspend fun recheckUnknownSourcesV062(enqueue: suspend (Long) -> Unit) = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences("ads_migrations", Context.MODE_PRIVATE)
        if (prefs.getBoolean("v062", false)) return@withContext
        val s = settings.current()
        episodes.getFilesWithUnknownSource()
            .filter { AudioUrls.clean(it.audioUrl, s.skipTrackingPrefixes, s.stripInsertedAds).removedAdParams }
            .forEach { enqueue(it.id) }
        prefs.edit().putBoolean("v062", true).apply()
    }

    /** v0.5.1 : les blocs communs encore « à confirmer » (≥ 30 s) deviennent des pubs par défaut. */
    suspend fun promoteSharedUnknownToAds() = withContext(Dispatchers.IO) {
        val ids = ads.getFingerprints().filter { it.status == FingerprintStatus.UNKNOWN && it.origin == "shared" }.map { it.id }
        for (id in ids) confirm(id, isAd = true)
    }

    /** Ré-applique la bibliothèque à tous les épisodes analysés (après une confirmation « pub » / « générique »). */
    suspend fun reapplyAll() = withContext(Dispatchers.IO) {
        framesDir.listFiles()?.forEach { f ->
            val id = f.nameWithoutExtension.toLongOrNull() ?: return@forEach
            if (episodes.get(id) == null) { f.delete(); return@forEach }
            Mp3Frames.load(f)?.let { applyLibrary(id, it) }
        }
        printsDir.listFiles()?.forEach { f ->
            val id = f.nameWithoutExtension.toLongOrNull() ?: return@forEach
            if (episodes.get(id) == null) { f.delete(); return@forEach }
            AudioPrint.load(f)?.let { applyAudioLibrary(id, it) }
        }
    }

    /** Spec 09 : un segment marqué à la main devient une pub de la bibliothèque (si l'épisode a été analysé). */
    suspend fun learnManual(episodeId: Long, startMs: Long, endMs: Long) = withContext(Dispatchers.IO) {
        val ep = episodes.get(episodeId) ?: return@withContext
        val file = audioFile(ep) ?: return@withContext
        val frames = Mp3Frames.parse(file)
        val a = frames.frameAt(startMs)
        val b = frames.frameAt(endMs)
        if (b - a >= (MIN_AD_US / frames.frameDurationUs) && b - a <= MAX_BLOCK_FRAMES) {
            learn(ep.podcastId, frames, file, a, b - a, FingerprintStatus.AD, "manual")
            // Aussi en empreinte du son : la même pub réencodée dans d'autres épisodes sera reconnue.
            AudioPrint.load(printFile(episodeId))?.let { p ->
                val i = p.indexAt(startMs); val j = p.indexAt(endMs)
                if (j - i >= AudioPrint.framesFor(MIN_AUDIO_SEC)) {
                    learnAudio(ep.podcastId, p.hashes.copyOfRange(i, j), FingerprintStatus.AD, "manual", frames, file, startMs, endMs)
                }
            }
            reapplyAll()
        }
    }

    // ---------------------------------------------------------------- Empreinte du son (v0.7)

    /** Empreinte du son de l'épisode (calculée une fois, gardée même après suppression de l'audio). */
    private fun audioPrintOf(ep: EpisodeEntity, file: File?, cancelled: () -> Boolean): AudioPrint? {
        AudioPrint.load(printFile(ep.id))?.let { return it }
        val f = file ?: return null
        val key = AnalysisProgress.ep(ep.id)
        val p = AudioDecoder.print(f, cancelled) { permille ->
            progress.set(AnalysisProgress.Step(key, ep.title, "Empreinte du son : décodage", permille.toLong(), 1000))
        }
        if (p.size > 0) p.save(printFile(ep.id))
        return p
    }

    private data class AudioResult(val created: Int, val segments: Int, val decodeMs: Long, val matchMs: Long)

    private suspend fun analyzeAudio(ep: EpisodeEntity, file: File?, frames: Mp3Frames, cancelled: () -> Boolean): AudioResult {
        val hadPrint = printFile(ep.id).exists()
        val t0 = System.currentTimeMillis()
        val print = audioPrintOf(ep, file, cancelled) ?: return AudioResult(0, 0, 0, 0)
        val decodeMs = if (hadPrint) 0L else System.currentTimeMillis() - t0
        progress.set(AnalysisProgress.Step(AnalysisProgress.ep(ep.id), ep.title, "Empreinte du son : recherche dans les autres épisodes"))
        val t1 = System.currentTimeMillis()
        val created = discoverSharedAudio(ep, print, frames, file)
        val segs = applyAudioLibrary(ep.id, print)
        return AudioResult(created, segs, decodeMs, System.currentTimeMillis() - t1)
    }

    private suspend fun audioLibrary(includeJingles: Boolean): Map<Long, IntArray> =
        ads.getFingerprints().filter { it.isAudio && (includeJingles || it.status != FingerprintStatus.JINGLE) }
            .associate { it.id to it.toAudioHashes() }

    /** Segments déjà trouvés à l'octet près (comparaison, bibliothèque de trames) : pas de doublon « son ». */
    private suspend fun frameSegments(episodeId: Long) =
        ads.getSegments(episodeId).filter { it.source == AdSource.DAI || it.source == AdSource.FINGERPRINT }

    private fun overlapMs(a0: Long, a1: Long, b0: Long, b1: Long) = minOf(a1, b1) - maxOf(a0, b0)

    /** Passages semblables (≥ 10 s, ≤ 5 min) avec les autres épisodes du podcast → bibliothèque (pub ≥ seuil, sinon générique). */
    private suspend fun discoverSharedAudio(ep: EpisodeEntity, print: AudioPrint, frames: Mp3Frames, file: File?): Int {
        val minLen = AudioPrint.framesFor(MIN_AUDIO_SEC)
        val maxLen = AudioPrint.framesFor(MAX_BLOCK_SEC)
        val idx = AudioMatcher.Index(print.hashes)
        val library = audioLibrary(includeJingles = true).toMutableMap()
        val covered = frameSegments(ep.id)
        val adMinMs = settings.current().sharedAdMinSec * 1000L
        var created = 0
        val touched = HashSet<Long>()
        for (other in episodes.getRecent(ep.podcastId, RECENT_EPISODES)) {
            if (other.id == ep.id) continue
            val op = AudioPrint.load(printFile(other.id)) ?: continue
            for (p in AudioMatcher.shared(op.hashes, idx, minLen)) {
                if (p.length > maxLen) continue
                touched += other.id
                val startMs = print.timeMs(p.bStart)
                val endMs = print.timeMs(p.bStart + p.length)
                if (covered.any { overlapMs(it.startMs, it.endMs, startMs, endMs) > (endMs - startMs) / 2 }) continue
                val block = print.hashes.copyOfRange(p.bStart, p.bStart + p.length)
                val known = AudioMatcher.findOccurrences(block, library).firstOrNull()
                if (known != null) {
                    ads.bumpFingerprint(known.patternId)
                } else {
                    val status = if (endMs - startMs < adMinMs) FingerprintStatus.JINGLE else FingerprintStatus.AD
                    val id = learnAudio(ep.podcastId, block, status, "shared", frames, file, startMs, endMs)
                    library[id] = block
                    created++
                }
            }
        }
        for (id in touched) AudioPrint.load(printFile(id))?.let { applyAudioLibrary(id, it) }
        return created
    }

    private suspend fun learnAudio(
        podcastId: Long, block: IntArray, status: FingerprintStatus, origin: String,
        frames: Mp3Frames?, file: File?, startMs: Long, endMs: Long,
    ): Long {
        val id = ads.insertFingerprint(
            AdFingerprintEntity(
                podcastId = podcastId, frames = block.toLongBytes(), frameDurationUs = AudioPrint.HOP_US,
                status = status, origin = origin, method = AdFingerprintEntity.METHOD_AUDIO,
            )
        )
        if (file != null && frames != null && frames.size > 0) {
            val a = frames.frameAt(startMs); val b = frames.frameAt(endMs)
            if (b > a) extractClip(frames, file, a, b - a, File(clipsDir, "$id.mp3"))?.let { ads.setClip(id, it.path) }
        }
        return id
    }

    /** Segments « son » d'un épisode : pubs de la bibliothèque reconnues même réencodées. */
    suspend fun applyAudioLibrary(episodeId: Long, print: AudioPrint): Int {
        val fps = ads.getFingerprints().filter { it.isAudio && it.status != FingerprintStatus.JINGLE }
        val byId = fps.associateBy { it.id }
        val covered = frameSegments(episodeId)
        val segs = AudioMatcher.findOccurrences(print.hashes, fps.associate { it.id to it.toAudioHashes() })
            .map { o ->
                val fp = byId.getValue(o.patternId)
                AdSegmentEntity(
                    episodeId = episodeId, startMs = print.timeMs(o.start), endMs = print.timeMs(o.start + o.length),
                    source = AdSource.AUDIO, confidence = if (fp.status == FingerprintStatus.AD) 1f else 0.6f,
                    fingerprintId = fp.id,
                )
            }
            .filter { s -> covered.none { overlapMs(it.startMs, it.endMs, s.startMs, s.endMs) > s.durationMs / 2 } }
        ads.replaceSegments(episodeId, AdSource.AUDIO, segs)
        return segs.size
    }

    /**
     * v0.7 : calcule l'empreinte du son des épisodes déjà sur le téléphone (sans nouvelle comparaison réseau),
     * pour que la bibliothèque « son » démarre avec l'historique.
     */
    suspend fun printExistingV07(enqueue: suspend (Long) -> Unit) = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences("ads_migrations", Context.MODE_PRIVATE)
        if (prefs.getBoolean("v07", false)) return@withContext
        episodes.getWithAudioFiles().sortedBy { it.pubDate }.forEach { if (!printFile(it.id).exists()) enqueue(it.id) }
        prefs.edit().putBoolean("v07", true).apply()
    }

    private fun extractClip(frames: Mp3Frames, file: File, start: Int, length: Int, out: File): File? = runCatching {
        if (frames.offsets.isEmpty()) return null
        val from = frames.offsets[start]
        val to = if (start + length < frames.offsets.size) frames.offsets[start + length] else file.length()
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(from)
            val buf = ByteArray((to - from).toInt())
            raf.readFully(buf)
            out.writeBytes(buf)
        }
        out
    }.getOrNull()

    private data class CompareResult(val frames: Mp3Frames, val zones: Int, val bytes: Long, val downloadMs: Long = 0, val compareMs: Long = 0)

    private data class Quad(val keep: Mp3Frames, val keepFile: File, val drop: Mp3Frames, val dropFile: File)

    data class Decision(val needed: Boolean, val note: String)

    companion object {
        private const val TAG = "AdAnalyzer"

        /**
         * Spec 09 AC16 — décision de comparaison (pure, testée).
         * [sourceUrl] : URL réellement téléchargée (null = inconnue) ; [remoteSize] : taille de la version propre (HEAD).
         */
        fun decide(
            audioUrl: String, sourceUrl: String?, localSize: Long, skipPrefixes: Boolean, stripAdParams: Boolean,
            remoteSize: (String) -> Long?,
        ): Decision {
            val clean = AudioUrls.clean(audioUrl, skipPrefixes, stripAdParams)
            if (!clean.removedAdParams) return Decision(true, "pubs insérées possibles : comparaison avec une 2e version")
            if (sourceUrl != null) {
                val src = AudioUrls.clean(sourceUrl, skipPrefixes, stripAdParams)
                return if (src.removedAdParams) Decision(true, "fichier téléchargé avec pubs : comparé à la version propre")
                else Decision(false, "fichier déjà propre (version sans pubs insérées)")
            }
            val remote = remoteSize(clean.url)
            return when {
                remote == null -> Decision(true, "origine du fichier inconnue : comparé à la version propre")
                remote == localSize -> Decision(false, "fichier identique à la version propre")
                else -> Decision(true, "fichier différent de la version propre (pris avec pubs) : comparé")
            }
        }
        /** User-Agent du second téléchargement : différent du premier pour obtenir d'autres pubs. */
        /** Seconde version demandée comme l'app Apple Podcasts : c'est la paire qui révèle le plus de pubs (Bill Simmons, 30/11). */
        const val SECOND_UA = "AppleCoreMedia/1.0.0.21A329 (iPhone; U; CPU OS 17_0 like Mac OS X; en_us)"
        /** Une pub fait au moins 3 s (en dessous : artefacts de jonction). */
        const val MIN_AD_US = 3_000_000L
        /**
         * Zone de comparaison retenue comme pub : 10 s minimum. Les artefacts de jonction (petites différences au
         * point de collage d'une pub, identiques des deux côtés) vont jusqu'à 3,4 s (Bill Simmons, 30/11) et
         * étaient sautés à tort ; les vraies pubs observées font 23 s ou plus.
         */
        const val MIN_DAI_US = 10_000_000L
        /** Au-delà de 5 min, un bloc commun n'est pas une pub (rediffusion, épisode republié). */
        const val MAX_BLOCK_FRAMES = 5 * 60 * 1000 * 1000 / 26_122
        const val RECENT_EPISODES = 8
        /** Bloc commun entre épisodes plus court que 30 s : générique probable. */
        const val JINGLE_MAX_MS = 30_000L
        const val MIN_DAI_MS = MIN_DAI_US / 1000
        /** Passage semblable retenu par l'empreinte du son : 10 s minimum (en dessous, trop de faux positifs). */
        const val MIN_AUDIO_SEC = 10.0
        const val MAX_BLOCK_SEC = 300.0
    }
}

fun LongArray.toBytes(): ByteArray {
    val bb = ByteBuffer.allocate(size * 8)
    for (v in this) bb.putLong(v)
    return bb.array()
}

fun AdFingerprintEntity.toHashes(): LongArray {
    val bb = ByteBuffer.wrap(frames)
    return LongArray(frames.size / 8) { bb.getLong() }
}

fun IntArray.toLongBytes(): ByteArray {
    val bb = ByteBuffer.allocate(size * 8)
    for (v in this) bb.putLong(v.toLong())
    return bb.array()
}

fun AdFingerprintEntity.toAudioHashes(): IntArray = toHashes().let { l -> IntArray(l.size) { l[it].toInt() } }
