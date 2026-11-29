package com.musebuzz.app.data.local

import android.content.Context
import android.util.Log
import com.musebuzz.app.data.Supabase
import com.musebuzz.app.data.local.entities.LikedSongEntity
import com.musebuzz.app.data.local.entities.ListeningHistoryEntity
import com.musebuzz.app.data.local.entities.PlaylistEntity
import com.musebuzz.app.data.local.entities.PlaylistSongEntity
import com.musebuzz.app.data.local.entities.SavedAlbumEntity
import com.musebuzz.app.data.local.entities.SavedArtistEntity
import com.musebuzz.app.data.local.entities.UserContextSettingEntity
import com.musebuzz.app.data.models.LikedSongRow
import com.musebuzz.app.data.models.ListeningHistoryRow
import com.musebuzz.app.data.models.Playlist
import com.musebuzz.app.data.models.PlaylistInsertRow
import com.musebuzz.app.data.models.PlaylistSongInsertRow
import com.musebuzz.app.data.models.PlaylistUpdateRow
import com.musebuzz.app.data.models.SavedAlbum
import com.musebuzz.app.data.models.SavedArtist
import com.musebuzz.app.data.models.UserContextSetting
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant

object SyncManager {

    private const val TAG = "SyncManager"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()

    private var database: MuseBuzzDatabase? = null

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    fun init(context: Context) {
        database = MuseBuzzDatabase.getInstance(context)
    }

    private fun getDb(): MuseBuzzDatabase {
        return database ?: throw IllegalStateException("SyncManager must be initialized before use")
    }

    private fun currentUserId(): String? {
        return Supabase.client.auth.currentUserOrNull()?.id
    }

    fun onNetworkAvailable() {
        scope.launch {
            flushAll()
        }
    }

    fun triggerSync() {
        scope.launch {
            flushAll()
        }
    }

    suspend fun flushAll(): Boolean = withContext(Dispatchers.IO) {
        if (!NetworkMonitor.isCurrentlyOnline()) {
            Log.d(TAG, "Offline. Skipping sync.")
            return@withContext false
        }

        val userId = currentUserId()
        if (userId == null) {
            Log.d(TAG, "No authenticated user. Skipping sync.")
            return@withContext false
        }

        syncMutex.withLock {
            _isSyncing.value = true
            try {
                Log.i(TAG, "Starting two-way synchronization outbox flush for user $userId...")

                flushListeningHistory(userId)
                flushLikedSongs(userId)
                flushPlaylists(userId)
                flushPlaylistSongs()
                flushSavedAlbums(userId)
                flushSavedArtists(userId)
                flushContextSettings(userId)

                // After outbox is pushed, pull latest changes from server into Room
                syncDown(userId)

                // Resume any downloads queued for Wi-Fi if network allows
                DownloadManager.resumeWifiDownloadsIfConnected()

                // Sync all downloaded collections in the background if network allows
                DownloadManager.syncDownloadedCollections()

                Log.i(TAG, "Completed two-way synchronization successfully.")
                true
            } catch (e: Exception) {
                Log.e(TAG, "Error during two-way sync: ${e.message}", e)
                false
            } finally {
                _isSyncing.value = false
            }
        }
    }

    /* ====================================================================
       1. LISTENING HISTORY FLUSH
    ==================================================================== */

    private suspend fun flushListeningHistory(userId: String) {
        val db = getDb()
        val pending = db.listeningHistoryDao().getPendingHistory()
        if (pending.isEmpty()) return

        Log.i(TAG, "Flushing ${pending.size} pending listening history records to Supabase...")

        for (item in pending) {
            try {
                val payload = ListeningHistoryRow(
                    id = item.id,
                    userId = userId,
                    songId = item.song_id,
                    contextType = item.context_type,
                    playedAt = item.played_at,
                    durationListened = item.duration_listened,
                    skipped = item.skipped,
                    completed = item.completed
                )
                Supabase.client.from("listening_history").insert(payload)
                db.listeningHistoryDao().markHistorySynced(item.id)
                Log.i(TAG, "Synced listening history item: ${item.id} for song: ${item.song_id}")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to flush listening history item ${item.id}: ${e.message}")
            }
        }
    }

    /* ====================================================================
       2. LIKED SONGS FLUSH
    ==================================================================== */

    private suspend fun flushLikedSongs(userId: String) {
        val db = getDb()
        val pending = db.likedSongDao().getPendingLikedSongs()
        if (pending.isEmpty()) return

        Log.i(TAG, "Flushing ${pending.size} pending liked songs changes to Supabase...")

        for (item in pending) {
            try {
                when (item.sync_status) {
                    SyncStatus.PENDING_INSERT -> {
                        Supabase.client.from("liked_songs").upsert(
                            LikedSongRow(
                                userId = userId,
                                songId = item.song_id,
                                createdAt = item.created_at
                            )
                        )
                        if (item.user_id != userId) {
                            db.likedSongDao().deleteLikedSong(item.song_id)
                        }
                        db.likedSongDao().insertLikedSong(item.copy(user_id = userId, sync_status = SyncStatus.SYNCED))
                        Log.i(TAG, "Synced liked song insertion: ${item.song_id}")
                    }
                    SyncStatus.PENDING_DELETE -> {
                        Supabase.client.from("liked_songs").delete {
                            filter {
                                eq("user_id", userId)
                                eq("song_id", item.song_id)
                            }
                        }
                        db.likedSongDao().deleteLikedSong(item.song_id)
                        Log.i(TAG, "Synced liked song deletion: ${item.song_id}")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to sync liked song ${item.song_id}: ${e.message}")
            }
        }
    }

    /* ====================================================================
       3. PLAYLISTS FLUSH
    ==================================================================== */

    private suspend fun flushPlaylists(userId: String) {
        val db = getDb()
        val pending = db.playlistDao().getPendingPlaylists()
        if (pending.isEmpty()) return

        Log.i(TAG, "Flushing ${pending.size} pending playlists to Supabase...")

        for (playlist in pending) {
            try {
                when (playlist.sync_status) {
                    SyncStatus.PENDING_INSERT -> {
                        val payload = PlaylistInsertRow(
                            userId = userId,
                            title = playlist.title ?: "Untitled Playlist",
                            type = playlist.type,
                            description = playlist.description,
                            imagePath = playlist.image_path,
                            lastAccessedAt = playlist.last_accessed_at,
                            createdAt = playlist.created_at
                        )
                        val inserted = Supabase.client.from("playlists")
                            .insert(payload) {
                                select()
                            }
                            .decodeSingle<Playlist>()

                        // If the server assigned a different ID, remap songs & downloads then replace local row
                        if (inserted.id != playlist.id) {
                            db.playlistDao().updatePlaylistIdForSongs(playlist.id, inserted.id)
                            db.songDownloadDao().updatePlaylistParentId(playlist.id, inserted.id)
                            db.playlistDao().deletePlaylist(playlist.id)
                        }
                        db.playlistDao().insertPlaylist(
                            playlist.copy(id = inserted.id, user_id = userId, sync_status = SyncStatus.SYNCED)
                        )
                        Log.i(TAG, "Synced playlist insert: ${playlist.title} (ID: ${inserted.id})")
                    }
                    SyncStatus.PENDING_UPDATE -> {
                        val payload = PlaylistUpdateRow(
                            title = playlist.title ?: "Untitled Playlist",
                            description = playlist.description
                        )
                        Supabase.client.from("playlists").update(payload) {
                            filter {
                                eq("id", playlist.id)
                                eq("user_id", userId)
                            }
                        }
                        db.playlistDao().updatePlaylistSyncStatus(playlist.id, SyncStatus.SYNCED)
                        Log.i(TAG, "Synced playlist update: ${playlist.id}")
                    }
                    SyncStatus.PENDING_DELETE -> {
                        Supabase.client.from("playlists").delete {
                            filter {
                                eq("id", playlist.id)
                                eq("user_id", userId)
                            }
                        }
                        db.playlistDao().deletePlaylist(playlist.id)
                        Log.i(TAG, "Synced playlist delete: ${playlist.id}")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to sync playlist ${playlist.id}: ${e.message}")
            }
        }
    }

    /* ====================================================================
       4. PLAYLIST SONGS FLUSH
    ==================================================================== */

    private suspend fun flushPlaylistSongs() {
        val db = getDb()
        val pending = db.playlistDao().getPendingPlaylistSongs()
        if (pending.isEmpty()) return

        Log.i(TAG, "Flushing ${pending.size} pending playlist songs to Supabase...")

        for (item in pending) {
            try {
                when (item.sync_status) {
                    SyncStatus.PENDING_INSERT -> {
                        val payload = PlaylistSongInsertRow(
                            playlistId = item.playlist_id,
                            songId = item.song_id,
                            songOrder = item.song_order
                        )
                        Supabase.client.from("playlist_songs").upsert(payload)
                        db.playlistDao().insertPlaylistSong(item.copy(sync_status = SyncStatus.SYNCED))
                        Log.i(TAG, "Synced playlist song insert: playlist=${item.playlist_id}, song=${item.song_id}")
                    }
                    SyncStatus.PENDING_DELETE -> {
                        Supabase.client.from("playlist_songs").delete {
                            filter {
                                eq("playlist_id", item.playlist_id)
                                eq("song_id", item.song_id)
                            }
                        }
                        db.playlistDao().removePlaylistSong(item.playlist_id, item.song_id)
                        Log.i(TAG, "Synced playlist song removal: playlist=${item.playlist_id}, song=${item.song_id}")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to sync playlist song ${item.playlist_id}/${item.song_id}: ${e.message}")
            }
        }
    }

    /* ====================================================================
       5. SAVED ALBUMS FLUSH
    ==================================================================== */

    private suspend fun flushSavedAlbums(userId: String) {
        val db = getDb()
        val pending = db.savedAlbumDao().getPendingSavedAlbums()
        if (pending.isEmpty()) return

        Log.i(TAG, "Flushing ${pending.size} pending saved albums to Supabase...")

        for (item in pending) {
            try {
                when (item.sync_status) {
                    SyncStatus.PENDING_INSERT -> {
                        val payload = SavedAlbum(
                            userId = userId,
                            albumId = item.album_id,
                            createdAt = item.created_at,
                            lastAccessedAt = item.last_accessed_at
                        )
                        Supabase.client.from("saved_albums").upsert(payload)
                        if (item.user_id != userId) {
                            db.savedAlbumDao().deleteSavedAlbum(item.album_id)
                        }
                        db.savedAlbumDao().insertSavedAlbum(item.copy(user_id = userId, sync_status = SyncStatus.SYNCED))
                        Log.i(TAG, "Synced saved album insert: ${item.album_id}")
                    }
                    SyncStatus.PENDING_DELETE -> {
                        Supabase.client.from("saved_albums").delete {
                            filter {
                                eq("user_id", userId)
                                eq("album_id", item.album_id)
                            }
                        }
                        db.savedAlbumDao().deleteSavedAlbum(item.album_id)
                        Log.i(TAG, "Synced saved album deletion: ${item.album_id}")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to sync saved album ${item.album_id}: ${e.message}")
            }
        }
    }

    /* ====================================================================
       5b. SAVED ARTISTS FLUSH
    ==================================================================== */

    private suspend fun flushSavedArtists(userId: String) {
        val db = getDb()
        val pending = db.savedArtistDao().getPendingSavedArtists()
        if (pending.isEmpty()) return

        Log.i(TAG, "Flushing ${pending.size} pending saved artists to Supabase...")

        for (item in pending) {
            try {
                when (item.sync_status) {
                    SyncStatus.PENDING_INSERT -> {
                        val payload = SavedArtist(
                            userId = userId,
                            artistId = item.artist_id,
                            createdAt = item.created_at,
                            lastAccessedAt = item.last_accessed_at
                        )
                        Supabase.client.from("saved_artists").upsert(payload)
                        if (item.user_id != userId) {
                            db.savedArtistDao().deleteSavedArtist(item.artist_id)
                        }
                        db.savedArtistDao().insertSavedArtist(item.copy(user_id = userId, sync_status = SyncStatus.SYNCED))
                        Log.i(TAG, "Synced saved artist insert: ${item.artist_id}")
                    }
                    SyncStatus.PENDING_DELETE -> {
                        Supabase.client.from("saved_artists").delete {
                            filter {
                                eq("user_id", userId)
                                eq("artist_id", item.artist_id)
                            }
                        }
                        db.savedArtistDao().deleteSavedArtist(item.artist_id)
                        Log.i(TAG, "Synced saved artist deletion: ${item.artist_id}")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to sync saved artist ${item.artist_id}: ${e.message}")
            }
        }
    }

    /* ====================================================================
       6. USER CONTEXT SETTINGS FLUSH
    ==================================================================== */

    private suspend fun flushContextSettings(userId: String) {
        val db = getDb()
        val pending = db.userContextSettingsDao().getPendingContextSettings()
        if (pending.isEmpty()) return

        // Filter out device-local settings like "downloaded:liked", "downloaded:mix:*", "home:*"
        val cloudEligible = pending.filter { setting ->
            setting.context_id.startsWith("album:") ||
            setting.context_id.startsWith("playlist:") ||
            setting.context_id.startsWith("artist:") ||
            setting.context_id.startsWith("saved_mix:")
        }

        // Mark local-only settings as SYNCED in local DB so they do not continuously appear in pending queries
        val localOnly = pending.filterNot { setting ->
            setting.context_id.startsWith("album:") ||
            setting.context_id.startsWith("playlist:") ||
            setting.context_id.startsWith("artist:") ||
            setting.context_id.startsWith("saved_mix:")
        }
        for (local in localOnly) {
            db.userContextSettingsDao().saveContextSetting(local.copy(sync_status = SyncStatus.SYNCED))
        }

        if (cloudEligible.isEmpty()) return

        Log.i(TAG, "Flushing ${cloudEligible.size} pending user context settings to Supabase...")

        for (setting in cloudEligible) {
            try {
                val payload = UserContextSetting(
                    userId = userId,
                    contextId = setting.context_id,
                    shuffleMode = setting.shuffle_mode,
                    repeatMode = setting.repeat_mode,
                    updatedAt = setting.updated_at ?: Instant.now().toString()
                )
                Supabase.client.from("user_context_settings").upsert(payload) {
                    onConflict = "user_id,context_id"
                }
                if (setting.user_id != userId) {
                    db.userContextSettingsDao().deleteContextSetting(setting.context_id)
                }
                db.userContextSettingsDao().saveContextSetting(setting.copy(user_id = userId, sync_status = SyncStatus.SYNCED))
                Log.i(TAG, "Synced user context setting: ${setting.context_id}")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to sync context setting ${setting.context_id}: ${e.message}")
            }
        }
    }

    /* ====================================================================
       7. SERVER -> LOCAL PULL (MIRRORING ONLINE DB TO ROOM)
    ==================================================================== */

    private suspend fun syncDown(userId: String) {
        val db = getDb()
        try {
            // Pull liked songs
            val remoteLikedSongs = Supabase.client.from("liked_songs")
                .select { filter { eq("user_id", userId) } }
                .decodeList<LikedSongRow>()

            val likedEntities = remoteLikedSongs.map {
                LikedSongEntity(
                    user_id = it.userId,
                    song_id = it.songId,
                    created_at = it.createdAt ?: Instant.now().toString(),
                    sync_status = SyncStatus.SYNCED
                )
            }
            db.likedSongDao().insertLikedSongs(likedEntities)

            // Pull saved albums with LWW and preservation of download status
            val remoteSavedAlbums = Supabase.client.from("saved_albums")
                .select { filter { eq("user_id", userId) } }
                .decodeList<SavedAlbum>()

            val albumEntities = remoteSavedAlbums.mapNotNull {
                val existing = db.savedAlbumDao().getSavedAlbum(it.albumId)
                if (existing?.sync_status == SyncStatus.PENDING_DELETE) return@mapNotNull null
                val isDownloaded = existing?.is_downloaded ?: (db.songDao().getSongsByAlbumId(it.albumId).any { s -> s.is_downloaded })
                val finalLastAccessed = if (existing != null && (existing.last_accessed_at > (it.lastAccessedAt ?: ""))) {
                    existing.last_accessed_at
                } else {
                    it.lastAccessedAt ?: existing?.last_accessed_at ?: Instant.now().toString()
                }
                SavedAlbumEntity(
                    user_id = it.userId,
                    album_id = it.albumId,
                    created_at = existing?.created_at ?: it.createdAt ?: Instant.now().toString(),
                    last_accessed_at = finalLastAccessed,
                    is_downloaded = isDownloaded,
                    sync_status = if (existing != null && existing.last_accessed_at > (it.lastAccessedAt ?: "")) SyncStatus.PENDING_INSERT else SyncStatus.SYNCED
                )
            }
            db.savedAlbumDao().insertSavedAlbums(albumEntities)

            // Pull saved artists with LWW
            val remoteSavedArtists = Supabase.client.from("saved_artists")
                .select { filter { eq("user_id", userId) } }
                .decodeList<SavedArtist>()

            val artistEntities = remoteSavedArtists.mapNotNull {
                val existing = db.savedArtistDao().getSavedArtist(it.artistId)
                if (existing?.sync_status == SyncStatus.PENDING_DELETE) return@mapNotNull null
                val finalLastAccessed = if (existing != null && (existing.last_accessed_at > (it.lastAccessedAt ?: ""))) {
                    existing.last_accessed_at
                } else {
                    it.lastAccessedAt ?: existing?.last_accessed_at ?: Instant.now().toString()
                }
                SavedArtistEntity(
                    user_id = it.userId,
                    artist_id = it.artistId,
                    created_at = existing?.created_at ?: it.createdAt ?: Instant.now().toString(),
                    last_accessed_at = finalLastAccessed,
                    sync_status = if (existing != null && existing.last_accessed_at > (it.lastAccessedAt ?: "")) SyncStatus.PENDING_INSERT else SyncStatus.SYNCED
                )
            }
            db.savedArtistDao().insertSavedArtists(artistEntities)

            Log.i(TAG, "Pulled ${remoteLikedSongs.size} liked songs, ${remoteSavedAlbums.size} saved albums, ${remoteSavedArtists.size} saved artists into Room")
        } catch (e: Exception) {
            Log.w(TAG, "Non-critical error during syncDown: ${e.message}")
        }
    }
}
