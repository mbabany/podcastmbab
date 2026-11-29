package com.podcastmbab.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters

class Converters {
    @TypeConverter fun fromDownload(s: DownloadState): String = s.name
    @TypeConverter fun toDownload(s: String): DownloadState = DownloadState.valueOf(s)
    @TypeConverter fun fromSource(s: ChapterSource): String = s.name
    @TypeConverter fun toSource(s: String): ChapterSource = ChapterSource.valueOf(s)
}

@Database(
    entities = [PodcastEntity::class, EpisodeEntity::class, ChapterEntity::class],
    version = 1,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun podcastDao(): PodcastDao
    abstract fun episodeDao(): EpisodeDao
    abstract fun chapterDao(): ChapterDao

    companion object {
        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "podcastmbab.db").build()
    }
}
