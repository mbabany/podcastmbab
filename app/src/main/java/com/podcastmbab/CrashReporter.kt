package com.podcastmbab

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Enregistre le dernier plantage dans un fichier ; l'app l'affiche au redémarrage avec un bouton « Partager ».
 * Utile tant que l'app est installée hors Play Store (pas de rapports de crash automatiques).
 */
object CrashReporter {
    private fun file(ctx: Context) = File(ctx.filesDir, "last_crash.txt")

    fun install(ctx: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val sw = StringWriter()
                error.printStackTrace(PrintWriter(sw))
                val info = packageInfo(ctx)
                file(ctx).writeText(
                    buildString {
                        appendLine("podcastmbab $info — ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date())}")
                        appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) — ${Build.MANUFACTURER} ${Build.MODEL}")
                        appendLine("Thread : ${thread.name}")
                        appendLine()
                        append(sw.toString())
                    }
                )
            }
            previous?.uncaughtException(thread, error)
        }
    }

    private fun packageInfo(ctx: Context): String = runCatching {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        "${pi.versionName} (${if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()})"
    }.getOrDefault("?")

    /**
     * Rapport à afficher : plantage Java enregistré par [install], sinon (Android 11+) la dernière fin
     * anormale du processus enregistrée par le système (plantage natif, gel, arrêt mémoire…), une seule fois.
     */
    fun read(ctx: Context): String? =
        file(ctx).takeIf { it.exists() }?.readText() ?: lastAbnormalExit(ctx)

    fun clear(ctx: Context) {
        file(ctx).delete()
        if (Build.VERSION.SDK_INT >= 30) {
            lastExitInfo(ctx)?.let { prefs(ctx).edit().putLong(KEY_SEEN, it.timestamp).apply() }
        }
    }

    private const val KEY_SEEN = "lastSeenExitTimestamp"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("crash_reporter", Context.MODE_PRIVATE)

    @androidx.annotation.RequiresApi(30)
    private fun lastExitInfo(ctx: Context): android.app.ApplicationExitInfo? {
        val am = ctx.getSystemService(android.app.ActivityManager::class.java) ?: return null
        return runCatching { am.getHistoricalProcessExitReasons(ctx.packageName, 0, 1).firstOrNull() }.getOrNull()
    }

    private fun lastAbnormalExit(ctx: Context): String? {
        if (Build.VERSION.SDK_INT < 30) return null
        val info = lastExitInfo(ctx) ?: return null
        val seen = prefs(ctx).getLong(KEY_SEEN, 0)
        if (info.timestamp <= seen) return null
        val reason = when (info.reason) {
            android.app.ApplicationExitInfo.REASON_CRASH -> "plantage (Java/Kotlin)"
            android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "plantage natif"
            android.app.ApplicationExitInfo.REASON_ANR -> "application figée (ANR)"
            android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "manque de mémoire"
            android.app.ApplicationExitInfo.REASON_SIGNALED -> "processus tué (signal ${info.status})"
            android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "ressources excessives"
            android.app.ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "échec d'initialisation"
            android.app.ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "dépendance arrêtée"
            android.app.ApplicationExitInfo.REASON_OTHER -> "autre (système)"
            else -> null // sortie normale, arrêt par l'utilisateur, mise à jour… : rien à signaler
        } ?: run { prefs(ctx).edit().putLong(KEY_SEEN, info.timestamp).apply(); return null }
        val trace = runCatching {
            info.traceInputStream?.use { it.readBytes().decodeToString().take(6000) }
        }.getOrNull()
        return buildString {
            appendLine("podcastmbab ${packageInfo(ctx)} — fin anormale du processus")
            appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) — ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Quand : ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date(info.timestamp))}")
            appendLine("Raison : $reason (code ${info.reason}, statut ${info.status})")
            info.description?.let { appendLine("Détail : $it") }
            appendLine("Importance : ${info.importance}, mémoire PSS ${info.pss} ko")
            if (!trace.isNullOrBlank()) { appendLine(); append(trace) }
        }
    }
}
