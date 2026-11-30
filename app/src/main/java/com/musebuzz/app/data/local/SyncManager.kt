package com.musebuzz.app.data.local

import android.content.Context
import android.util.Log
import com.musebuzz.app.data.Supabase
import com.musebuzz.app.data.local.entities.LikedSongEntity
import com.musebuzz.app.data.local.entities.ListeningHistoryEntity
import com.musebuzz.app.data.local.entities.PlaybackStateEntity
import com.musebuzz.app.data.local.entities.PlaylistSongEntity
import com.musebuzz.app.data.local.entities.SavedAlbumEntity
import com.musebuzz.app.data.local.entities.SavedArtistEntity
import com.musebuzz.app.data.local.entities.UserContextSettingEntity
import com.musebuzz.app.data.models.LikedSongRow
import com.musebuzz.app.data.models.ListeningHistoryRow
import com.musebuzz.app.data.models.PlaybackStateRow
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.time.Instant

sealed interface ReconcilePlaybackDecision {
    data class UseLocal(val entity: PlaybackStateEntity?) : ReconcilePlaybackDecision
    data class UseRemote(val remoteRow: PlaybackStateRow, val previousLocal: PlaybackStateEntity?) : ReconcilePlaybackDecision
}

object SyncManager {

    private const val TAG = "SyncManager"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    @Volatile
    private var database: MuseBuzzDatabase? = null
    @Volatile
    private var appContext: Context? = null

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    fun init(context: Context) {
        val app = context.applicationContext
        if (appContext == null) {
            appContext = app
        }
        if (database == null) {
            database = MuseBuzzDatabase.getInstance(app)
        }
    }

    private fun getDb(): MuseBuzzDatabase {
        return database ?: appContext?.let { MuseBuzzDatabase.getInstance(it).also { db -> database = db } }
            ?: throw IllegalStateException("SyncManager must be initialized before use")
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

    private fun isBefore(candidateIso: String, baselineIso: String): Boolean {
        return try {
            Instant.parse(candidateIso).isBefore(Instant.parse(baselineIso))
        } catch (_: Exception) {
            candidateIso < baselineIso
        }
    }

    private suspend fun promoteOutboxIfPossible(userId: String?) {
        val ctx = appContext ?: return
        val db = getDb()
        PlaybackOutboxStore.promoteToRoom(ctx, db, userId)
    }

    suspend fun flushAll(includeRemotePull: Boolean = true): Boolean = withContext(Dispatchers.IO) {
        val userId = currentUserId()

        syncMutex.withLock {
            // Step 0: Always promote crash-safe WAL into Room first so Room is the single source of truth
            promoteOutboxIfPossible(userId)

            if (!NetworkMonitor.isCurrentlyOnline()) {
                Log.d(TAG, "Offline. WAL promoted to Room; skipping remote sync.")
                return@withContext false
            }

            if (userId == null) {
                Log.d(TAG, "No authenticated user. Skipping remote sync.")
                return@withContext false
            }

            _isSyncing.value = true
            var criticalSyncSuccess = true
            try {
                Log.i(TAG, "Starting synchronized outbox flush for user $userId (includeRemotePull=$includeRemotePull)...")

                if (!flushListeningHistory(userId)) criticalSyncSuccess = false
                if (!flushPlaybackState(userId)) criticalSyncSuccess = false
                flushLikedSongs(userId)
                flushPlaylists(userId)
                flushPlaylistSongs()
                flushSavedAlbums(userId)
                flushSavedArtists(userId)
                flushContextSettings(userId)

                if (includeRemotePull) {
                    syncDown(userId)
                    DownloadManager.resumeWifiDownloadsIfConnected()
                    DownloadManager.syncDownloadedCollections()
                }

                Log.i(TAG, "Completed synchronized flush (criticalSuccess=$criticalSyncSuccess).")
                criticalSyncSuccess
            } catch (e: Exception) {
                Log.e(TAG, "Error during two-way sync: ${e.message}", e)
                false
            } finally {
                _isSyncing.value = false
            }
        }
    }

    /**
     * Single serialized entry point for AudioPlayerManager to persist playback state + context settings
     * into Room (SSOT) and push to Supabase without racing against SyncManager or PlaybackSyncWorker.
     */
    suspend fun saveAndSyncPlaybackState(
        context: Context,
        activeSongId: String,
        isPlaying: Boolean,
        progressMs: Int,
        queueStateElement: JsonElement,
        updatedAtIso: String,
        contextCanonicalId: String?,
        isShuffled: Boolean,
        repeatStr: String
    ) = withContext(Dispatchers.IO) {
        init(context)
        val db = getDb()
        val app = context.applicationContext

        syncMutex.withLock {
            val currentUser = Supabase.client.auth.currentUserOrNull()
            promoteOutboxIfPossible(currentUser?.id)

            val localUserId = currentUser?.id
                ?: Supabase.client.auth.currentSessionOrNull()?.user?.id
                ?: LocalStorageManager.getActiveLocalUserId(app)
                ?: "local_user"

            val queueJsonStr = queueStateElement.toString()

            try {
                db.playbackStateDao().savePlaybackState(
                    PlaybackStateEntity(
                        user_id = localUserId,
                        active_song_id = activeSongId,
                        is_playing = isPlaying,
                        progress_ms = progressMs,
                        queue_state = queueJsonStr,
                        updated_at = updatedAtIso,
                        sync_status = SyncStatus.PENDING_UPDATE
                    )
                )
                db.playbackStateDao().deleteOtherUsersPlaybackState(localUserId)
                PlaybackOutboxStore.clearPendingPlaybackIfNotNewerThan(app, updatedAtIso)
            } catch (e: Exception) {
                Log.w(TAG, "Failed saving playback state to local Room: ${e.message}")
            }

            if (contextCanonicalId != null) {
                try {
                    db.userContextSettingsDao().saveContextSetting(
                        UserContextSettingEntity(
                            user_id = localUserId,
                            context_id = contextCanonicalId,
                            shuffle_mode = isShuffled,
                            repeat_mode = repeatStr,
                            updated_at = updatedAtIso,
                            sync_status = SyncStatus.PENDING_UPDATE
                        )
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "Failed saving context setting to local Room: ${e.message}")
                }
            }

            if (NetworkMonitor.isCurrentlyOnline() && currentUser != null) {
                try {
                    val payload = PlaybackStateRow(
                        userId = currentUser.id,
                        activeSongId = activeSongId,
                        isPlaying = isPlaying,
                        progressMs = progressMs,
                        queueState = queueStateElement,
                        updatedAt = updatedAtIso
                    )
                    Supabase.client.from("playback_state").upsert(payload) {
                        onConflict = "user_id"
                    }
                    db.playbackStateDao().markPlaybackStateSynced(currentUser.id, updatedAtIso)
                    Log.i(TAG, "SUCCESS: synced playback_state to Supabase for song $activeSongId (progressMs=$progressMs)")
                } catch (e: Exception) {
                    Log.w(TAG, "Failed syncing playback_state to Supabase; queued for Worker retry: ${e.message}")
                    PlaybackSyncWorker.enqueue(app)
                }

                if (contextCanonicalId != null) {
                    try {
                        val contextSetting = UserContextSetting(
                            userId = currentUser.id,
                            contextId = contextCanonicalId,
                            shuffleMode = isShuffled,
                            repeatMode = repeatStr,
                            updatedAt = updatedAtIso
                        )
                        Supabase.client.from("user_context_settings").upsert(contextSetting) {
                            onConflict = "user_id,context_id"
                        }
                        db.userContextSettingsDao().saveContextSetting(
                            UserContextSettingEntity(
                                user_id = currentUser.id,
                                context_id = contextCanonicalId,
                                shuffle_mode = isShuffled,
                                repeat_mode = repeatStr,
                                updated_at = updatedAtIso,
                                sync_status = SyncStatus.SYNCED
                            )
                        )
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed syncing user_context_settings; kept PENDING_UPDATE in Room: ${e.message}")
                    }
                }
            } else {
                Log.i(TAG, "Offline or unauthenticated: playback_state kept as PENDING_UPDATE in Room")
            }
        }
    }

    /**
     * Single serialized entry point for AudioPlayerManager.restoreSession():
     * 1. Promotes any WAL entries into Room.
     * 2. Compares Room vs Supabase with deterministic LWW.
     * 3. If local is PENDING_UPDATE and newer, pushes local to Supabase immediately so local wins everywhere.
     */
    suspend fun reconcilePlaybackForRestore(context: Context): ReconcilePlaybackDecision = withContext(Dispatchers.IO) {
        init(context)
        val db = getDb()

        syncMutex.withLock {
            val currentUser = Supabase.client.auth.currentUserOrNull()
            promoteOutboxIfPossible(currentUser?.id)

            var localEntity = db.playbackStateDao().getPlaybackState()
            if (currentUser != null && localEntity != null &&
                localEntity.user_id != currentUser.id && localEntity.user_id != "local_user"
            ) {
                Log.w(TAG, "Discarding stale foreign playback_state in Room (rowUser=${localEntity.user_id}, active=${currentUser.id})")
                db.playbackStateDao().clearAllPlaybackState()
                localEntity = null
            }

            if (!NetworkMonitor.isCurrentlyOnline() || currentUser == null) {
                return@withContext ReconcilePlaybackDecision.UseLocal(localEntity)
            }

            try {
                val remoteRow = Supabase.client.from("playback_state")
                    .select {
                        filter { eq("user_id", currentUser.id) }
                    }
                    .decodeSingleOrNull<PlaybackStateRow>()

                val localUpdatedAt = localEntity?.updated_at ?: ""
                val remoteUpdatedAt = remoteRow?.updatedAt ?: ""

                val localPendingAndWins = localEntity != null &&
                    localEntity.sync_status != SyncStatus.SYNCED &&
                    (remoteRow == null || remoteUpdatedAt.isBlank() || !isBefore(localUpdatedAt, remoteUpdatedAt))

                if (localPendingAndWins) {
                    val queueEl = localEntity.queue_state?.takeIf { it.isNotBlank() }?.let { raw ->
                        runCatching { json.parseToJsonElement(raw) }.getOrNull()
                    }
                    val payload = PlaybackStateRow(
                        userId = currentUser.id,
                        activeSongId = localEntity.active_song_id,
                        isPlaying = localEntity.is_playing,
                        progressMs = localEntity.progress_ms,
                        queueState = queueEl,
                        updatedAt = localEntity.updated_at
                    )
                    Supabase.client.from("playback_state").upsert(payload) {
                        onConflict = "user_id"
                    }
                    val syncedLocal = localEntity.copy(user_id = currentUser.id, sync_status = SyncStatus.SYNCED)
                    db.playbackStateDao().savePlaybackState(syncedLocal)
                    db.playbackStateDao().deleteOtherUsersPlaybackState(currentUser.id)
                    Log.i(TAG, "reconcilePlaybackForRestore: Local PENDING_UPDATE won LWW and was pushed to Supabase")
                    return@withContext ReconcilePlaybackDecision.UseLocal(syncedLocal)
                }

                val remoteIsNewer = remoteRow != null &&
                    remoteRow.activeSongId != null &&
                    (localEntity == null || localUpdatedAt.isBlank() ||
                        (remoteUpdatedAt.isNotBlank() && isBefore(localUpdatedAt, remoteUpdatedAt)))

                if (remoteIsNewer && remoteRow != null) {
                    return@withContext ReconcilePlaybackDecision.UseRemote(remoteRow, localEntity)
                }

                return@withContext ReconcilePlaybackDecision.UseLocal(localEntity)
            } catch (e: Exception) {
                Log.w(TAG, "reconcilePlaybackForRestore remote check failed; falling back to Room: ${e.message}")
                return@withContext ReconcilePlaybackDecision.UseLocal(localEntity)
            }
        }
    }

    /**
     * Single serialized entry point for logging a listening history event during active playback.
     */
    suspend fun recordAndSyncListeningHistory(
        context: Context,
        entry: ListeningHistoryEntity
    ) = withContext(Dispatchers.IO) {
        init(context)
        val db = getDb()
        syncMutex.withLock {
            val currentUser = Supabase.client.auth.currentUserOrNull()
            val effectiveUserId = currentUser?.id ?: entry.user_id
            val normalizedEntry = entry.copy(user_id = effectiveUserId, sync_status = SyncStatus.PENDING_INSERT)

            try {
                db.listeningHistoryDao().insertHistory(normalizedEntry)
                PlaybackOutboxStore.removePendingHistory(context, normalizedEntry.id)
            } catch (e: Exception) {
                Log.e(TAG, "Failed caching listening history to Room: ${e.message}")
            }

            if (NetworkMonitor.isCurrentlyOnline() && currentUser != null) {
                try {
                    val payload = ListeningHistoryRow(
                        id = normalizedEntry.id,
                        userId = currentUser.id,
                        songId = normalizedEntry.song_id,
                        contextType = normalizedEntry.context_type,
                        playedAt = normalizedEntry.played_at,
                        durationListened = normalizedEntry.duration_listened,
                        skipped = normalizedEntry.skipped,
                        completed = normalizedEntry.completed
                    )
                    Supabase.client.from("listening_history").upsert(payload) {
                        onConflict = "id"
                    }
                    db.listeningHistoryDao().markHistorySynced(normalizedEntry.id)
                    Log.i(TAG, "SUCCESS: Logged history for song ${normalizedEntry.song_id}: duration=${normalizedEntry.duration_listened}s")
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to upsert listening history (kept PENDING_INSERT in Room): ${e.message}")
                    PlaybackSyncWorker.enqueue(context)
                }
            }
        }
    }

    /**
     * Single serialized entry point for LikeManager.toggleLike() so likes never race against syncDown().
     */
    suspend fun saveAndSyncLikeToggle(
        context: Context,
        songId: String,
        isNowLiked: Boolean,
        fallbackUserId: String
    ) = withContext(Dispatchers.IO) {
        init(context)
        val db = getDb()
        syncMutex.withLock {
            val currentUser = Supabase.client.auth.currentUserOrNull()
            val effectiveUserId = currentUser?.id ?: fallbackUserId
            val targetStatus = if (isNowLiked) SyncStatus.PENDING_INSERT else SyncStatus.PENDING_DELETE

            try {
                db.likedSongDao().insertLikedSong(
                    LikedSongEntity(
                        user_id = effectiveUserId,
                        song_id = songId,
                        created_at = Instant.now().toString(),
                        sync_status = targetStatus
                    )
                )
            } catch (e: Exception) {
                Log.e(TAG, "Failed persisting like toggle to Room: ${e.message}", e)
            }

            if (NetworkMonitor.isCurrentlyOnline() && currentUser != null) {
                flushLikedSongs(currentUser.id)
            }
        }
    }

    /**
     * Single serialized refresh for LikeManager: flushes pending outbox + pulls remote (respecting PENDING_*)
     * and returns the authoritative Room set.
     */
    suspend fun syncAndGetLikedSongIds(context: Context): Set<String> = withContext(Dispatchers.IO) {
        init(context)
        val db = getDb()
        syncMutex.withLock {
            val userId = currentUserId()
            if (NetworkMonitor.isCurrentlyOnline() && userId != null) {
                flushLikedSongs(userId)
                pullLikedSongs(userId, db)
            }
            db.likedSongDao().getAllLikedSongIds().first().toSet()
        }
    }

    /* ====================================================================
       1. LISTENING HISTORY FLUSH
    ==================================================================== */

    private suspend fun flushListeningHistory(userId: String): Boolean {
        val db = getDb()
        val pending = db.listeningHistoryDao().getPendingHistory()
        if (pending.isEmpty()) return true

        Log.i(TAG, "Flushing ${pending.size} pending listening history records to Supabase...")
        var allSucceeded = true

        for (item in pending) {
            if (item.user_id.isNotBlank() && item.user_id != "local_user" && item.user_id != userId) {
                Log.w(TAG, "Removing foreign listening_history row ${item.id} (rowUser=${item.user_id}, active=$userId)")
                db.listeningHistoryDao().deleteHistory(item.id)
                continue
            }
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
                Supabase.client.from("listening_history").upsert(payload) {
                    onConflict = "id"
                }
                db.listeningHistoryDao().markHistorySynced(item.id)
                Log.i(TAG, "Synced listening history item: ${item.id} for song: ${item.song_id}")
            } catch (e: Exception) {
                allSucceeded = false
                Log.e(TAG, "Failed to flush listening history item ${item.id}: ${e.message}")
            }
        }
        return allSucceeded
    }

    /* ====================================================================
       1b. PLAYBACK STATE FLUSH (WITH LWW GUARD)
    ==================================================================== */

    private suspend fun flushPlaybackState(userId: String): Boolean {
        val db = getDb()
        val local = db.playbackStateDao().getPendingPlaybackState() ?: return true

        if (local.user_id.isNotBlank() && local.user_id != "local_user" && local.user_id != userId) {
            Log.w(TAG, "Discarding foreign pending playback_state (rowUser=${local.user_id}, active=$userId)")
            db.playbackStateDao().clearAllPlaybackState()
            return true
        }

        return try {
            val remote = Supabase.client.from("playback_state")
                .select {
                    filter { eq("user_id", userId) }
                }
                .decodeSingleOrNull<PlaybackStateRow>()

            val remoteUpdatedAt = remote?.updatedAt ?: ""
            val localWins = remote == null ||
                remoteUpdatedAt.isBlank() ||
                !isBefore(local.updated_at, remoteUpdatedAt)

            if (localWins) {
                val queueEl = local.queue_state?.takeIf { it.isNotBlank() }?.let { raw ->
                    runCatching { json.parseToJsonElement(raw) }.getOrNull()
                }
                val payload = PlaybackStateRow(
                    userId = userId,
                    activeSongId = local.active_song_id,
                    isPlaying = local.is_playing,
                    progressMs = local.progress_ms,
                    queueState = queueEl,
                    updatedAt = local.updated_at
                )
                Supabase.client.from("playback_state").upsert(payload) {
                    onConflict = "user_id"
                }
                db.playbackStateDao().savePlaybackState(
                    local.copy(user_id = userId, sync_status = SyncStatus.SYNCED)
                )
                db.playbackStateDao().deleteOtherUsersPlaybackState(userId)
                Log.i(TAG, "flushPlaybackState: Uploaded newer local playback_state (updatedAt=${local.updated_at})")
            } else {
                // Remote is strictly newer (e.g., user played on web after swiping phone app away).
                val remoteQueueStr = remote.queueState?.toString()
                db.playbackStateDao().savePlaybackState(
                    PlaybackStateEntity(
                        user_id = userId,
                        active_song_id = remote.activeSongId,
                        is_playing = remote.isPlaying,
                        progress_ms = remote.progressMs,
                        queue_state = remoteQueueStr,
                        updated_at = remoteUpdatedAt,
                        sync_status = SyncStatus.SYNCED
                    )
                )
                db.playbackStateDao().deleteOtherUsersPlaybackState(userId)
                Log.i(TAG, "flushPlaybackState: Remote playback_state ($remoteUpdatedAt) is newer than local (${local.updated_at}); updated Room without overwriting remote")
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to flush playback_state: ${e.message}", e)
            false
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

        val cloudEligible = pending.filter { setting ->
            setting.context_id.startsWith("album:") ||
            setting.context_id.startsWith("playlist:") ||
            setting.context_id.startsWith("artist:") ||
            setting.context_id.startsWith("saved_mix:")
        }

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

    private suspend fun pullLikedSongs(userId: String, db: MuseBuzzDatabase): Int {
        val remoteLikedSongs = Supabase.client.from("liked_songs")
            .select { filter { eq("user_id", userId) } }
            .decodeList<LikedSongRow>()

        val pendingIds = db.likedSongDao().getPendingLikedSongs().map { it.song_id }.toSet()
        val remoteIds = remoteLikedSongs.map { it.songId }

        if (remoteIds.isEmpty()) {
            db.likedSongDao().deleteAllSyncedLikes()
        } else {
            db.likedSongDao().deleteSyncedLikesNotIn(remoteIds)
        }

        val likedEntities = remoteLikedSongs.mapNotNull {
            if (pendingIds.contains(it.songId)) return@mapNotNull null
            LikedSongEntity(
                user_id = it.userId,
                song_id = it.songId,
                created_at = it.createdAt ?: Instant.now().toString(),
                sync_status = SyncStatus.SYNCED
            )
        }
        if (likedEntities.isNotEmpty()) {
            db.likedSongDao().insertLikedSongs(likedEntities)
        }
        return remoteLikedSongs.size
    }

    private suspend fun syncDown(userId: String) {
        val db = getDb()
        try {
            val likedCount = pullLikedSongs(userId, db)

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

            Log.i(TAG, "Pulled $likedCount liked songs, ${remoteSavedAlbums.size} saved albums, ${remoteSavedArtists.size} saved artists into Room")
        } catch (e: Exception) {
            Log.w(TAG, "Non-critical error during syncDown: ${e.message}")
        }
    }
}
