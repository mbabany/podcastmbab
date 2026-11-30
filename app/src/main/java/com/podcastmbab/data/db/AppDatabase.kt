package com.podcastmbab.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

class Converters {
    @TypeConverter fun fromDownload(s: DownloadState): String = s.name
    @TypeConverter fun toDownload(s: String): DownloadState = DownloadState.valueOf(s)
    @TypeConverter fun fromSource(s: ChapterSource): String = s.name
    @TypeConverter fun toSource(s: String): ChapterSource = ChapterSource.valueOf(s)
    @TypeConverter fun fromAdSource(s: AdSource): String = s.name
    @TypeConverter fun toAdSource(s: String): AdSource = AdSource.valueOf(s)
    @TypeConverter fun fromFpStatus(s: FingerprintStatus): String = s.name
    @TypeConverter fun toFpStatus(s: String): FingerprintStatus = FingerprintStatus.valueOf(s)
    @TypeConverter fun fromAnalysis(s: AdAnalysisState): String = s.name
    @TypeConverter fun toAnalysis(s: String): AdAnalysisState = AdAnalysisState.valueOf(s)
}

@Database(
    entities = [PodcastEntity::class, EpisodeEntity::class, ChapterEntity::class, AdSegmentEntity::class, AdFingerprintEntity::class, AdAnalysisLogEntity::class],
    version = 8,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun podcastDao(): PodcastDao
    abstract fun episodeDao(): EpisodeDao
    abstract fun chapterDao(): ChapterDao
    abstract fun adDao(): AdDao

    companion object {
        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, DB_NAME)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8)
                .build()

        const val DB_NAME = "podcastmbab.db"

        /** v2 : pastille « nouveaux épisodes » + volume par podcast. Aucune donnée perdue. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE episode ADD COLUMN isNew INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE podcast ADD COLUMN volumeDbOverride INTEGER")
            }
        }

        /** v3 : onglet Nouveautés limité aux épisodes arrivés après l'abonnement (colonne inInbox). */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE episode ADD COLUMN inInbox INTEGER NOT NULL DEFAULT 0")
                // Les épisodes déjà signalés « nouveaux » entrent dans les Nouveautés.
                db.execSQL("UPDATE episode SET inInbox = 1 WHERE isNew = 1")
            }
        }

        /** v8 : empreintes du son dans la bibliothèque (colonne method). */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE ad_fingerprint ADD COLUMN method TEXT NOT NULL DEFAULT 'frames'")
            }
        }

        /** v7 : URL réellement téléchargée (détecte les fichiers pris avec pubs) + raison dans le journal. */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE episode ADD COLUMN sourceUrl TEXT")
                db.execSQL("ALTER TABLE ad_analysis_log ADD COLUMN note TEXT")
            }
        }

        /** v6 : journal des analyses (onglet Analyses). */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS ad_analysis_log (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, episodeId INTEGER NOT NULL, at INTEGER NOT NULL,
                        kind TEXT NOT NULL, host TEXT NOT NULL, cleanVersion INTEGER NOT NULL, compared INTEGER NOT NULL,
                        daiZones INTEGER NOT NULL, newFingerprints INTEGER NOT NULL, libraryMatches INTEGER NOT NULL,
                        adMs INTEGER NOT NULL, compareBytes INTEGER NOT NULL, tookMs INTEGER NOT NULL, error TEXT,
                        FOREIGN KEY(episodeId) REFERENCES episode(id) ON UPDATE NO ACTION ON DELETE CASCADE)"""
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_ad_analysis_log_episodeId ON ad_analysis_log (episodeId)")
            }
        }

        /** v5 : streaming analysé (fichier capturé pendant l'écoute). */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE episode ADD COLUMN streamPath TEXT")
                db.execSQL("ALTER TABLE episode ADD COLUMN streamComplete INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE episode ADD COLUMN streamAt INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v4 : segments de pub, bibliothèque d'empreintes, corbeille d'analyse (spec 09). */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE podcast ADD COLUMN adInitState INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE episode ADD COLUMN analysisPath TEXT")
                db.execSQL("ALTER TABLE episode ADD COLUMN analysisKeptAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE episode ADD COLUMN adAnalysis TEXT NOT NULL DEFAULT 'NONE'")
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS ad_segment (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, episodeId INTEGER NOT NULL,
                        startMs INTEGER NOT NULL, endMs INTEGER NOT NULL, source TEXT NOT NULL,
                        confidence REAL NOT NULL, enabled INTEGER NOT NULL, fingerprintId INTEGER,
                        FOREIGN KEY(episodeId) REFERENCES episode(id) ON UPDATE NO ACTION ON DELETE CASCADE)"""
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_ad_segment_episodeId ON ad_segment (episodeId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_ad_segment_fingerprintId ON ad_segment (fingerprintId)")
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS ad_fingerprint (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, podcastId INTEGER, frames BLOB NOT NULL,
                        frameDurationUs INTEGER NOT NULL, status TEXT NOT NULL, occurrences INTEGER NOT NULL,
                        firstSeenAt INTEGER NOT NULL, lastSeenAt INTEGER NOT NULL, clipPath TEXT, origin TEXT NOT NULL)"""
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_ad_fingerprint_podcastId ON ad_fingerprint (podcastId)")
            }
        }
    }
}
