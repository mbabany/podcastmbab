package com.podcastmbab.player

import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.util.Log

/** Spec 05 — amplification positive (LoudnessEnhancer) et normalisation des voix (DynamicsProcessing, API 28+).
 * Le volume négatif est appliqué par le lecteur lui-même (Player.volume), voir [linearGain]. */
class AudioEffects {
    private var sessionId = 0
    private var enhancer: LoudnessEnhancer? = null
    private var dynamics: DynamicsProcessing? = null
    private var boostDb = 0
    private var normalize = false

    fun attach(audioSessionId: Int) {
        if (audioSessionId == sessionId || audioSessionId == 0) return
        release()
        sessionId = audioSessionId
        apply()
    }

    fun update(boostDb: Int, normalize: Boolean) {
        if (boostDb == this.boostDb && normalize == this.normalize) return
        this.boostDb = boostDb
        this.normalize = normalize
        apply()
    }

    private fun apply() {
        if (sessionId == 0) return
        try {
            if (boostDb > 0) {
                val e = enhancer ?: LoudnessEnhancer(sessionId).also { enhancer = it }
                e.setTargetGain(boostDb * 100) // mB
                e.enabled = true
            } else {
                enhancer?.enabled = false
            }
        } catch (t: Throwable) {
            Log.w(TAG, "LoudnessEnhancer indisponible", t)
        }
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                if (normalize) {
                    val d = dynamics ?: buildDynamics().also { dynamics = it }
                    d.enabled = true
                } else {
                    dynamics?.enabled = false
                }
            } catch (t: Throwable) {
                Log.w(TAG, "DynamicsProcessing indisponible", t)
            }
        }
    }

    @androidx.annotation.RequiresApi(28)
    private fun buildDynamics(): DynamicsProcessing {
        val config = DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2,
            false, 0, // pre-EQ
            true, 1,  // multiband compressor
            false, 0, // post-EQ
            true,     // limiter
        ).build()
        val dp = DynamicsProcessing(0, sessionId, config)
        // Compresseur pleine bande : ratio 3.5 au-dessus de -30 dB, +6 dB de gain de compensation
        dp.setMbcBandAllChannelsTo(0, DynamicsProcessing.MbcBand(true, 20000f, 3f, 80f, 3.5f, -30f, 0f, -90f, 1f, 0f, 6f))
        dp.setLimiterAllChannelsTo(DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, -2f, 0f))
        return dp
    }

    fun release() {
        runCatching { enhancer?.release() }
        runCatching { dynamics?.release() }
        enhancer = null
        dynamics = null
        sessionId = 0
    }

    companion object {
        private const val TAG = "AudioEffects"

        /** Gain linéaire du lecteur pour un volume en dB : atténuation si < 0, 1 sinon (l'amplification passe par LoudnessEnhancer). */
        fun linearGain(volumeDb: Int): Float =
            if (volumeDb >= 0) 1f else Math.pow(10.0, volumeDb / 20.0).toFloat()
    }
}
