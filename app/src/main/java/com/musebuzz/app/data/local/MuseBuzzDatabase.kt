package com.musebuzz.app.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import com.musebuzz.app.data.local.converters.Converters
import com.musebuzz.app.data.local.dao.*
import com.musebuzz.app.data.local.entities.*

@Database(
    entities = [
        AlbumEntity::class,
        ArtistEntity::class,
        SongEntity::class,
        PlaylistEntity::class,
        PlaylistSongEntity::class,
        LikedSongEntity::class,
        SavedAlbumEntity::class,
        SavedArtistEntity::class,
        GeneratedPlaylistEntity::class,
        ProfileEntity::class,
        ListeningHistoryEntity::class,
        PlaybackStateEntity::class,
        UserContextSettingEntity::class,
        SearchHistoryEntity::class,
        SongDownloadEntity::class,
        DownloadQueueEntity::class,
        DownloadedCollectionEntity::class
    ],
    version = 4,
    exportSchema = false
)
@TypeConverters(Converters::class)
abstract class MuseBuzzDatabase : RoomDatabase() {

    abstract fun songDao(): SongDao
    abstract fun albumDao(): AlbumDao
    abstract fun artistDao(): ArtistDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun likedSongDao(): LikedSongDao
    abstract fun savedAlbumDao(): SavedAlbumDao
    abstract fun savedArtistDao(): SavedArtistDao
    abstract fun generatedPlaylistDao(): GeneratedPlaylistDao
    abstract fun playbackStateDao(): PlaybackStateDao
    abstract fun userContextSettingsDao(): UserContextSettingsDao
    abstract fun listeningHistoryDao(): ListeningHistoryDao
    abstract fun searchHistoryDao(): SearchHistoryDao
    abstract fun songDownloadDao(): SongDownloadDao
    abstract fun downloadQueueDao(): DownloadQueueDao
    abstract fun downloadedCollectionDao(): DownloadedCollectionDao

    companion object {
        @Volatile
        private var INSTANCE: MuseBuzzDatabase? = null

        val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE playback_state ADD COLUMN sync_status INTEGER NOT NULL DEFAULT 0")
            }
        }

        fun getInstance(context: Context): MuseBuzzDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    MuseBuzzDatabase::class.java,
                    "musebuzz_local.db"
                )
                    .addMigrations(MIGRATION_3_4)
                    .fallbackToDestructiveMigration()
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
