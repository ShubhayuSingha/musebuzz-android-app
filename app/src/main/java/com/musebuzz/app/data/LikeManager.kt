package com.musebuzz.app.data

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import android.widget.Toast
import com.musebuzz.app.data.local.DownloadManager
import com.musebuzz.app.data.local.LocalStorageManager
import com.musebuzz.app.data.local.MuseBuzzDatabase
import com.musebuzz.app.data.local.NetworkMonitor
import com.musebuzz.app.data.local.SyncManager
import com.musebuzz.app.player.AudioPlayerManager
import io.github.jan.supabase.auth.auth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
        val effectiveContext = context?.applicationContext ?: savedAppContext ?: return
        scope.launch(Dispatchers.IO) {
            // 1. Immediately hydrate from Room (Single Source of Truth)
            try {
                val db = MuseBuzzDatabase.getInstance(effectiveContext)
                val localLikedIds = db.likedSongDao().getAllLikedSongIds().first().toSet()
                _likedSongIds.value = localLikedIds
                Log.i(TAG, "Loaded ${localLikedIds.size} likes from local Room database")
            } catch (e: Exception) {
                Log.w(TAG, "Failed reading local liked songs: ${e.message}")
            }

            // 2. Synchronize via SyncManager's single lock (flushes pending toggles before pulling remote)
            if (NetworkMonitor.isCurrentlyOnline() && Supabase.client.auth.currentUserOrNull() != null) {
                try {
                    val authoritativeIds = SyncManager.syncAndGetLikedSongIds(effectiveContext)
                    _likedSongIds.value = authoritativeIds
                    Log.i(TAG, "Synchronized ${authoritativeIds.size} likes via SyncManager (Room SSOT)")
                } catch (e: Exception) {
                    Log.w(TAG, "Failed synchronizing liked songs via SyncManager: ${e.message}")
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

            // 2. Persist to Room Outbox & sync under SyncManager's single mutex (prevents race with syncDown)
            try {
                SyncManager.saveAndSyncLikeToggle(
                    context = context,
                    songId = songId,
                    isNowLiked = !isCurrentlyLiked,
                    fallbackUserId = effectiveUserId
                )
            } catch (e: Exception) {
                Log.e(TAG, "Failed saving/syncing like toggle for $songId: ${e.message}", e)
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
