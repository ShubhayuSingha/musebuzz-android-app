package com.musebuzz.app.data.local.entities

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.musebuzz.app.data.local.SyncStatus

@Entity(tableName = "albums")
data class AlbumEntity(
    @PrimaryKey
    val id: String,
    val created_at: String,
    val title: String? = null,
    val image_path: String? = null,
    val artist_id: String? = null,
    val genre: String? = null,
    val release_type: String? = null,
    val local_image_path: String? = null
)

@Entity(tableName = "artists")
data class ArtistEntity(
    @PrimaryKey
    val id: String,
    val created_at: String,
    val name: String? = null,
    val image_path: String? = null,
    val local_image_path: String? = null
)

@Entity(
    tableName = "songs",
    indices = [
        Index(value = ["album_id"]),
        Index(value = ["is_downloaded"])
    ]
)
data class SongEntity(
    @PrimaryKey
    val id: String,
    val created_at: String,
    val title: String? = null,
    val duration_seconds: Long? = null,
    val album_id: String? = null,
    val song_path: String? = null,
    val language: String? = null,
    val tags: List<String>? = null,
    val lyrics_snippet: String? = null,
    val narration_text: String? = null,
    val local_audio_path: String? = null,
    val is_downloaded: Boolean = false,
    val downloaded_at: Long? = null
)

@Entity(
    tableName = "playlists",
    indices = [
        Index(value = ["user_id"])
    ]
)
data class PlaylistEntity(
    @PrimaryKey
    val id: String,
    val created_at: String,
    val title: String? = null,
    val image_path: String? = null,
    val user_id: String? = null,
    val description: String? = null,
    val last_accessed_at: String,
    val type: String,
    val sync_status: Int = SyncStatus.SYNCED,
    val is_downloaded: Boolean = false,
    val local_image_path: String? = null
)

@Entity(
    tableName = "playlist_songs",
    primaryKeys = ["playlist_id", "song_id"],
    indices = [
        Index(value = ["playlist_id"]),
        Index(value = ["song_id"])
    ]
)
data class PlaylistSongEntity(
    val playlist_id: String,
    val song_id: String,
    val song_order: Double,
    val created_at: String,
    val sync_status: Int = SyncStatus.SYNCED
)

@Entity(
    tableName = "liked_songs",
    primaryKeys = ["user_id", "song_id"],
    indices = [
        Index(value = ["user_id"]),
        Index(value = ["song_id"])
    ]
)
data class LikedSongEntity(
    val user_id: String,
    val song_id: String,
    val created_at: String,
    val sync_status: Int = SyncStatus.SYNCED
)

@Entity(
    tableName = "saved_albums",
    primaryKeys = ["user_id", "album_id"],
    indices = [
        Index(value = ["user_id"]),
        Index(value = ["album_id"])
    ]
)
data class SavedAlbumEntity(
    val user_id: String,
    val album_id: String,
    val created_at: String,
    val last_accessed_at: String,
    val is_downloaded: Boolean = false,
    val sync_status: Int = SyncStatus.SYNCED
)

@Entity(
    tableName = "saved_artists",
    primaryKeys = ["user_id", "artist_id"],
    indices = [
        Index(value = ["user_id"]),
        Index(value = ["artist_id"])
    ]
)
data class SavedArtistEntity(
    val user_id: String,
    val artist_id: String,
    val created_at: String,
    val last_accessed_at: String,
    val sync_status: Int = SyncStatus.SYNCED
)

@Entity(
    tableName = "generated_playlists",
    indices = [
        Index(value = ["user_id"])
    ]
)
data class GeneratedPlaylistEntity(
    @PrimaryKey
    val id: String,
    val user_id: String,
    val title: String,
    val description: String? = null,
    val image_url: String? = null,
    val song_ids: List<String>? = null,
    val type: String,
    val created_at: String,
    val is_downloaded: Boolean = false
)

@Entity(tableName = "profiles")
data class ProfileEntity(
    @PrimaryKey
    val id: String,
    val updated_at: String? = null,
    val full_name: String? = null,
    val username: String? = null,
    val avatar_url: String? = null
)

@Entity(
    tableName = "listening_history",
    indices = [
        Index(value = ["user_id"]),
        Index(value = ["song_id"]),
        Index(value = ["sync_status"])
    ]
)
data class ListeningHistoryEntity(
    @PrimaryKey
    val id: String,
    val user_id: String,
    val song_id: String,
    val context_type: String? = null,
    val played_at: String,
    val duration_listened: Int? = null,
    val skipped: Boolean? = null,
    val completed: Boolean? = null,
    val sync_status: Int = SyncStatus.SYNCED
)

@Entity(tableName = "playback_state")
data class PlaybackStateEntity(
    @PrimaryKey
    val user_id: String,
    val active_song_id: String? = null,
    val is_playing: Boolean? = null,
    val progress_ms: Int? = null,
    val queue_state: String? = null,
    val updated_at: String,
    val sync_status: Int = SyncStatus.SYNCED
)

@Entity(
    tableName = "user_context_settings",
    primaryKeys = ["user_id", "context_id"],
    indices = [
        Index(value = ["user_id"])
    ]
)
data class UserContextSettingEntity(
    val user_id: String,
    val context_id: String,
    val shuffle_mode: Boolean? = null,
    val repeat_mode: String? = null,
    val updated_at: String? = null,
    val sync_status: Int = SyncStatus.SYNCED
)

@Entity(
    tableName = "search_history",
    indices = [
        Index(value = ["user_id"]),
        Index(value = ["updated_at"])
    ]
)
data class SearchHistoryEntity(
    @PrimaryKey
    val id: String,
    val user_id: String,
    val item_id: String,
    val item_type: String,
    val title: String,
    val subtitle: String? = null,
    val image_path: String? = null,
    val updated_at: String,
    val sync_status: Int = SyncStatus.SYNCED
)

@Entity(
    tableName = "song_downloads",
    indices = [
        Index(value = ["song_id"]),
        Index(value = ["parent_type", "parent_id"]),
        Index(value = ["user_id"])
    ]
)
data class SongDownloadEntity(
    @PrimaryKey
    val id: String,
    val song_id: String,
    val parent_type: String, // "album", "playlist", "liked"
    val parent_id: String,   // albumId, playlistId, or userId
    val user_id: String,
    val file_path: String,
    val downloaded_at: Long
)

@Entity(
    tableName = "download_queue",
    primaryKeys = ["song_id", "parent_type", "parent_id"],
    indices = [
        Index(value = ["song_id"]),
        Index(value = ["parent_type", "parent_id"]),
        Index(value = ["status"]),
        Index(value = ["created_at"])
    ]
)
data class DownloadQueueEntity(
    val song_id: String,
    val parent_type: String, // "playlist", "album", "liked", "mix"
    val parent_id: String,
    val status: String,      // "QUEUED", "DOWNLOADING", "PAUSED", "COMPLETED", "FAILED"
    val bytes_downloaded: Long = 0L,
    val total_bytes: Long = 0L,
    val error_message: String? = null,
    val created_at: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "downloaded_collections",
    indices = [
        Index(value = ["parent_type", "parent_id"], unique = true),
        Index(value = ["user_id"])
    ]
)
data class DownloadedCollectionEntity(
    @PrimaryKey
    val id: String,          // e.g. "liked:liked", "album:123", "playlist:456", "mix:789"
    val parent_type: String, // "liked", "playlist", "album", "mix"
    val parent_id: String,
    val user_id: String,
    val status: String,      // "DOWNLOADING", "PAUSED", "COMPLETED"
    val total_songs: Int = 0,
    val downloaded_at: Long = System.currentTimeMillis()
)

