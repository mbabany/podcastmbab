package com.podcastmbab.data.remote

object DurationParser {
    /** `itunes:duration` : "HH:MM:SS", "MM:SS" ou secondes (éventuellement décimales). Renvoie des ms, 0 si inconnu. */
    fun parseToMs(raw: String?): Long {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return 0
        if (':' !in s) return ((s.toDoubleOrNull() ?: 0.0) * 1000).toLong()
        val parts = s.split(':').map { it.trim().toDoubleOrNull() ?: return 0 }
        var sec = 0.0
        for (p in parts) sec = sec * 60 + p
        return (sec * 1000).toLong()
    }
}
