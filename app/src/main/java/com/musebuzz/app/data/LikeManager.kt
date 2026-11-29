package com.musebuzz.app.data

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import android.widget.Toast
import com.musebuzz.app.data.local.DownloadManager
import com.musebuzz.app.data.local.LocalStorageManager
import com.musebuzz.app.data.local.MuseBuzzDatabase
import com.musebuzz.app.data.local.NetworkMonitor
import com.musebuzz.app.data.local.SyncStatus
import com.musebuzz.app.data.local.entities.LikedSongEntity
import com.musebuzz.app.data.models.LikedSongRow
import com.musebuzz.app.player.AudioPlayerManager
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant

object LikeManager {

    private const val TAG = "LikeManager"
    private val _likedSongIds = MutableStateFlow<Set<String>>(emptySet())
    val likedSongIds: StateFlow<Set<String>> = _likedSongIds

    @SuppressLint("StaticFieldLeak")
    private var savedAppContext: Context? = null
    private val scope = CoroutineScope(Dispatchers.Main + Job())

    fun fetchLikedSongs(context: Context? = null) {
        if (context != null) {
            savedAppContext = context.applicationContext
        }
        val effectiveContext = context?.applicationContext ?: savedAppContext
        scope.launch(Dispatchers.IO) {
            // 1. First, load existing local likes from Room immediately (Offline-first, unconditional)
            if (effectiveContext != null) {
                try {
                    val db = MuseBuzzDatabase.getInstance(effectiveContext)
                    val localLikedIds = db.likedSongDao().getAllLikedSongIds().first().toSet()
                    if (localLikedIds.isNotEmpty()) {
                        _likedSongIds.value = localLikedIds
                        Log.i(TAG, "Loaded ${localLikedIds.size} likes from local Room database unconditionally")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed reading local liked songs: ${e.message}")
                }
            }

            val user = Supabase.client.auth.currentUserOrNull() ?: return@launch

            // 2. If online, fetch authoritative remote likes from Supabase and sync to Room
            if (NetworkMonitor.isCurrentlyOnline()) {
                try {
                    val rows = Supabase.client.from("liked_songs")
                        .select {
                            filter {
                                eq("user_id", user.id)
                            }
                        }
                        .decodeList<LikedSongRow>()

                    val remoteIds = rows.map { it.songId }.toSet()
                    _likedSongIds.value = remoteIds

                    // Mirror to Room
                    if (effectiveContext != null) {
                        val db = MuseBuzzDatabase.getInstance(effectiveContext)
                        val entities = rows.map {
                            LikedSongEntity(
                                user_id = user.id,
                                song_id = it.songId,
                                created_at = it.createdAt ?: Instant.now().toString(),
                                sync_status = SyncStatus.SYNCED
                            )
                        }
                        db.likedSongDao().insertLikedSongs(entities)
                    }
                    Log.i(TAG, "Synced ${remoteIds.size} likes from Supabase to local Room")
                } catch (e: Exception) {
                    Log.w(TAG, "Failed fetching remote liked songs from Supabase: ${e.message}")
                }
            }
        }
    }

    fun toggleLike(songId: String, context: Context) {
        scope.launch(Dispatchers.IO) {
            val user = Supabase.client.auth.currentUserOrNull()
            val effectiveUserId = user?.id
                ?: LocalStorageManager.getActiveLocalUserId(context)
                ?: "local_user"
            val db = MuseBuzzDatabase.getInstance(context)
            val currentLiked = _likedSongIds.value
            val isCurrentlyLiked = currentLiked.contains(songId)

            // 1. Optimistic UI Update
            val updatedSet = if (isCurrentlyLiked) {
                currentLiked - songId
            } else {
                currentLiked + songId
            }
            _likedSongIds.value = updatedSet

            withContext(Dispatchers.Main) {
                AudioPlayerManager.syncLikedSongs(
                    songId = songId,
                    action = if (isCurrentlyLiked) "remove" else "add"
                )
                Toast.makeText(
                    context,
                    if (isCurrentlyLiked) "Removed from Liked Songs" else "Added to Liked Songs",
                    Toast.LENGTH_SHORT
                ).show()
            }

            // 2. Persist to Room Outbox immediately
            try {
                if (isCurrentlyLiked) {
                    // Mark as PENDING_DELETE in Room
                    db.likedSongDao().insertLikedSong(
                        LikedSongEntity(
                            user_id = effectiveUserId,
                            song_id = songId,
                            created_at = Instant.now().toString(),
                            sync_status = SyncStatus.PENDING_DELETE
                        )
                    )
                } else {
                    // Mark as PENDING_INSERT in Room
                    db.likedSongDao().insertLikedSong(
                        LikedSongEntity(
                            user_id = effectiveUserId,
                            song_id = songId,
                            created_at = Instant.now().toString(),
                            sync_status = SyncStatus.PENDING_INSERT
                        )
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to persist like change to Room: ${e.message}", e)
            }

            // 3. If online and authenticated, immediately sync to Supabase and mark SYNCED
            if (NetworkMonitor.isCurrentlyOnline() && user != null) {
                try {
                    if (isCurrentlyLiked) {
                        Supabase.client.from("liked_songs")
                            .delete {
                                filter {
                                    eq("user_id", user.id)
                                    eq("song_id", songId)
                                }
                            }
                        db.likedSongDao().deleteLikedSong(songId)
                    } else {
                        Supabase.client.from("liked_songs")
                            .insert(
                                LikedSongRow(
                                    userId = user.id,
                                    songId = songId
                                )
                            )
                        db.likedSongDao().insertLikedSong(
                            LikedSongEntity(
                                user_id = user.id,
                                song_id = songId,
                                created_at = Instant.now().toString(),
                                sync_status = SyncStatus.SYNCED
                            )
                        )
                    }
                    Log.i(TAG, "Immediate sync to Supabase succeeded for song $songId (liked=${!isCurrentlyLiked})")
                } catch (e: Exception) {
                    Log.w(TAG, "Network error updating Supabase for song $songId; kept in Room outbox for later sync: ${e.message}")
                }
            } else {
                Log.i(TAG, "Device is offline or session restoring. Like operation for song $songId queued in Room outbox.")
            }

            // 4. Auto-download or remove if Liked Songs collection is downloaded
            if (DownloadManager.isParentDownloaded("liked", "liked") || DownloadManager.isParentDownloaded("liked", effectiveUserId)) {
                if (isCurrentlyLiked) {
                    DownloadManager.removeSongDownload(songId, "liked", "liked")
                    if (effectiveUserId.isNotBlank()) {
                        DownloadManager.removeSongDownload(songId, "liked", effectiveUserId)
                    }
                } else {
                    DownloadManager.downloadSongById(songId, "liked", "liked")
                }
            }
        }
    }
}
