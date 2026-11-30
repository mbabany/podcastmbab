package com.podcastmbab.ads

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CancellationException

/**
 * Spec 09 AC19 — étape en cours de chaque analyse (téléchargement d'initialisation, seconde version, décodage du son),
 * affichée dans les onglets Analyses et Téléchargés. Clé : « ep-<épisode> » ou « boot-<podcast> ».
 */
class AnalysisProgress {
    data class Step(val key: String, val title: String, val label: String, val done: Long = 0, val total: Long = 0, val bytes: Boolean = false) {
        val fraction get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null
    }

    private val _steps = MutableStateFlow<Map<String, Step>>(emptyMap())
    val steps: StateFlow<Map<String, Step>> = _steps

    fun set(step: Step) = _steps.update { it + (step.key to step) }
    fun clear(key: String) = _steps.update { it - key }

    companion object {
        fun ep(id: Long) = "ep-$id"
        fun boot(podcastId: Long) = "boot-$podcastId"
    }
}

/** Copie avec progression (au plus toutes les ~256 Ko) et arrêt possible entre deux blocs. */
fun InputStream.copyWithProgress(out: OutputStream, isCancelled: () -> Boolean, onBytes: (Long) -> Unit): Long {
    val buf = ByteArray(1 shl 16)
    var n = 0L
    var last = 0L
    while (true) {
        if (isCancelled()) throw CancellationException("Annulé")
        val r = read(buf)
        if (r < 0) break
        out.write(buf, 0, r)
        n += r
        if (n - last >= 256 * 1024) { last = n; onBytes(n) }
    }
    onBytes(n)
    return n
}
