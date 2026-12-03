package com.podcastmbab

import com.podcastmbab.player.PlaybackRetry
import com.podcastmbab.player.PlaybackRetry.Action
import org.junit.Assert.assertEquals
import org.junit.Test

/** Spec 05 AC9 — erreur au lancement : un nouvel essai, puis lecture directe, puis message. */
class PlaybackRetryTest {
    @Test fun captureRetriesThenGoesDirect() {
        assertEquals(Action.RETRY, PlaybackRetry.next(0, isSourceError = true, isCapture = true))
        assertEquals(Action.DIRECT, PlaybackRetry.next(1, isSourceError = true, isCapture = true))
        assertEquals(Action.SHOW, PlaybackRetry.next(2, isSourceError = true, isCapture = true))
    }

    @Test fun directStreamRetriesOnce() {
        assertEquals(Action.RETRY, PlaybackRetry.next(0, isSourceError = true, isCapture = false))
        assertEquals(Action.SHOW, PlaybackRetry.next(1, isSourceError = true, isCapture = false))
    }

    @Test fun decoderErrorShownAtOnce() {
        assertEquals(Action.SHOW, PlaybackRetry.next(0, isSourceError = false, isCapture = true))
        assertEquals("Lecture impossible : HTTP 403", PlaybackRetry.message("HTTP 403", "ERROR_CODE_IO_BAD_HTTP_STATUS"))
        assertEquals("Lecture impossible : ERROR_CODE_IO_UNSPECIFIED", PlaybackRetry.message(null, "ERROR_CODE_IO_UNSPECIFIED"))
    }
}
