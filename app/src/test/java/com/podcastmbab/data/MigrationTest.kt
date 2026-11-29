package com.podcastmbab.data

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.podcastmbab.data.db.AppDatabase
import org.junit.Assert.assertEquals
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
}
