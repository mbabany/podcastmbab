package com.podcastmbab.player

/**
 * Spec 05 AC9 — que faire après une erreur de lecture.
 * Erreur réseau / source au lancement : on réessaie une fois sans rien afficher (la capture est relancée) ;
 * si ça échoue encore sur une capture, on lit l'URL directement ; sinon on affiche la cause.
 */
object PlaybackRetry {
    enum class Action { RETRY, DIRECT, SHOW }

    fun next(attempt: Int, isSourceError: Boolean, isCapture: Boolean): Action = when {
        !isSourceError -> Action.SHOW
        attempt == 0 -> Action.RETRY
        attempt == 1 && isCapture -> Action.DIRECT
        else -> Action.SHOW
    }

    fun message(cause: String?, codeName: String): String =
        "Lecture impossible : " + (cause?.takeIf { it.isNotBlank() } ?: codeName)
}
