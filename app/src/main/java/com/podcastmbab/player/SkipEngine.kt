package com.podcastmbab.player

/**
 * Logique pure (testable) des sauts automatiques et de la reprise.
 * Spec 05 (reprise), 08 (intro / outro). Les segments de pub (spec 09) viendront s'y greffer.
 */
object SkipEngine {

    data class StartDecision(
        val positionMs: Long,
        /** Position avant le saut d'intro (pour « Annuler »), null si pas de saut. */
        val introSkippedFromMs: Long? = null,
    )

    /**
     * Position de départ d'un épisode.
     * - [explicitStartMs] (tap sur un timestamp / chapitre) : prioritaire, pas de saut d'intro (spec 08).
     * - épisode entamé : reprise à la position sauvegardée, moins [rewindOnResumeMs] si la pause a duré > 5 min.
     * - épisode neuf ou terminé : 0, ou [introMs] si le saut d'intro est actif (spec 08 AC1/AC2).
     */
    fun startPosition(
        savedPositionMs: Long,
        completed: Boolean,
        durationMs: Long,
        introMs: Long,
        explicitStartMs: Long? = null,
        pausedForMs: Long = 0,
        rewindOnResumeMs: Long = 0,
    ): StartDecision {
        if (explicitStartMs != null) {
            val clamped = if (durationMs > 0) explicitStartMs.coerceIn(0, maxOf(0, durationMs - 1000)) else explicitStartMs.coerceAtLeast(0)
            return StartDecision(clamped)
        }
        if (savedPositionMs > 0 && !completed) {
            val rewind = if (pausedForMs > RESUME_REWIND_AFTER_MS) rewindOnResumeMs else 0
            return StartDecision((savedPositionMs - rewind).coerceAtLeast(0))
        }
        if (introMs > 0 && (durationMs <= 0 || introMs < durationMs)) {
            return StartDecision(introMs, introSkippedFromMs = 0)
        }
        return StartDecision(0)
    }

    /** Spec 05 : un épisode est terminé à 30 s de la fin. */
    fun isCompleted(positionMs: Long, durationMs: Long): Boolean =
        durationMs > 0 && positionMs >= durationMs - COMPLETED_THRESHOLD_MS

    /**
     * Spec 08 : l'outro est atteint ? Désactivé si durée inconnue ou si l'utilisateur vient
     * de se placer lui-même dans la zone (moins de 2 s de lecture depuis son seek).
     */
    fun shouldSkipOutro(positionMs: Long, durationMs: Long, outroMs: Long, msPlayedSinceUserSeek: Long): Boolean {
        if (outroMs <= 0 || durationMs <= 0 || outroMs >= durationMs) return false
        if (positionMs < durationMs - outroMs) return false
        return msPlayedSinceUserSeek >= USER_SEEK_GRACE_MS
    }

    /** Spec 05 AC3. */
    fun seekBy(positionMs: Long, deltaMs: Long, durationMs: Long): Long {
        val target = positionMs + deltaMs
        return if (durationMs > 0) target.coerceIn(0, durationMs) else target.coerceAtLeast(0)
    }

    const val COMPLETED_THRESHOLD_MS = 30_000L
    const val RESUME_REWIND_AFTER_MS = 5 * 60_000L
    const val USER_SEEK_GRACE_MS = 2_000L
}
