package com.podcastmbab.player

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/** Événements du service vers l'UI (même processus). */
sealed interface PlayerEvent {
    /** Spec 08 — intro sautée ; [fromMs] permet « Annuler ». */
    data class IntroSkipped(val episodeId: Long, val fromMs: Long, val toMs: Long) : PlayerEvent
    data class OutroSkipped(val episodeId: Long) : PlayerEvent
    /** Spec 09 — pub sautée ; [fromMs] permet « Annuler ». */
    data class AdSkipped(val episodeId: Long, val segmentId: Long, val startMs: Long, val toMs: Long) : PlayerEvent
    data class Error(val message: String) : PlayerEvent
}

/** Minuterie de sommeil (spec 05). */
data class SleepTimer(val endsAtElapsedMs: Long? = null, val endOfEpisode: Boolean = false)

/** Canal en mémoire entre le [PlaybackService] et l'UI. */
class PlaybackBridge {
    private val _events = MutableSharedFlow<PlayerEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<PlayerEvent> = _events.asSharedFlow()
    fun emit(e: PlayerEvent) { _events.tryEmit(e) }

    /** Pub probable (à confirmer) sous la tête de lecture : le lecteur affiche « Passer / C'est une pub / Non ». */
    private val _adOffer = MutableStateFlow<SkipEngine.AdSpan?>(null)
    val adOffer: StateFlow<SkipEngine.AdSpan?> = _adOffer.asStateFlow()
    fun setAdOffer(s: SkipEngine.AdSpan?) { if (_adOffer.value != s) _adOffer.value = s }

    private val _sleep = MutableStateFlow<SleepTimer?>(null)
    val sleepTimer: StateFlow<SleepTimer?> = _sleep.asStateFlow()
    fun setSleepTimer(t: SleepTimer?) { _sleep.value = t }
}
