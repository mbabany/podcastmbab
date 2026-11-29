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
}

@Database(
    entities = [PodcastEntity::class, EpisodeEntity::class, ChapterEntity::class],
    version = 3,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun podcastDao(): PodcastDao
    abstract fun episodeDao(): EpisodeDao
    abstract fun chapterDao(): ChapterDao

    companion object {
        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, DB_NAME)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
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
    }
}
