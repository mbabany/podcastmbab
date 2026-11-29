package com.podcastmbab.ui

import java.text.DateFormat
import java.util.Date
import java.util.Locale

object Format {
    fun clock(ms: Long): String {
        val total = (ms.coerceAtLeast(0) / 1000)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.ROOT, "%d:%02d", m, s)
    }

    fun minutes(ms: Long): String {
        val min = (ms / 60_000).coerceAtLeast(if (ms > 0) 1 else 0)
        return if (min >= 60) "${min / 60} h ${(min % 60).toString().padStart(2, '0')}" else "$min min"
    }

    /** Temps restant tenant compte de la vitesse (spec 05). */
    fun remaining(positionMs: Long, durationMs: Long, speed: Float): String =
        "-" + clock(((durationMs - positionMs).coerceAtLeast(0) / speed.coerceAtLeast(0.1f)).toLong())

    fun date(ms: Long): String =
        if (ms <= 0) "" else DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(ms))

    fun db(v: Int): String = when {
        v > 0 -> "+$v dB"
        v < 0 -> "$v dB"
        else -> "0 dB"
    }

    fun speed(s: Float): String = String.format(Locale.getDefault(), "%.1f×", s)
}
