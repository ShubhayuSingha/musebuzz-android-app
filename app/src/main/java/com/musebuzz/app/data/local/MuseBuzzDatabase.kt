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
    version = 5,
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

        val MIGRATION_4_5 = object : androidx.room.migration.Migration(4, 5) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `download_queue_new` (
                        `song_id` TEXT NOT NULL,
                        `parent_type` TEXT NOT NULL,
                        `parent_id` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `bytes_downloaded` INTEGER NOT NULL,
                        `total_bytes` INTEGER NOT NULL,
                        `error_message` TEXT,
                        `created_at` INTEGER NOT NULL,
                        PRIMARY KEY(`song_id`, `parent_type`, `parent_id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT OR REPLACE INTO `download_queue_new` (`song_id`, `parent_type`, `parent_id`, `status`, `bytes_downloaded`, `total_bytes`, `error_message`, `created_at`)
                    SELECT `song_id`, `parent_type`, `parent_id`, `status`, `bytes_downloaded`, `total_bytes`, `error_message`, `created_at` FROM `download_queue`
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE `download_queue`")
                db.execSQL("ALTER TABLE `download_queue_new` RENAME TO `download_queue`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_download_queue_song_id` ON `download_queue` (`song_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_download_queue_parent_type_parent_id` ON `download_queue` (`parent_type`, `parent_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_download_queue_status` ON `download_queue` (`status`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_download_queue_created_at` ON `download_queue` (`created_at`)")
            }
        }

        fun getInstance(context: Context): MuseBuzzDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    MuseBuzzDatabase::class.java,
                    "musebuzz_local.db"
                )
                    .addMigrations(MIGRATION_3_4, MIGRATION_4_5)
                    .fallbackToDestructiveMigration()
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
