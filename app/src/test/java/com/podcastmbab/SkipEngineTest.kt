package com.podcastmbab

import com.podcastmbab.player.SkipEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkipEngineTest {
    private val hour = 3_600_000L

    // 08-skip-intro-outro AC1
    @Test fun newEpisodeSkipsIntro() {
        val d = SkipEngine.startPosition(savedPositionMs = 0, completed = false, durationMs = hour, introMs = 30_000)
        assertEquals(30_000L, d.positionMs)
        assertEquals(0L, d.introSkippedFromMs)
    }

    // 08 AC2 + 05-lecteur AC1
    @Test fun startedEpisodeResumesWithoutIntroSkip() {
        val d = SkipEngine.startPosition(600_000, false, hour, introMs = 30_000)
        assertEquals(600_000L, d.positionMs)
        assertNull(d.introSkippedFromMs)
    }

    @Test fun rewindOnResumeOnlyAfterLongPause() {
        assertEquals(597_000L, SkipEngine.startPosition(600_000, false, hour, 0, pausedForMs = 10 * 60_000, rewindOnResumeMs = 3000).positionMs)
        assertEquals(600_000L, SkipEngine.startPosition(600_000, false, hour, 0, pausedForMs = 60_000, rewindOnResumeMs = 3000).positionMs)
    }

    @Test fun completedEpisodeRestartsFromBeginningOrIntro() {
        assertEquals(0L, SkipEngine.startPosition(0, true, hour, 0).positionMs)
        assertEquals(20_000L, SkipEngine.startPosition(0, true, hour, 20_000).positionMs)
    }

    // 06-chapitres AC4 / 08 : départ explicite prioritaire, sans saut d'intro
    @Test fun explicitStartWins() {
        val d = SkipEngine.startPosition(600_000, false, hour, introMs = 30_000, explicitStartMs = 754_000)
        assertEquals(754_000L, d.positionMs)
        assertNull(d.introSkippedFromMs)
        assertEquals(hour - 1000, SkipEngine.startPosition(0, false, hour, 0, explicitStartMs = 2 * hour).positionMs)
    }

    @Test fun introLongerThanEpisodeIgnored() {
        assertEquals(0L, SkipEngine.startPosition(0, false, 20_000, introMs = 30_000).positionMs)
    }

    // 08 AC3
    @Test fun outro() {
        assertTrue(SkipEngine.shouldSkipOutro(hour - 20_000, hour, 20_000, msPlayedSinceUserSeek = Long.MAX_VALUE))
        assertFalse(SkipEngine.shouldSkipOutro(hour - 21_000, hour, 20_000, Long.MAX_VALUE))
        assertFalse("durée inconnue", SkipEngine.shouldSkipOutro(10_000, 0, 20_000, Long.MAX_VALUE))
        assertFalse("désactivé", SkipEngine.shouldSkipOutro(hour - 1, hour, 0, Long.MAX_VALUE))
        assertFalse("seek manuel récent", SkipEngine.shouldSkipOutro(hour - 10_000, hour, 20_000, 500))
    }

    // 05-lecteur AC3
    @Test fun seekByIsClamped() {
        assertEquals(130_000L, SkipEngine.seekBy(100_000, 30_000, hour))
        assertEquals(0L, SkipEngine.seekBy(10_000, -15_000, hour))
        assertEquals(hour, SkipEngine.seekBy(hour - 5_000, 30_000, hour))
        assertEquals(40_000L, SkipEngine.seekBy(10_000, 30_000, 0))
    }

    @Test fun completion() {
        assertTrue(SkipEngine.isCompleted(hour - 30_000, hour))
        assertFalse(SkipEngine.isCompleted(hour - 31_000, hour))
        assertFalse(SkipEngine.isCompleted(10, 0))
    }
}
