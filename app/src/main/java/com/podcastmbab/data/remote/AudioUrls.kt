package com.podcastmbab.data.remote

import java.net.URI

/**
 * Spec 09 — nettoyage des URL audio avant lecture / téléchargement (l'URL du flux n'est jamais modifiée en base).
 *
 * 1. Préfixes de mesure d'audience (Podtrac, Podsights, Chartable…) : ils ne font que rediriger, l'URL réelle
 *    est écrite dans leur chemin. On les retire (moins de pistage, et indispensable pour l'étape 2).
 * 2. Simplecast (`*.simplecastaudio.com`) : les paramètres AdsWizz `aw*` déclenchent l'insertion de pubs.
 *    Sans eux, le serveur renvoie l'épisode d'origine (mesuré sur 99% Invisible, This American Life,
 *    Dunc'd On : durée = durée annoncée par le flux).
 */
object AudioUrls {

    /** Hôtes de préfixes de mesure connus (redirection pure). */
    private val PREFIX_HOSTS = setOf(
        "pdst.fm", "dts.podtrac.com", "podtrac.com", "mgln.ai", "pfx.vpixl.com", "prefix.up.audio",
        "pscrb.fm", "tracking.swap.fm", "chtbl.com", "chrt.fm", "op3.dev", "arttrk.com",
        "claritaspod.com", "verifi.podscribe.com", "podcorn.com", "growthchartr.com",
    )

    private val HOSTNAME = Regex("""^[a-z0-9-]+(\.[a-z0-9-]+)+$""")
    private val AUDIO_SEGMENT = Regex("""\.(mp3|m4a|mp4|aac|ogg|opus|mp)$""")

    data class Cleaned(val url: String, val removedPrefixes: Int, val removedAdParams: Boolean) {
        val changed get() = removedPrefixes > 0 || removedAdParams
    }

    fun clean(url: String, skipPrefixes: Boolean = true, stripAdParams: Boolean = true): Cleaned {
        var u = url.trim()
        var prefixes = 0
        if (skipPrefixes) {
            repeat(10) {
                val next = unwrapOnce(u) ?: return@repeat
                u = next
                prefixes++
            }
        }
        var stripped = false
        if (stripAdParams) {
            val r = stripSimplecastAdParams(u)
            stripped = r != u
            u = r
        }
        return Cleaned(u, prefixes, stripped)
    }

    /** Retire UN préfixe si l'hôte en est un, sinon null. */
    internal fun unwrapOnce(url: String): String? {
        val (scheme, rest) = url.split("://", limit = 2).takeIf { it.size == 2 } ?: return null
        val host = rest.substringBefore('/').substringBefore('?').lowercase()
        if (host !in PREFIX_HOSTS) return null
        val pathAndQuery = rest.substringAfter('/', "")
        val path = pathAndQuery.substringBefore('?')
        val query = pathAndQuery.substringAfter('?', "")
        val segs = path.split('/')
        // Premier segment qui ressemble à un nom d'hôte (et n'est pas le fichier audio final)
        for (i in segs.indices) {
            val s = segs[i].lowercase()
            if (i < segs.size - 1 && HOSTNAME.matches(s) && !AUDIO_SEGMENT.containsMatchIn(s)) {
                val target = segs.subList(i, segs.size).joinToString("/")
                val proto = if (scheme.equals("http", true)) "https" else scheme
                return "$proto://$target" + if (query.isNotEmpty()) "?$query" else ""
            }
        }
        return null
    }

    /** Hébergeur reconnu d'après l'hôte de l'URL réelle (onglet Analyses). */
    fun hostLabel(url: String): String {
        val h = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return "inconnu"
        return when {
            h.endsWith("simplecastaudio.com") || h.endsWith("simplecast.com") -> "simplecast"
            h.endsWith("megaphone.fm") -> "megaphone"
            h.endsWith("art19.com") -> "art19"
            h.endsWith("audiomeans.fr") -> "audiomeans"
            h.endsWith("acast.com") -> "acast"
            h.endsWith("omny.fm") || h.endsWith("omnycontent.com") -> "omny"
            h.endsWith("libsyn.com") -> "libsyn"
            h.endsWith("anchor.fm") || h.endsWith("spotify.com") || h.endsWith("podcasters.spotify.com") -> "spotify"
            h.endsWith("buzzsprout.com") -> "buzzsprout"
            h.endsWith("ausha.co") -> "ausha"
            else -> h.split('.').takeLast(2).joinToString(".")
        }
    }

    internal fun stripSimplecastAdParams(url: String): String {
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return url
        if (!host.endsWith("simplecastaudio.com")) return url
        val base = url.substringBefore('?')
        val query = url.substringAfter('?', "")
        if (query.isEmpty()) return url
        val kept = query.split('&').filter { p ->
            val key = p.substringBefore('=')
            p.isNotEmpty() && !key.startsWith("aw", ignoreCase = true)
        }
        return if (kept.isEmpty()) base else base + "?" + kept.joinToString("&")
    }
}
