package com.podcastmbab.data

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.podcastmbab.data.db.AppDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** La base v1 installée sur les téléphones doit passer en v2 sans perte (abonnements, progression). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class MigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java)

    @Test fun migrate1To2KeepsData() {
        helper.createDatabase("mig.db", 1).apply {
            execSQL("INSERT INTO podcast (id, feedUrl, title, author, description, subscribedAt, lastRefreshAt, autoDownload) VALUES (1, 'https://x/feed', 'Pod', '', '', 0, 0, 0)")
            execSQL(
                "INSERT INTO episode (id, podcastId, guid, title, description, pubDate, durationMs, audioUrl, positionMs, lastPlayedAt, completed, downloadState, downloadProgress) " +
                    "VALUES (10, 1, 'g', 'Ep', '', 0, 3600000, 'https://x/a.mp3', 123456, 0, 0, 'NONE', 0)"
            )
            close()
        }
        val db = helper.runMigrationsAndValidate("mig.db", 2, true, AppDatabase.MIGRATION_1_2)
        db.query("SELECT positionMs, isNew FROM episode WHERE id = 10").use { c ->
            c.moveToFirst()
            assertEquals(123456L, c.getLong(0))
            assertEquals(0, c.getInt(1))
        }
        db.query("SELECT volumeDbOverride FROM podcast WHERE id = 1").use { c ->
            c.moveToFirst()
            assertEquals(true, c.isNull(0))
        }
    }

    @Test fun migrate2To3PutsNewEpisodesInInbox() {
        helper.createDatabase("mig3.db", 2).apply {
            execSQL("INSERT INTO podcast (id, feedUrl, title, author, description, subscribedAt, lastRefreshAt, autoDownload) VALUES (1, 'https://x/feed', 'Pod', '', '', 0, 0, 0)")
            execSQL(
                "INSERT INTO episode (id, podcastId, guid, title, description, pubDate, durationMs, audioUrl, positionMs, lastPlayedAt, completed, downloadState, downloadProgress, isNew) " +
                    "VALUES (10, 1, 'a', 'Ancien', '', 0, 0, 'https://x/a.mp3', 5000, 0, 0, 'NONE', 0, 0), " +
                    "(11, 1, 'b', 'Nouveau', '', 0, 0, 'https://x/b.mp3', 0, 0, 0, 'NONE', 0, 1)"
            )
            close()
        }
        val db = helper.runMigrationsAndValidate("mig3.db", 3, true, AppDatabase.MIGRATION_2_3)
        db.query("SELECT id, inInbox, positionMs FROM episode ORDER BY id").use { c ->
            c.moveToNext(); assertEquals(0, c.getInt(1)); assertEquals(5000L, c.getLong(2))
            c.moveToNext(); assertEquals(1, c.getInt(1))
        }
    }

    @Test fun migrate3To4KeepsDataAndCreatesAdTables() {
        helper.createDatabase("mig4.db", 3).apply {
            execSQL("INSERT INTO podcast (id, feedUrl, title, author, description, subscribedAt, lastRefreshAt, autoDownload) VALUES (1, 'https://x/feed', 'Pod', '', '', 0, 0, 0)")
            execSQL(
                "INSERT INTO episode (id, podcastId, guid, title, description, pubDate, durationMs, audioUrl, positionMs, lastPlayedAt, completed, downloadState, downloadProgress, isNew, inInbox) " +
                    "VALUES (10, 1, 'a', 'Ep', '', 0, 0, 'https://x/a.mp3', 4242, 0, 0, 'DONE', 100, 0, 1)"
            )
            close()
        }
        val db = helper.runMigrationsAndValidate("mig4.db", 4, true, AppDatabase.MIGRATION_3_4)
        db.query("SELECT positionMs, inInbox, adAnalysis, analysisPath FROM episode WHERE id = 10").use { c ->
            c.moveToFirst()
            assertEquals(4242L, c.getLong(0)); assertEquals(1, c.getInt(1)); assertEquals("NONE", c.getString(2)); assertEquals(true, c.isNull(3))
        }
        db.query("SELECT adInitState FROM podcast WHERE id = 1").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
        db.execSQL("INSERT INTO ad_segment (episodeId, startMs, endMs, source, confidence, enabled) VALUES (10, 0, 1000, 'DAI', 0.9, 1)")
        db.execSQL("PRAGMA foreign_keys = ON") // activé par Room dans l'app
        db.execSQL("DELETE FROM episode WHERE id = 10")
        db.query("SELECT COUNT(*) FROM ad_segment").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
    }

    @Test fun migrate4To5AddsStreamColumns() {
        helper.createDatabase("mig5.db", 4).apply {
            execSQL("INSERT INTO podcast (id, feedUrl, title, author, description, subscribedAt, lastRefreshAt, autoDownload, adInitState) VALUES (1, 'https://x/feed', 'Pod', '', '', 0, 0, 0, 1)")
            execSQL(
                "INSERT INTO episode (id, podcastId, guid, title, description, pubDate, durationMs, audioUrl, positionMs, lastPlayedAt, completed, downloadState, downloadProgress, isNew, inInbox, analysisKeptAt, adAnalysis) " +
                    "VALUES (10, 1, 'a', 'Ep', '', 0, 0, 'https://x/a.mp3', 777, 0, 0, 'NONE', 0, 0, 0, 0, 'DONE')"
            )
            close()
        }
        val db = helper.runMigrationsAndValidate("mig5.db", 5, true, AppDatabase.MIGRATION_4_5)
        db.query("SELECT positionMs, adAnalysis, streamPath, streamComplete FROM episode WHERE id = 10").use { c ->
            c.moveToFirst()
            assertEquals(777L, c.getLong(0)); assertEquals("DONE", c.getString(1)); assertEquals(true, c.isNull(2)); assertEquals(0, c.getInt(3))
        }
    }

    @Test fun migrate5To6CreatesAnalysisLog() {
        helper.createDatabase("mig6.db", 5).apply {
            execSQL("INSERT INTO podcast (id, feedUrl, title, author, description, subscribedAt, lastRefreshAt, autoDownload, adInitState) VALUES (1, 'https://x/feed', 'Pod', '', '', 0, 0, 0, 1)")
            execSQL(
                "INSERT INTO episode (id, podcastId, guid, title, description, pubDate, durationMs, audioUrl, positionMs, lastPlayedAt, completed, downloadState, downloadProgress, isNew, inInbox, analysisKeptAt, adAnalysis, streamComplete, streamAt) " +
                    "VALUES (10, 1, 'a', 'Ep', '', 0, 0, 'https://x/a.mp3', 55, 0, 0, 'NONE', 0, 0, 0, 0, 'DONE', 0, 0)"
            )
            close()
        }
        val db = helper.runMigrationsAndValidate("mig6.db", 6, true, AppDatabase.MIGRATION_5_6)
        db.execSQL("INSERT INTO ad_analysis_log (episodeId, at, kind, host, cleanVersion, compared, daiZones, newFingerprints, libraryMatches, adMs, compareBytes, tookMs) VALUES (10, 1, 'download', 'megaphone', 0, 1, 4, 0, 0, 197000, 114000000, 900)")
        db.query("SELECT positionMs FROM episode WHERE id = 10").use { c -> c.moveToFirst(); assertEquals(55L, c.getLong(0)) }
        db.query("SELECT COUNT(*) FROM ad_analysis_log").use { c -> c.moveToFirst(); assertEquals(1, c.getInt(0)) }
    }

    @Test fun migrate6To7AddsSourceUrlAndNote() {
        helper.createDatabase("mig7.db", 6).apply {
            execSQL("INSERT INTO podcast (id, feedUrl, title, author, description, subscribedAt, lastRefreshAt, autoDownload, adInitState) VALUES (1, 'https://x/feed', 'Pod', '', '', 0, 0, 0, 1)")
            execSQL(
                "INSERT INTO episode (id, podcastId, guid, title, description, pubDate, durationMs, audioUrl, positionMs, lastPlayedAt, completed, downloadState, downloadProgress, localPath, isNew, inInbox, analysisKeptAt, adAnalysis, streamComplete, streamAt) " +
                    "VALUES (10, 1, 'a', 'Ep', '', 0, 0, 'https://x/a.mp3', 77, 0, 0, 'DONE', 100, '/f/10.mp3', 0, 0, 0, 'DONE', 0, 0)"
            )
            close()
        }
        val db = helper.runMigrationsAndValidate("mig7.db", 7, true, AppDatabase.MIGRATION_6_7)
        db.query("SELECT positionMs, sourceUrl FROM episode WHERE id = 10").use { c ->
            c.moveToFirst(); assertEquals(77L, c.getLong(0)); assertTrue(c.isNull(1))
        }
        db.execSQL("INSERT INTO ad_analysis_log (episodeId, at, kind, host, cleanVersion, compared, daiZones, newFingerprints, libraryMatches, adMs, compareBytes, tookMs, note) VALUES (10, 1, 'download', 'simplecast', 1, 1, 3, 0, 0, 90000, 1, 1, 'x')")
    }

    @Test fun migrate7To8AddsFingerprintMethod() {
        helper.createDatabase("mig8.db", 7).apply {
            execSQL("INSERT INTO ad_fingerprint (id, podcastId, frames, frameDurationUs, status, occurrences, firstSeenAt, lastSeenAt, origin) VALUES (1, NULL, x'00', 26122, 'AD', 2, 0, 0, 'shared')")
            close()
        }
        val db = helper.runMigrationsAndValidate("mig8.db", 8, true, AppDatabase.MIGRATION_7_8)
        db.query("SELECT method, occurrences FROM ad_fingerprint WHERE id = 1").use { c ->
            c.moveToFirst(); assertEquals("frames", c.getString(0)); assertEquals(2, c.getInt(1))
        }
    }
}
