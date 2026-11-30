package com.musebuzz.app.data.local

import android.content.Context
import android.util.Log
import com.musebuzz.app.data.Supabase
import com.musebuzz.app.data.local.entities.AlbumEntity
import com.musebuzz.app.data.local.entities.ArtistEntity
import com.musebuzz.app.data.local.entities.DownloadQueueEntity
import com.musebuzz.app.data.local.entities.PlaylistEntity
import com.musebuzz.app.data.local.entities.DownloadedCollectionEntity
import com.musebuzz.app.data.local.entities.PlaylistSongEntity
import com.musebuzz.app.data.local.entities.SavedAlbumEntity
import com.musebuzz.app.data.local.entities.SongDownloadEntity
import com.musebuzz.app.data.local.entities.SongEntity
import com.musebuzz.app.data.local.entities.UserContextSettingEntity
import com.musebuzz.app.data.models.Album
import com.musebuzz.app.data.models.Artist
import com.musebuzz.app.data.models.Playlist
import com.musebuzz.app.data.models.Song
import com.musebuzz.app.data.models.SongNested
import com.musebuzz.app.player.AudioPlayerManager
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.storage.storage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

sealed interface DownloadStatus {
    object Idle : DownloadStatus
    object Queued : DownloadStatus
    object WaitingForWifi : DownloadStatus
    data class Syncing(val message: String = "Syncing...", val progress: Float = 0f) : DownloadStatus
    data class Progress(val progress: Float, val bytesDownloaded: Long, val totalBytes: Long) : DownloadStatus
    data class Paused(val completed: Int, val total: Int) : DownloadStatus
    data class SyncNeeded(val missingCount: Int, val totalCount: Int) : DownloadStatus
    object Completed : DownloadStatus
    data class Failed(val reason: String) : DownloadStatus
}

enum class CollectionDownloadState {
    DEFAULT,      // Not downloaded -> ↓ Download
    DOWNLOADING,  // In progress -> Downloading... / Syncing (X/Y)
    PAUSED,       // Paused -> Resume Download
    DOWNLOADED,   // All songs downloaded -> ✓ Downloaded
    SYNC_NEEDED   // Collection has new songs not yet downloaded -> ↻ Sync (+X)
}

@kotlinx.serialization.Serializable
private data class SongLyricsFetchDto(
    @kotlinx.serialization.SerialName("lyrics_snippet") val lyricsSnippet: String? = null
)

data class ActiveCollectionProgress(
    val parentType: String,
    val parentId: String,
    val title: String,
    val imageUrl: String?,
    val status: String, // "DOWNLOADING", "PAUSED"
    val completedSongs: Int,
    val totalSongs: Int
)

object DownloadManager {

    private const val TAG = "DownloadManager"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var downloadJobsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var database: MuseBuzzDatabase? = null
    private var appContext: Context? = null

    private val _downloadStates = MutableStateFlow<Map<String, DownloadStatus>>(emptyMap())
    val downloadStates: StateFlow<Map<String, DownloadStatus>> = _downloadStates.asStateFlow()

    private val _downloadedSongIds = MutableStateFlow<Set<String>>(emptySet())
    val downloadedSongIds: StateFlow<Set<String>> = _downloadedSongIds.asStateFlow()

    private val _downloadedParents = MutableStateFlow<Set<String>>(emptySet())
    val downloadedParents: StateFlow<Set<String>> = _downloadedParents.asStateFlow()

    private val _activeCollections = MutableStateFlow<List<ActiveCollectionProgress>>(emptyList())
    val activeCollections: StateFlow<List<ActiveCollectionProgress>> = _activeCollections.asStateFlow()

    private val _parentStatuses = MutableStateFlow<Map<String, String>>(emptyMap())
    val parentStatuses: StateFlow<Map<String, String>> = _parentStatuses.asStateFlow()

    private val downloadMutex = Mutex()
    private val _activeSyncJobs = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Job>()
    @Volatile
    private var isInitialized = false

    fun init(context: Context) {
        if (isInitialized) return
        synchronized(this) {
            if (isInitialized) return
            isInitialized = true
        }
        appContext = context.applicationContext
        val db = MuseBuzzDatabase.getInstance(context)
        database = db

        // Continuously observe downloaded songs from Room and self-heal missing/corrupted files
        scope.launch {
            db.songDao().getDownloadedSongs().collect { songs ->
                val validIds = mutableSetOf<String>()
                val missingIds = mutableListOf<String>()
                for (s in songs) {
                    if (LocalStorageManager.isAudioDownloaded(s.id)) {
                        validIds.add(s.id)
                    } else {
                        missingIds.add(s.id)
                    }
                }
                _downloadedSongIds.value = validIds

                if (missingIds.isNotEmpty()) {
                    withContext(Dispatchers.IO) {
                        for (mid in missingIds) {
                            Log.w(TAG, "Self-healing missing audio file for song $mid: resetting is_downloaded to 0")
                            db.songDao().markSongUnDownloaded(mid)
                            db.songDownloadDao().removeAllReferencesForSong(mid)
                        }
                    }
                }
            }
        }

        // Initialize downloaded parent collections
        scope.launch {
            refreshDownloadedParents()
        }

        // Observe downloaded collections changes to keep active collections real-time
        scope.launch {
            db.downloadedCollectionDao().getAllCollectionsFlow().collect { cols ->
                val statusMap = mutableMapOf<String, String>()
                for (col in cols) {
                    statusMap["${col.parent_type}:${col.parent_id}"] = col.status
                    if (col.parent_type == "liked") {
                        statusMap["liked"] = col.status
                        statusMap["liked:liked"] = col.status
                    }
                }
                _parentStatuses.value = statusMap
                refreshActiveCollectionsInternal(db)
            }
        }

        // Re-refresh when authentication status changes (e.g. cold start restoration or login)
        scope.launch {
            try {
                Supabase.client.auth.sessionStatus.collect { status ->
                    if (status is io.github.jan.supabase.auth.status.SessionStatus.Authenticated) {
                        refreshDownloadedParents()
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to observe auth sessionStatus: ${e.message}")
            }
        }

        // Hydrate download states continuously from persistent download_queue
        scope.launch {
            db.downloadQueueDao().getAllQueueFlow().collect { queueItems ->
                val newStates = mutableMapOf<String, DownloadStatus>()
                for (item in queueItems) {
                    when (item.status) {
                        "QUEUED" -> newStates[item.song_id] = DownloadStatus.Queued
                        "DOWNLOADING" -> newStates[item.song_id] = DownloadStatus.Progress(
                            if (item.total_bytes > 0) item.bytes_downloaded.toFloat() / item.total_bytes else 0f,
                            item.bytes_downloaded,
                            item.total_bytes
                        )
                        "COMPLETED" -> newStates[item.song_id] = DownloadStatus.Completed
                        "FAILED" -> newStates[item.song_id] = DownloadStatus.Failed(item.error_message ?: "Error")
                    }
                }
                if (newStates.isNotEmpty()) {
                    _downloadStates.value = _downloadStates.value + newStates
                }
            }
        }

        // Restore in-progress or paused downloads on startup without forcing them to paused
        scope.launch {
            val cols = db.downloadedCollectionDao().getAllCollections()
            val statusMap = mutableMapOf<String, String>()
            var hasActiveDownloads = false
            for (col in cols) {
                statusMap["${col.parent_type}:${col.parent_id}"] = col.status
                if (col.parent_type == "liked") {
                    statusMap["liked"] = col.status
                    statusMap["liked:liked"] = col.status
                }
                val remaining = db.downloadQueueDao().getRemainingCountForParent(col.parent_type, col.parent_id)
                if (remaining == 0) {
                    if (col.status != "COMPLETED") {
                        db.downloadedCollectionDao().updateStatus(col.parent_type, col.parent_id, "COMPLETED")
                    }
                    _downloadStates.value = _downloadStates.value + (col.parent_id to DownloadStatus.Completed) +
                        (if (col.parent_type == "liked") mapOf("liked" to DownloadStatus.Completed) else emptyMap())
                } else {
                    val total = if (col.total_songs > 0) col.total_songs else (remaining + 1)
                    val completed = (total - remaining).coerceAtLeast(0)
                    if (col.status == "DOWNLOADING") {
                        hasActiveDownloads = true
                        val ratio = if (total > 0) completed.toFloat() / total else 0f
                        val syncStatus = DownloadStatus.Syncing("Syncing ($completed/$total)...", ratio)
                        _downloadStates.value = _downloadStates.value + (col.parent_id to syncStatus) +
                            (if (col.parent_type == "liked") mapOf("liked" to syncStatus) else emptyMap())
                    } else {
                        val pausedStatus = DownloadStatus.Paused(completed, total)
                        _downloadStates.value = _downloadStates.value + (col.parent_id to pausedStatus) +
                            (if (col.parent_type == "liked") mapOf("liked" to pausedStatus) else emptyMap())
                    }
                }
            }
            _parentStatuses.value = statusMap
            if (hasActiveDownloads && NetworkMonitor.isCurrentlyOnline()) {
                com.musebuzz.app.service.MusicDownloadService.start(appContext ?: context)
            }
        }
    }

    fun resetOnLogout() {
        Log.i(TAG, "resetOnLogout: cancelling download jobs and clearing in-memory download states")
        downloadJobsScope.coroutineContext.cancelChildren()
        downloadJobsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        _downloadStates.value = emptyMap()
        _downloadedParents.value = emptySet()
        _downloadedSongIds.value = emptySet()
        synchronized(_pendingWifiDownloads) {
            _pendingWifiDownloads.clear()
        }
        appContext?.let { ctx ->
            com.musebuzz.app.service.MusicDownloadService.stop(ctx)
            androidx.work.WorkManager.getInstance(ctx).cancelUniqueWork(DownloadWorker.WORK_NAME)
        }
    }

    private fun getDb(): MuseBuzzDatabase {
        return database ?: throw IllegalStateException("DownloadManager must be initialized before use")
    }

    private fun currentUserId(): String {
        return Supabase.client.auth.currentUserOrNull()?.id ?: ""
    }

    private fun effectiveUserId(): String {
        val live = currentUserId()
        if (live.isNotBlank()) return live
        val ctx = appContext
        if (ctx != null) {
            LocalStorageManager.getActiveLocalUserId(ctx)?.let { return it }
        }
        return "local_user"
    }

    suspend fun refreshDownloadedParents() = withContext(Dispatchers.IO) {
        val db = database ?: return@withContext
        val userId = currentUserId()
        val parents = mutableSetOf<String>()

        try {
            // 0. Primary source: authoritative downloaded_collections table
            val allDownloadedCols = db.downloadedCollectionDao().getAllCollections()
            val statusMap = mutableMapOf<String, String>()
            for (col in allDownloadedCols) {
                parents.add("${col.parent_type}:${col.parent_id}")
                statusMap["${col.parent_type}:${col.parent_id}"] = col.status
                if (col.parent_type == "liked") {
                    parents.add("liked")
                    parents.add("liked:liked")
                    statusMap["liked"] = col.status
                    statusMap["liked:liked"] = col.status
                    if (col.user_id.isNotBlank()) {
                        parents.add("liked:${col.user_id}")
                        statusMap["liked:${col.user_id}"] = col.status
                    }
                }
            }
            _parentStatuses.value = statusMap

            // 1. Check all playlists marked as downloaded in Room
            val allPlaylists = db.playlistDao().getAllAvailablePlaylists()
            for (p in allPlaylists) {
                if (p.is_downloaded) {
                    parents.add("playlist:${p.id}")
                }
            }

            // 2. Check all albums marked as downloaded in Room
            val allAlbums = db.savedAlbumDao().getAllAvailableAlbums()
            for (a in allAlbums) {
                val sa = db.savedAlbumDao().getSavedAlbum(a.id)
                if (sa?.is_downloaded == true) {
                    parents.add("album:${a.id}")
                }
            }

            // 2b. Check all mixes marked as downloaded in Room
            val allMixes = db.generatedPlaylistDao().getAllAvailableMixes()
            for (m in allMixes) {
                val mixSetting = db.userContextSettingsDao().getContextSettingByContextId("downloaded:mix:${m.id}")
                if (m.is_downloaded || mixSetting?.repeat_mode == "true") {
                    parents.add("mix:${m.id}")
                }
            }

            // 3. Also check song_downloads table directly for all parents that have downloaded files
            val allParentKeys = db.songDownloadDao().getAllDownloadedParentKeys()
            parents.addAll(allParentKeys)

            // 4. Check if liked songs context is downloaded via user setting
            val likedSetting = db.userContextSettingsDao().getContextSettingByContextId("downloaded:liked")
            val isLikedMarked = (likedSetting?.repeat_mode == "true")

            if (isLikedMarked) {
                parents.add("liked")
                parents.add("liked:liked")
                if (userId.isNotBlank()) {
                    parents.add("liked:$userId")
                }
            }

            _downloadedParents.value = parents
            Log.i(TAG, "Refreshed downloaded parents: $parents")
            refreshActiveCollectionsInternal(db)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to refresh downloaded parents: ${e.message}")
        }
    }

    suspend fun refreshActiveCollectionsInternal(db: MuseBuzzDatabase) {
        try {
            val collections = db.downloadedCollectionDao().getAllCollections()
                .filter { it.status in listOf("DOWNLOADING", "PAUSED") }

            val list = collections.map { col ->
                val remaining = db.downloadQueueDao().getRemainingCountForParent(col.parent_type, col.parent_id)
                val total = col.total_songs
                val done = (total - remaining).coerceAtLeast(0)
                val (title, imageUrl) = resolveCollectionMeta(db, col.parent_type, col.parent_id)
                ActiveCollectionProgress(
                    parentType = col.parent_type,
                    parentId = col.parent_id,
                    title = title,
                    imageUrl = imageUrl,
                    status = col.status,
                    completedSongs = done,
                    totalSongs = total
                )
            }
            _activeCollections.value = list
        } catch (e: Exception) {
            Log.w(TAG, "Failed refreshing active collections: ${e.message}")
        }
    }

    private suspend fun resolveCollectionMeta(db: MuseBuzzDatabase, parentType: String, parentId: String): Pair<String, String?> {
        return when (parentType.lowercase()) {
            "liked" -> "Liked Songs" to null
            "album" -> {
                val a = db.albumDao().getAlbumById(parentId)
                (a?.title ?: "Album") to (a?.local_image_path ?: a?.image_path)
            }
            "playlist" -> {
                val p = db.playlistDao().getPlaylistById(parentId)
                (p?.title ?: "Playlist") to (p?.local_image_path ?: p?.image_path)
            }
            "mix" -> {
                val m = db.generatedPlaylistDao().getMixById(parentId)
                (m?.title ?: "Mix") to m?.image_url
            }
            else -> "Collection" to null
        }
    }

    fun refreshActiveCollections() {
        downloadJobsScope.launch {
            val db = database ?: return@launch
            refreshActiveCollectionsInternal(db)
        }
    }

    fun isParentDownloaded(parentType: String, parentId: String): Boolean {
        if (parentType == "liked") {
            return _downloadedParents.value.contains("liked") ||
                   _downloadedParents.value.contains("liked:liked") ||
                   _downloadedParents.value.contains("liked:$parentId") ||
                   _downloadedParents.value.any { it.startsWith("liked:") }
        }
        return _downloadedParents.value.contains("$parentType:$parentId")
    }

    fun isSongDownloaded(songId: String): Boolean {
        return _downloadedSongIds.value.contains(songId) || LocalStorageManager.isAudioDownloaded(songId)
    }

    fun getDownloadStatus(id: String): DownloadStatus {
        if (id == "liked") {
            val uId = currentUserId()
            return _downloadStates.value["liked"]
                ?: (if (uId.isNotBlank()) _downloadStates.value[uId] else null)
                ?: DownloadStatus.Idle
        }
        return _downloadStates.value[id] ?: DownloadStatus.Idle
    }

    /**
     * Determine the deterministic collection download state for UI.
     */
    fun getCollectionState(
        parentType: String,
        parentId: String,
        songs: List<Song>
    ): CollectionDownloadState {
        val isDownloaded = isParentDownloaded(parentType, parentId)
        if (!isDownloaded) {
            return CollectionDownloadState.DEFAULT
        }

        val status = getDownloadStatus(if (parentType == "liked") "liked" else parentId)
        when (status) {
            is DownloadStatus.Paused -> return CollectionDownloadState.PAUSED
            is DownloadStatus.Syncing, is DownloadStatus.Progress, is DownloadStatus.Queued -> return CollectionDownloadState.DOWNLOADING
            is DownloadStatus.WaitingForWifi -> return CollectionDownloadState.DOWNLOADING
            else -> {}
        }

        // Authoritative persistent database check to prevent startup race condition
        val parentKey = "$parentType:$parentId"
        val dbStatus = _parentStatuses.value[parentKey]
            ?: if (parentType == "liked") _parentStatuses.value["liked"] ?: _parentStatuses.value["liked:liked"] else null

        if (dbStatus == "PAUSED") {
            return CollectionDownloadState.PAUSED
        }
        if (dbStatus == "DOWNLOADING") {
            return CollectionDownloadState.DOWNLOADING
        }

        if (songs.isNotEmpty()) {
            val missingCount = songs.count { !LocalStorageManager.isAudioDownloaded(it.id) }
            if (missingCount > 0) {
                return CollectionDownloadState.SYNC_NEEDED
            }
        }

        return CollectionDownloadState.DOWNLOADED
    }

    fun pauseCollectionDownload(parentType: String, parentId: String) {
        downloadJobsScope.launch {
            val db = getDb()
            db.downloadQueueDao().pauseQueueForParent(parentType, parentId)
            db.downloadedCollectionDao().updateStatus(parentType, parentId, "PAUSED")

            val totalInQueue = db.downloadQueueDao().getQueueForParent(parentType, parentId).size
            val remaining = db.downloadQueueDao().getRemainingCountForParent(parentType, parentId)
            val col = db.downloadedCollectionDao().getCollectionByParent(parentType, parentId)
            val total = col?.total_songs ?: totalInQueue
            val completed = (total - remaining).coerceAtLeast(0)

            val pausedStatus = DownloadStatus.Paused(completed, total)
            _downloadStates.value = _downloadStates.value + (parentId to pausedStatus) +
                (if (parentType == "liked") mapOf("liked" to pausedStatus) else emptyMap())
            Log.i(TAG, "Paused download for $parentType:$parentId ($completed/$total)")
        }
    }

    /**
     * Stop downloading remaining queued songs, but keep songs already downloaded on disk.
     * Transitions the collection to DOWNLOADED so the remaining tracks can be fetched later via Sync.
     */
    fun stopAndKeepDownloaded(parentType: String, parentId: String) {
        downloadJobsScope.launch {
            val db = getDb()
            // 1. Remove remaining uncompleted items from queue for this parent
            val queuedItems = db.downloadQueueDao().getQueueForParent(parentType, parentId)
            for (item in queuedItems) {
                if (item.status != "COMPLETED") {
                    db.downloadQueueDao().remove(item.song_id)
                    _downloadStates.value = _downloadStates.value + (item.song_id to DownloadStatus.Idle)
                }
            }

            // 2. Mark collection as DOWNLOADED in DB
            db.downloadedCollectionDao().updateStatus(parentType, parentId, "DOWNLOADED")

            // 3. Update download state for parent to Idle so button recomputes to SYNC_NEEDED or DOWNLOADED
            _downloadStates.value = _downloadStates.value - parentId - (if (parentType == "liked") setOf("liked") else emptySet())
            refreshDownloadedParents()
            Log.i(TAG, "Stopped download and kept existing songs for $parentType:$parentId")
        }
    }

    fun resumeCollectionDownload(parentType: String, parentId: String) {
        val ctx = appContext ?: return
        downloadJobsScope.launch {
            if (!NetworkMonitor.isCurrentlyOnline()) {
                withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(ctx, "You are offline. Connect to internet to resume.", android.widget.Toast.LENGTH_SHORT).show()
                }
                return@launch
            }
            val db = getDb()
            db.downloadQueueDao().resumeQueueForParent(parentType, parentId)
            db.downloadedCollectionDao().updateStatus(parentType, parentId, "DOWNLOADING")

            val remaining = db.downloadQueueDao().getRemainingCountForParent(parentType, parentId)
            val col = db.downloadedCollectionDao().getCollectionByParent(parentType, parentId)
            val total = col?.total_songs ?: remaining
            val completed = (total - remaining).coerceAtLeast(0)

            val syncStatus = DownloadStatus.Syncing("Syncing ($completed/$total)...", if (total > 0) completed.toFloat() / total else 0f)
            _downloadStates.value = _downloadStates.value + (parentId to syncStatus) +
                (if (parentType == "liked") mapOf("liked" to syncStatus) else emptyMap())

            com.musebuzz.app.service.MusicDownloadService.start(ctx)
            Log.i(TAG, "Resumed download for $parentType:$parentId")
        }
    }

    fun cancelCollectionDownload(parentType: String, parentId: String) {
        val ctx = appContext
        downloadJobsScope.launch {
            val db = getDb()
            db.downloadQueueDao().removeForParent(parentType, parentId)
            db.downloadedCollectionDao().removeCollection(parentType, parentId)
            _downloadStates.value = _downloadStates.value - parentId - (if (parentType == "liked") setOf("liked") else emptySet())
            refreshDownloadedParents()

            if (ctx != null) {
                val notificationManager = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
                val remainingQueue = db.downloadQueueDao().getTotalPendingCount()
                if (remainingQueue == 0) {
                    com.musebuzz.app.service.MusicDownloadService.stop(ctx)
                    notificationManager.cancel(DownloadWorker.NOTIFICATION_ID)
                }
            }
            Log.i(TAG, "Cancelled download for $parentType:$parentId")
        }
    }

    fun pauseAllDownloads() {
        val ctx = appContext
        downloadJobsScope.launch {
            val db = getDb()
            val allCols = db.downloadedCollectionDao().getAllCollections().filter { it.status == "DOWNLOADING" }
            for (col in allCols) {
                db.downloadQueueDao().pauseQueueForParent(col.parent_type, col.parent_id)
                db.downloadedCollectionDao().updateStatus(col.parent_type, col.parent_id, "PAUSED")
                val total = col.total_songs
                val remaining = db.downloadQueueDao().getRemainingCountForParent(col.parent_type, col.parent_id)
                val done = (total - remaining).coerceAtLeast(0)
                val pausedStatus = DownloadStatus.Paused(done, total)
                _downloadStates.value = _downloadStates.value + (col.parent_id to pausedStatus) +
                    (if (col.parent_type == "liked") mapOf("liked" to pausedStatus) else emptyMap())
            }
            if (ctx != null) {
                com.musebuzz.app.service.MusicDownloadService.stop(ctx)
            }
            Log.i(TAG, "Paused all active downloads (${allCols.size} collections)")
        }
    }

    fun resumeAllDownloads() {
        val ctx = appContext ?: return
        downloadJobsScope.launch {
            if (!NetworkMonitor.isCurrentlyOnline()) {
                withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(ctx, "You are offline. Connect to internet to resume.", android.widget.Toast.LENGTH_SHORT).show()
                }
                return@launch
            }
            val db = getDb()
            val pausedCols = db.downloadedCollectionDao().getAllCollections().filter { it.status == "PAUSED" }
            for (col in pausedCols) {
                db.downloadQueueDao().resumeQueueForParent(col.parent_type, col.parent_id)
                db.downloadedCollectionDao().updateStatus(col.parent_type, col.parent_id, "DOWNLOADING")
                val total = col.total_songs
                val remaining = db.downloadQueueDao().getRemainingCountForParent(col.parent_type, col.parent_id)
                val done = (total - remaining).coerceAtLeast(0)
                val syncStatus = DownloadStatus.Syncing("Syncing ($done/$total)...", if (total > 0) done.toFloat() / total else 0f)
                _downloadStates.value = _downloadStates.value + (col.parent_id to syncStatus) +
                    (if (col.parent_type == "liked") mapOf("liked" to syncStatus) else emptyMap())
            }
            com.musebuzz.app.service.MusicDownloadService.start(ctx)
            Log.i(TAG, "Resumed all paused downloads (${pausedCols.size} collections)")
        }
    }

    fun syncCollectionDownload(
        parentType: String,
        parentId: String,
        songs: List<Song>
    ) {
        val ctx = appContext ?: return
        val missingSongs = songs.filter { !LocalStorageManager.isAudioDownloaded(it.id) }
        if (missingSongs.isEmpty()) {
            _downloadStates.value = _downloadStates.value + (parentId to DownloadStatus.Completed) +
                (if (parentType == "liked") mapOf("liked" to DownloadStatus.Completed) else emptyMap())
            return
        }

        // Immediately start foreground service so user sees immediate feedback
        com.musebuzz.app.service.MusicDownloadService.start(ctx)

        downloadJobsScope.launch {
            if (!NetworkMonitor.isCurrentlyOnline()) {
                withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(ctx, "You are offline. Connect to internet to sync.", android.widget.Toast.LENGTH_SHORT).show()
                }
                return@launch
            }
            val db = getDb()
            val userId = currentUserId()

            db.downloadedCollectionDao().insertCollection(
                DownloadedCollectionEntity(
                    id = "$parentType:$parentId",
                    parent_type = parentType,
                    parent_id = parentId,
                    user_id = userId,
                    status = "DOWNLOADING",
                    total_songs = songs.size
                )
            )

            val queueEntities = missingSongs.map {
                DownloadQueueEntity(
                    song_id = it.id,
                    parent_type = parentType,
                    parent_id = parentId,
                    status = "QUEUED"
                )
            }
            db.downloadQueueDao().enqueueAll(queueEntities)
            val queuedMap = missingSongs.associate { it.id to DownloadStatus.Queued }
            _downloadStates.value = _downloadStates.value + queuedMap

            val remaining = db.downloadQueueDao().getRemainingCountForParent(parentType, parentId)
            val completed = (songs.size - remaining).coerceAtLeast(0)
            val syncStatus = DownloadStatus.Syncing("Syncing ($completed/${songs.size})...", if (songs.isNotEmpty()) completed.toFloat() / songs.size else 0f)
            _downloadStates.value = _downloadStates.value + (parentId to syncStatus) +
                (if (parentType == "liked") mapOf("liked" to syncStatus) else emptyMap())

            com.musebuzz.app.service.MusicDownloadService.start(ctx)
            Log.i(TAG, "Enqueued sync for $parentType:$parentId (${missingSongs.size} new tracks)")
        }
    }

    /**
     * Update state of an individual song.
     */
    fun updateSongState(songId: String, status: DownloadStatus) {
        _downloadStates.value = _downloadStates.value + (songId to status)
    }

    /**
     * Check queue for a parent and update the parent collection's sync progress / completion.
     */
    suspend fun updateParentSyncProgress(parentType: String, parentId: String) {
        val db = getDb()
        // If parent is no longer marked as downloaded (user cancelled/removed it), do NOT update or mark completed!
        if (!isParentDownloaded(parentType, parentId)) {
            Log.i(TAG, "updateParentSyncProgress: Parent $parentType:$parentId is no longer downloaded, skipping.")
            return
        }

        val remaining = db.downloadQueueDao().getRemainingCountForParent(parentType, parentId)
        val parentKey = "$parentType:$parentId"
        val userId = currentUserId()

        if (remaining == 0) {
            db.downloadedCollectionDao().updateStatus(parentType, parentId, "COMPLETED")
            _downloadStates.value = _downloadStates.value + (parentId to DownloadStatus.Completed) +
                (if (parentType == "liked") mapOf("liked" to DownloadStatus.Completed) else emptyMap())
            _downloadedParents.value = _downloadedParents.value + parentKey +
                (if (parentType == "liked") setOf("liked", "liked:$userId") else emptySet())
            Log.i(TAG, "Parent download completely synced: $parentKey")
        } else {
            val col = db.downloadedCollectionDao().getCollectionByParent(parentType, parentId)
            val parentTotal = if (col != null && col.total_songs > 0) col.total_songs else (db.downloadQueueDao().getQueueForParent(parentType, parentId).size)
            val completed = (parentTotal - remaining).coerceAtLeast(0)
            if (col?.status == "PAUSED") {
                val pausedStatus = DownloadStatus.Paused(completed, parentTotal)
                _downloadStates.value = _downloadStates.value + (parentId to pausedStatus) +
                    (if (parentType == "liked") mapOf("liked" to pausedStatus) else emptyMap())
            } else {
                val ratio = if (parentTotal > 0) completed.toFloat() / parentTotal else 0f
                val syncStatus = DownloadStatus.Syncing("Syncing ($completed/$parentTotal)...", ratio)
                _downloadStates.value = _downloadStates.value + (parentId to syncStatus) +
                    (if (parentType == "liked") mapOf("liked" to syncStatus) else emptyMap())
            }
        }
    }

    /**
     * Toggle download state for an entire collection (Album, Playlist, Liked Songs, or Mix).
     * Declarative model: Clicking Download immediately marks the collection offline-pinned in Room,
     * enqueues missing songs into persistent download_queue, and triggers WorkManager.
     */
    fun toggleParentDownload(
        parentType: String,
        parentId: String,
        songs: List<Song>,
        artist: Artist? = null,
        album: Album? = null,
        playlist: Playlist? = null,
        forceRemove: Boolean = false
    ) {
        val currentlyDownloaded = isParentDownloaded(parentType, parentId)
        val shouldRemove = forceRemove || currentlyDownloaded
        val parentKey = "$parentType:$parentId"

        if (!shouldRemove) {
            // Post notification immediately (within ms) with "Preparing downloads..." so user gets instant visual feedback
            appContext?.let { ctx ->
                com.musebuzz.app.service.MusicDownloadService.start(ctx)
            }
        }

        downloadJobsScope.launch {
            val db = getDb()
            val userId = effectiveUserId()

            if (shouldRemove) {
                Log.i(TAG, "Removing download for $parentKey (offline/online safe)")
                db.downloadQueueDao().removeForParent(parentType, parentId)
                db.downloadedCollectionDao().removeCollection(parentType, parentId)
                if (parentType == "liked") {
                    db.downloadedCollectionDao().removeCollection("liked", "liked")
                    if (userId.isNotBlank()) db.downloadedCollectionDao().removeCollection("liked", userId)
                }
                when (parentType) {
                    "album" -> removeAlbumDownload(parentId, songs)
                    "playlist" -> removePlaylistDownload(parentId, songs)
                    "liked" -> removeLikedDownload(songs)
                    "mix" -> removeMixDownload(parentId, songs)
                }
                _downloadedParents.value = _downloadedParents.value - parentKey - "$parentType:$userId" - (if (parentType == "liked") setOf("liked", "liked:$userId") else emptySet())
                val songIdsToRemove = songs.map { it.id }.toSet()
                _downloadStates.value = _downloadStates.value - parentId - (if (parentType == "liked") setOf("liked", userId) else emptySet()) - songIdsToRemove

                // If no pending items remain in the queue across the whole app, stop the download service!
                val totalPending = db.downloadQueueDao().getTotalPendingCount()
                if (totalPending == 0) {
                    appContext?.let { ctx ->
                        Log.i(TAG, "All queues empty, stopping MusicDownloadService")
                        com.musebuzz.app.service.MusicDownloadService.stop(ctx)
                        val notificationManager = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
                        notificationManager.cancel(com.musebuzz.app.service.MusicDownloadService.NOTIFICATION_ID)
                    }
                }
            } else {
                if (!NetworkMonitor.isCurrentlyOnline()) {
                    Log.w(TAG, "Cannot start download for $parentKey: Device is offline")
                    withContext(Dispatchers.Main) {
                        appContext?.let { ctx ->
                            android.widget.Toast.makeText(ctx, "You are offline. Connect to internet to download.", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }
                    return@launch
                }

                // Mandatory Add to Library Check
                if (parentType == "album") {
                    val isSaved = db.savedAlbumDao().isAlbumSaved(parentId)
                    if (!isSaved) {
                        withContext(Dispatchers.Main) {
                            appContext?.let { ctx ->
                                android.widget.Toast.makeText(ctx, "Add album to library before downloading", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                        return@launch
                    }
                } else if (parentType == "mix") {
                    val existingMix = db.generatedPlaylistDao().getMixById(parentId)
                    if (existingMix == null) {
                        withContext(Dispatchers.Main) {
                            appContext?.let { ctx ->
                                android.widget.Toast.makeText(ctx, "Please add this mix to your library before downloading.", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                        return@launch
                    }
                }

                Log.i(TAG, "Declaratively pinning and starting download for $parentKey (${songs.size} tracks)")

                // 1. Immediately mark parent as downloaded/offline-pinned in Room so it shows in Downloads tab instantly!
                db.downloadedCollectionDao().insertCollection(
                    DownloadedCollectionEntity(
                        id = "$parentType:$parentId",
                        parent_type = parentType,
                        parent_id = parentId,
                        user_id = userId,
                        status = "DOWNLOADING",
                        total_songs = songs.size
                    )
                )

                when (parentType) {
                    "album" -> {
                        db.savedAlbumDao().updateSavedAlbumDownloaded(parentId, true)
                        if (album != null) {
                            val savedAlbumFile = album.imagePath?.let { downloadAndSaveImageSuspend(it, ImageBucket.ALBUMS) }
                            val existingAlbum = db.albumDao().getAlbumById(album.id)
                            db.albumDao().insertAlbum(
                                AlbumEntity(
                                    id = album.id,
                                    created_at = album.createdAt ?: existingAlbum?.created_at ?: java.time.Instant.now().toString(),
                                    title = album.title,
                                    image_path = album.imagePath ?: existingAlbum?.image_path,
                                    artist_id = artist?.id ?: album.artistId ?: existingAlbum?.artist_id,
                                    genre = album.genre ?: existingAlbum?.genre,
                                    release_type = album.releaseType ?: existingAlbum?.release_type,
                                    local_image_path = savedAlbumFile?.absolutePath ?: existingAlbum?.local_image_path
                                )
                            )
                        }
                        if (artist != null && !artist.id.isNullOrBlank()) {
                            val savedArtistFile = artist.imagePath?.let { downloadAndSaveImageSuspend(it, ImageBucket.ARTISTS) }
                            val existingArtist = db.artistDao().getArtistById(artist.id)
                            db.artistDao().insertArtist(
                                ArtistEntity(
                                    id = artist.id,
                                    created_at = artist.createdAt ?: existingArtist?.created_at ?: java.time.Instant.now().toString(),
                                    name = artist.name,
                                    image_path = artist.imagePath ?: existingArtist?.image_path,
                                    local_image_path = savedArtistFile?.absolutePath ?: existingArtist?.local_image_path
                                )
                            )
                        }
                    }
                    "playlist" -> {
                        db.playlistDao().updatePlaylistDownloaded(parentId, true)
                        if (playlist != null) {
                            val savedPlaylistFile = playlist.imagePath?.let { downloadAndSaveImageSuspend(it, ImageBucket.PLAYLISTS) }
                            val existingPlaylist = db.playlistDao().getPlaylistById(playlist.id)
                            db.playlistDao().insertPlaylist(
                                PlaylistEntity(
                                    id = playlist.id,
                                    created_at = playlist.createdAt ?: existingPlaylist?.created_at ?: java.time.Instant.now().toString(),
                                    title = playlist.title,
                                    image_path = playlist.imagePath ?: existingPlaylist?.image_path,
                                    user_id = playlist.userId ?: existingPlaylist?.user_id ?: userId,
                                    description = playlist.description,
                                    last_accessed_at = playlist.lastAccessedAt ?: java.time.Instant.now().toString(),
                                    type = playlist.type,
                                    is_downloaded = true,
                                    local_image_path = savedPlaylistFile?.absolutePath ?: existingPlaylist?.local_image_path
                                )
                            )
                        }
                        songs.forEachIndexed { idx, s ->
                            db.playlistDao().insertPlaylistSong(
                                PlaylistSongEntity(
                                    playlist_id = parentId,
                                    song_id = s.id,
                                    song_order = idx.toDouble(),
                                    created_at = java.time.Instant.now().toString()
                                )
                            )
                        }
                    }
                    "liked" -> {
                        db.userContextSettingsDao().saveContextSetting(
                            UserContextSettingEntity(
                                user_id = userId,
                                context_id = "downloaded:liked",
                                repeat_mode = "true",
                                updated_at = java.time.Instant.now().toString()
                            )
                        )
                    }
                    "mix" -> {
                        db.userContextSettingsDao().saveContextSetting(
                            UserContextSettingEntity(
                                user_id = userId,
                                context_id = "downloaded:mix:$parentId",
                                repeat_mode = "true",
                                updated_at = java.time.Instant.now().toString()
                            )
                        )
                        val existingMix = db.generatedPlaylistDao().getMixById(parentId)
                        if (existingMix != null) {
                            db.generatedPlaylistDao().insertMix(existingMix.copy(is_downloaded = true))
                        }
                    }
                }

                // 2. Immediately reflect pinned offline in state flows
                _downloadedParents.value = _downloadedParents.value + parentKey +
                    (if (parentType == "liked") setOf("liked", "liked:$userId") else emptySet())

                // Cache all song entities in Room
                val songEntities = songs.map { s ->
                    val existing = db.songDao().getSongById(s.id)
                    SongEntity(
                        id = s.id,
                        created_at = s.createdAt ?: java.time.Instant.now().toString(),
                        title = s.title,
                        duration_seconds = s.durationSeconds,
                        album_id = s.albumId,
                        song_path = s.songPath,
                        language = s.language,
                        lyrics_snippet = s.lyricsSnippet ?: existing?.lyrics_snippet,
                        local_audio_path = existing?.local_audio_path,
                        is_downloaded = existing?.is_downloaded ?: false,
                        downloaded_at = existing?.downloaded_at
                    )
                }
                db.songDao().insertSongs(songEntities)

                // 3. Enqueue missing songs into persistent download_queue
                val missingSongs = songs.filter { !LocalStorageManager.isAudioDownloaded(it.id) }
                if (missingSongs.isNotEmpty()) {
                    val queueEntities = missingSongs.map {
                        DownloadQueueEntity(
                            song_id = it.id,
                            parent_type = parentType,
                            parent_id = parentId,
                            status = "QUEUED"
                        )
                    }
                    db.downloadQueueDao().enqueueAll(queueEntities)
                    val queuedMap = missingSongs.associate { it.id to DownloadStatus.Queued }
                    _downloadStates.value = _downloadStates.value + queuedMap
                    val completed = songs.size - missingSongs.size
                    val initialSync = DownloadStatus.Syncing("Syncing ($completed/${songs.size})...", if (songs.isNotEmpty()) completed.toFloat() / songs.size else 0f)
                    _downloadStates.value = _downloadStates.value + (parentId to initialSync) + (if (parentType == "liked") mapOf("liked" to initialSync) else emptyMap())

                    appContext?.let { com.musebuzz.app.service.MusicDownloadService.start(it) }
                } else {
                    db.downloadedCollectionDao().updateStatus(parentType, parentId, "COMPLETED")
                    _downloadStates.value = _downloadStates.value + (parentId to DownloadStatus.Completed) + (if (parentType == "liked") mapOf("liked" to DownloadStatus.Completed) else emptyMap())
                }
            }
        }
    }

    /**
     * Download a song by its ID. Enqueues into persistent download_queue and starts WorkManager.
     */
    fun downloadSongById(
        songId: String,
        parentType: String,
        parentId: String
    ) {
        val ctx = appContext ?: return
        downloadJobsScope.launch {
            val db = getDb()
            if (!LocalStorageManager.isAudioDownloaded(songId)) {
                db.downloadQueueDao().enqueue(
                    DownloadQueueEntity(
                        song_id = songId,
                        parent_type = parentType,
                        parent_id = parentId,
                        status = "QUEUED"
                    )
                )
                _downloadStates.value = _downloadStates.value + (songId to DownloadStatus.Queued)
                com.musebuzz.app.service.MusicDownloadService.start(ctx)
            }
        }
    }

    /**
     * Sequentially sync missing songs for a downloaded parent collection (Liked Songs, Album, Playlist, Mix).
     */
    fun syncMissingSongs(
        parentType: String,
        parentId: String,
        missingSongs: List<Song>,
        totalSongsCount: Int,
        artist: Artist? = null,
        album: Album? = null
    ) {
        if (missingSongs.isEmpty()) return
        val ctx = appContext ?: return
        val parentKey = "$parentType:$parentId"
        val userId = currentUserId()

        downloadJobsScope.launch {
            val db = getDb()
            val queuedEntities = missingSongs.filter { !LocalStorageManager.isAudioDownloaded(it.id) }
                .map {
                    DownloadQueueEntity(
                        song_id = it.id,
                        parent_type = parentType,
                        parent_id = parentId,
                        status = "QUEUED"
                    )
                }

            if (queuedEntities.isNotEmpty()) {
                db.downloadedCollectionDao().insertCollection(
                    DownloadedCollectionEntity(
                        id = "$parentType:$parentId",
                        parent_type = parentType,
                        parent_id = parentId,
                        user_id = userId,
                        status = "DOWNLOADING",
                        total_songs = totalSongsCount
                    )
                )
                db.downloadQueueDao().enqueueAll(queuedEntities)
                val queuedMap = missingSongs.associate { it.id to DownloadStatus.Queued }
                _downloadStates.value = _downloadStates.value + queuedMap

                val remaining = db.downloadQueueDao().getRemainingCountForParent(parentType, parentId)
                val completed = (totalSongsCount - remaining).coerceAtLeast(0)
                val syncStatus = DownloadStatus.Syncing("Syncing ($completed/$totalSongsCount)...", if (totalSongsCount > 0) completed.toFloat() / totalSongsCount else 0f)
                _downloadStates.value = _downloadStates.value + (parentId to syncStatus) +
                    (if (parentType == "liked") mapOf("liked" to syncStatus) else emptyMap())

                com.musebuzz.app.service.MusicDownloadService.start(ctx)
            } else {
                _downloadStates.value = _downloadStates.value + (parentId to DownloadStatus.Completed) +
                    (if (parentType == "liked") mapOf("liked" to DownloadStatus.Completed) else emptyMap())
            }
        }
    }

    /**
     * Download an individual song and add reference count for the specified parent.
     */
    fun downloadSong(
        song: Song,
        parentType: String = "liked",
        parentId: String = currentUserId(),
        artist: Artist? = null,
        album: Album? = null
    ) {
        downloadJobsScope.launch {
            downloadSongInternal(song, parentType, parentId, artist, album)
        }
    }

    internal suspend fun downloadSongInternal(
        song: Song,
        parentType: String,
        parentId: String,
        artist: Artist? = null,
        album: Album? = null
    ): Boolean {
        val songId = song.id
        if (_downloadStates.value[songId] !is DownloadStatus.Progress && _downloadStates.value[songId] !is DownloadStatus.Completed) {
            _downloadStates.value = _downloadStates.value + (songId to DownloadStatus.Queued)
        }
        return downloadMutex.withLock {
            withContext(Dispatchers.IO) {
                val db = getDb()
                val userId = effectiveUserId()
        Log.i(TAG, "Queued download for song: ${song.title} ($songId)")

        try {
            // 1. Ensure Artist metadata and artwork are stored locally
            if (artist != null) {
                val existingArtist = db.artistDao().getArtistById(artist.id)
                val savedArtistFile = artist.imagePath?.let { downloadAndSaveImageSuspend(it, ImageBucket.ARTISTS) }
                db.artistDao().insertArtist(
                    ArtistEntity(
                        id = artist.id,
                        created_at = artist.createdAt ?: existingArtist?.created_at ?: java.time.Instant.now().toString(),
                        name = artist.name,
                        image_path = artist.imagePath ?: existingArtist?.image_path,
                        local_image_path = savedArtistFile?.absolutePath ?: existingArtist?.local_image_path
                    )
                )
            }

            // 2. Ensure Album (and Artist) metadata and artwork are stored locally
            if (album != null) {
                val existingAlbum = db.albumDao().getAlbumById(album.id)
                val savedAlbumFile = album.imagePath?.let { downloadAndSaveImageSuspend(it, ImageBucket.ALBUMS) }
                db.albumDao().insertAlbum(
                    AlbumEntity(
                        id = album.id,
                        created_at = album.createdAt ?: existingAlbum?.created_at ?: java.time.Instant.now().toString(),
                        title = album.title,
                        image_path = album.imagePath ?: existingAlbum?.image_path,
                        artist_id = album.artistId ?: existingAlbum?.artist_id,
                        genre = album.genre ?: existingAlbum?.genre,
                        release_type = album.releaseType ?: existingAlbum?.release_type,
                        local_image_path = savedAlbumFile?.absolutePath ?: existingAlbum?.local_image_path
                    )
                )
            } else if (!song.albumId.isNullOrBlank()) {
                try {
                    var existingAlbum = db.albumDao().getAlbumById(song.albumId)
                    var existingArtist = existingAlbum?.artist_id?.let { db.artistDao().getArtistById(it) }
                    if ((existingAlbum == null || existingArtist == null || existingAlbum.image_path.isNullOrBlank()) && NetworkMonitor.isCurrentlyOnline()) {
                        val songData = Supabase.client.from("songs")
                            .select(
                                columns = Columns.raw("""
                                    id,
                                    albums (
                                        id,
                                        title,
                                        image_path,
                                        artists (
                                            id,
                                            name,
                                            image_path
                                        )
                                    )
                                """.trimIndent())
                            ) {
                                filter { eq("id", songId) }
                            }
                            .decodeSingleOrNull<SongNested>()

                        songData?.albums?.let { a ->
                            a.artists?.let { art ->
                                if (!art.id.isNullOrBlank()) {
                                    val prevArtist = db.artistDao().getArtistById(art.id)
                                    val artistImgFile = art.imagePath?.let { downloadAndSaveImageSuspend(it, ImageBucket.ARTISTS) }
                                    val updatedArtist = ArtistEntity(
                                        id = art.id,
                                        created_at = prevArtist?.created_at ?: java.time.Instant.now().toString(),
                                        name = art.name,
                                        image_path = art.imagePath ?: prevArtist?.image_path,
                                        local_image_path = artistImgFile?.absolutePath ?: prevArtist?.local_image_path
                                    )
                                    db.artistDao().insertArtist(updatedArtist)
                                    existingArtist = updatedArtist
                                }
                            }
                            if (!a.id.isNullOrBlank()) {
                                val prevAlbum = db.albumDao().getAlbumById(a.id)
                                val albumImgFile = a.imagePath?.let { downloadAndSaveImageSuspend(it, ImageBucket.ALBUMS) }
                                val updatedAlbum = AlbumEntity(
                                    id = a.id,
                                    created_at = prevAlbum?.created_at ?: java.time.Instant.now().toString(),
                                    title = a.title,
                                    image_path = a.imagePath ?: prevAlbum?.image_path,
                                    artist_id = a.artists?.id ?: prevAlbum?.artist_id,
                                    genre = prevAlbum?.genre,
                                    release_type = prevAlbum?.release_type,
                                    local_image_path = albumImgFile?.absolutePath ?: prevAlbum?.local_image_path
                                )
                                db.albumDao().insertAlbum(updatedAlbum)
                                existingAlbum = updatedAlbum
                            }
                        }
                    }

                    // Always ensure cover art exists in downloads/images/ even when Room album/artist rows were pre-populated by browsing
                    existingAlbum?.let { albumRow ->
                        albumRow.image_path?.takeIf { it.isNotBlank() }?.let { imgPath ->
                            val savedFile = downloadAndSaveImageSuspend(imgPath, ImageBucket.ALBUMS)
                            if (savedFile != null && albumRow.local_image_path != savedFile.absolutePath) {
                                db.albumDao().insertAlbum(albumRow.copy(local_image_path = savedFile.absolutePath))
                            }
                        }
                    }
                    existingArtist?.let { artistRow ->
                        artistRow.image_path?.takeIf { it.isNotBlank() }?.let { imgPath ->
                            val savedFile = downloadAndSaveImageSuspend(imgPath, ImageBucket.ARTISTS)
                            if (savedFile != null && artistRow.local_image_path != savedFile.absolutePath) {
                                db.artistDao().insertArtist(artistRow.copy(local_image_path = savedFile.absolutePath))
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed resolving missing album/artist or artwork: ${e.message}")
                }
            }

            // 3. Check if audio file already exists on disk (Reference counting / Deduplication)
            val alreadyDownloaded = LocalStorageManager.isAudioDownloaded(songId)
            val localAudioFile = LocalStorageManager.getAudioFile(songId)

            if (!alreadyDownloaded) {
                val songPath = song.songPath
                if (songPath.isNullOrBlank()) {
                    throw IllegalStateException("Song path is missing for song: ${song.title}")
                }

                val downloadUrl = if (songPath.startsWith("http://") || songPath.startsWith("https://")) {
                    songPath
                } else {
                    Supabase.client.storage.from("songs").publicUrl(songPath)
                }

                _downloadStates.value = _downloadStates.value + (songId to DownloadStatus.Progress(0f, 0L, 0L))

                val success = downloadStreamToFile(
                    downloadUrl,
                    localAudioFile,
                    isCancelled = {
                        val inMem = isParentDownloaded(parentType, parentId)
                        if (!inMem) {
                            kotlinx.coroutines.runBlocking {
                                val col = getDb().downloadedCollectionDao().getCollectionByParent(parentType, parentId)
                                col == null
                            }
                        } else false
                    }
                ) { progress, downloaded, total ->
                    _downloadStates.value = _downloadStates.value + (
                        songId to DownloadStatus.Progress(progress, downloaded, total)
                    )
                }

                if (!success) {
                    throw IllegalStateException("Failed to stream and write audio file for songId=$songId")
                }
            } else {
                Log.i(TAG, "Audio file already exists locally for songId=$songId. Skipping download, reusing file.")
            }

            // 4. Update SongEntity in Room (ensure lyrics snippet is fetched and cached)
            var lyricsSnippet = song.lyricsSnippet
            if (lyricsSnippet.isNullOrBlank() && NetworkMonitor.isCurrentlyOnline()) {
                try {
                    val row = Supabase.client.from("songs")
                        .select(columns = io.github.jan.supabase.postgrest.query.Columns.raw("lyrics_snippet")) {
                            filter { eq("id", songId) }
                            limit(1)
                        }
                        .decodeSingleOrNull<SongLyricsFetchDto>()
                    lyricsSnippet = row?.lyricsSnippet
                } catch (e: Exception) {
                    Log.w(TAG, "Could not fetch lyrics for song $songId: ${e.message}")
                }
            }

            val songEntity = SongEntity(
                id = song.id,
                created_at = song.createdAt ?: java.time.Instant.now().toString(),
                title = song.title,
                duration_seconds = song.durationSeconds,
                album_id = song.albumId,
                song_path = song.songPath,
                language = song.language,
                lyrics_snippet = lyricsSnippet,
                local_audio_path = localAudioFile.absolutePath,
                is_downloaded = true,
                downloaded_at = System.currentTimeMillis()
            )
            db.songDao().insertSong(songEntity)

            // 5. Insert Reference into song_downloads
            val refId = "$userId-$songId-$parentType-$parentId"
            db.songDownloadDao().insertDownloadReference(
                SongDownloadEntity(
                    id = refId,
                    song_id = songId,
                    parent_type = parentType,
                    parent_id = parentId,
                    user_id = userId,
                    file_path = localAudioFile.absolutePath,
                    downloaded_at = System.currentTimeMillis()
                )
            )

            _downloadStates.value = _downloadStates.value + (songId to DownloadStatus.Completed)
            _downloadedSongIds.value = _downloadedSongIds.value + songId
            AudioPlayerManager.onSongDownloaded(songId)
            Log.i(TAG, "Successfully completed download & reference for song: ${song.title} ($songId)")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Download failed for song $songId: ${e.message}", e)
            _downloadStates.value = _downloadStates.value + (songId to DownloadStatus.Failed(e.message ?: "Unknown error"))
            false
        }
            }
        }
    }

    /**
     * Download an entire album with all its songs.
     */
    fun downloadAlbum(
        album: Album,
        songs: List<Song>,
        artist: Artist? = null
    ) {
        val albumId = album.id
        downloadJobsScope.launch {
            val userId = currentUserId()
            val db = getDb()

            _downloadStates.value = _downloadStates.value + (albumId to DownloadStatus.Queued)
            val queuedSongs = songs.filter { !LocalStorageManager.isAudioDownloaded(it.id) }
                .associate { it.id to DownloadStatus.Queued }
            _downloadStates.value = _downloadStates.value + queuedSongs

            // Cache Album and Artist entities locally in Room
            if (artist != null && !artist.id.isNullOrBlank()) {
                db.artistDao().insertArtist(
                    ArtistEntity(
                        id = artist.id,
                        created_at = artist.createdAt ?: java.time.Instant.now().toString(),
                        name = artist.name,
                        image_path = artist.imagePath,
                        local_image_path = null
                    )
                )
                artist.imagePath?.let { downloadAndSaveImage(it, "artist_images") }
            }
            db.albumDao().insertAlbum(
                AlbumEntity(
                    id = album.id,
                    created_at = album.createdAt ?: java.time.Instant.now().toString(),
                    title = album.title,
                    image_path = album.imagePath,
                    artist_id = artist?.id ?: album.artistId,
                    genre = album.genre,
                    release_type = album.releaseType,
                    local_image_path = null
                )
            )

            album.imagePath?.let { downloadAndSaveImage(it, "images") }

            var completedCount = 0
            val totalCount = songs.size

            for (song in songs) {
                val ok = downloadSongInternal(
                    song = song,
                    parentType = "album",
                    parentId = albumId,
                    artist = artist,
                    album = album
                )
                if (ok) completedCount++
                val ratio = if (totalCount > 0) completedCount.toFloat() / totalCount else 1f
                _downloadStates.value = _downloadStates.value + (
                    albumId to DownloadStatus.Progress(ratio, completedCount.toLong(), totalCount.toLong())
                )
            }

            val allSuccess = (completedCount == totalCount && totalCount > 0)
            val now = java.time.Instant.now().toString()
            if (allSuccess) {
                db.savedAlbumDao().insertSavedAlbum(
                    SavedAlbumEntity(
                        user_id = userId,
                        album_id = albumId,
                        created_at = now,
                        last_accessed_at = now,
                        is_downloaded = true
                    )
                )
                _downloadedParents.value = _downloadedParents.value + "album:$albumId"
                _downloadStates.value = _downloadStates.value + (albumId to DownloadStatus.Completed)
                Log.i(TAG, "Album download completed: ${album.title} ($completedCount/$totalCount)")
            } else {
                _downloadStates.value = _downloadStates.value + (albumId to DownloadStatus.Failed("Downloaded $completedCount/$totalCount tracks. Tap to retry."))
                Log.w(TAG, "Album download partial: ${album.title} ($completedCount/$totalCount)")
            }
        }
    }

    /**
     * Download an entire playlist with all its songs.
     */
    fun downloadPlaylist(
        playlist: Playlist,
        songs: List<Song>
    ) {
        val playlistId = playlist.id
        downloadJobsScope.launch {
            val db = getDb()

            _downloadStates.value = _downloadStates.value + (playlistId to DownloadStatus.Queued)
            val queuedSongs = songs.filter { !LocalStorageManager.isAudioDownloaded(it.id) }
                .associate { it.id to DownloadStatus.Queued }
            _downloadStates.value = _downloadStates.value + queuedSongs

            db.playlistDao().insertPlaylist(
                PlaylistEntity(
                    id = playlist.id,
                    created_at = playlist.createdAt ?: java.time.Instant.now().toString(),
                    title = playlist.title,
                    image_path = playlist.imagePath,
                    user_id = playlist.userId,
                    description = playlist.description,
                    last_accessed_at = playlist.lastAccessedAt ?: java.time.Instant.now().toString(),
                    type = playlist.type,
                    is_downloaded = false
                )
            )

            playlist.imagePath?.let { downloadAndSaveImage(it, "playlist_images") }

            var completedCount = 0
            val totalCount = songs.size

            songs.forEachIndexed { index, song ->
                db.playlistDao().insertPlaylistSong(
                    PlaylistSongEntity(
                        playlist_id = playlistId,
                        song_id = song.id,
                        song_order = index.toDouble(),
                        created_at = java.time.Instant.now().toString()
                    )
                )

                val ok = downloadSongInternal(
                    song = song,
                    parentType = "playlist",
                    parentId = playlistId
                )
                if (ok) completedCount++
                val ratio = if (totalCount > 0) completedCount.toFloat() / totalCount else 1f
                _downloadStates.value = _downloadStates.value + (
                    playlistId to DownloadStatus.Progress(ratio, completedCount.toLong(), totalCount.toLong())
                )
            }

            val allSuccess = (completedCount == totalCount && totalCount > 0)
            if (allSuccess) {
                db.playlistDao().updatePlaylistDownloaded(playlistId, true)
                _downloadedParents.value = _downloadedParents.value + "playlist:$playlistId"
                _downloadStates.value = _downloadStates.value + (playlistId to DownloadStatus.Completed)
                Log.i(TAG, "Playlist download completed: ${playlist.title} ($completedCount/$totalCount)")
            } else {
                _downloadStates.value = _downloadStates.value + (playlistId to DownloadStatus.Failed("Downloaded $completedCount/$totalCount tracks. Tap to retry."))
                Log.w(TAG, "Playlist download partial: ${playlist.title} ($completedCount/$totalCount)")
            }
        }
    }

    /**
     * Remove download reference for a song. If no other collections reference this file, delete it from disk.
     */
    suspend fun removeSongDownload(
        songId: String,
        parentType: String,
        parentId: String
    ): Boolean = withContext(Dispatchers.IO) {
        val db = getDb()
        try {
            db.songDownloadDao().removeDownloadReference(songId, parentType, parentId)
            val remainingRefs = db.songDownloadDao().getReferenceCount(songId)
            Log.i(TAG, "Removed reference for song=$songId (parentType=$parentType, parentId=$parentId). Remaining refs: $remainingRefs")

            if (remainingRefs <= 0) {
                val currentPlayingSongId = AudioPlayerManager.playerState.value.currentTrack?.song?.id
                if (songId != currentPlayingSongId) {
                    LocalStorageManager.deleteAudioFile(songId)
                    db.songDao().markSongUnDownloaded(songId)
                    _downloadedSongIds.value = _downloadedSongIds.value - songId
                    Log.i(TAG, "Deleted physical audio file for song=$songId as reference count reached 0")
                } else {
                    Log.i(TAG, "Preserving physical audio file for active playback song=$songId")
                }
            } else {
                Log.i(TAG, "Preserving physical audio file for song=$songId (active in $remainingRefs other collections)")
            }

            _downloadStates.value = _downloadStates.value - songId
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to remove download for song $songId: ${e.message}", e)
            false
        }
    }

    /**
     * Remove download for an entire album. Automatically cleans up unreferenced audio files.
     */
    suspend fun removeAlbumDownload(albumId: String, songs: List<Song> = emptyList()): Boolean = withContext(Dispatchers.IO) {
        val db = getDb()
        try {
            val parentSongIds = db.songDownloadDao().getSongIdsForParent("album", albumId)
            val allTargetIds = (parentSongIds + songs.map { it.id }).distinct()

            db.songDownloadDao().removeParentReferences("album", albumId)
            db.savedAlbumDao().updateSavedAlbumDownloaded(albumId, false)
            db.downloadedCollectionDao().removeCollection("album", albumId)

            val removedIds = mutableListOf<String>()
            val currentPlayingSongId = AudioPlayerManager.playerState.value.currentTrack?.song?.id
            for (songId in allTargetIds) {
                val remaining = db.songDownloadDao().getReferenceCount(songId)
                if (remaining <= 0) {
                    if (songId != currentPlayingSongId) {
                        LocalStorageManager.deleteAudioFile(songId)
                        db.songDao().markSongUnDownloaded(songId)
                        removedIds.add(songId)
                        Log.i(TAG, "Cleaned up orphaned song $songId after album un-download")
                    } else {
                        Log.i(TAG, "Preserving physical audio file for active playback song=$songId")
                    }
                }
            }
            if (removedIds.isNotEmpty()) {
                _downloadedSongIds.value = _downloadedSongIds.value - removedIds.toSet()
            }

            _downloadedParents.value = _downloadedParents.value - "album:$albumId"
            _downloadStates.value = _downloadStates.value - albumId
            Log.i(TAG, "Album $albumId un-downloaded successfully")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to remove album download $albumId: ${e.message}", e)
            false
        }
    }

    /**
     * Remove download for an entire playlist. Automatically cleans up unreferenced audio files.
     */
    suspend fun removePlaylistDownload(playlistId: String, songs: List<Song> = emptyList()): Boolean = withContext(Dispatchers.IO) {
        val db = getDb()
        try {
            val parentSongIds = db.songDownloadDao().getSongIdsForParent("playlist", playlistId)
            val allTargetIds = (parentSongIds + songs.map { it.id }).distinct()

            db.songDownloadDao().removeParentReferences("playlist", playlistId)
            db.playlistDao().updatePlaylistDownloaded(playlistId, false)
            db.downloadedCollectionDao().removeCollection("playlist", playlistId)

            val removedIds = mutableListOf<String>()
            val currentPlayingSongId = AudioPlayerManager.playerState.value.currentTrack?.song?.id
            for (songId in allTargetIds) {
                val remaining = db.songDownloadDao().getReferenceCount(songId)
                if (remaining <= 0) {
                    if (songId != currentPlayingSongId) {
                        LocalStorageManager.deleteAudioFile(songId)
                        db.songDao().markSongUnDownloaded(songId)
                        removedIds.add(songId)
                        Log.i(TAG, "Cleaned up orphaned song $songId after playlist un-download")
                    } else {
                        Log.i(TAG, "Preserving physical audio file for active playback song=$songId")
                    }
                }
            }
            if (removedIds.isNotEmpty()) {
                _downloadedSongIds.value = _downloadedSongIds.value - removedIds.toSet()
            }

            _downloadedParents.value = _downloadedParents.value - "playlist:$playlistId"
            _downloadStates.value = _downloadStates.value - playlistId
            Log.i(TAG, "Playlist $playlistId un-downloaded successfully")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to remove playlist download $playlistId: ${e.message}", e)
            false
        }
    }

    /**
     * Remove download for Liked Songs. Cleans up files and context settings for the current user.
     */
    suspend fun removeLikedDownload(songs: List<Song> = emptyList()): Boolean = withContext(Dispatchers.IO) {
        val db = getDb()
        val userId = currentUserId()
        try {
            val parentSongIds = (db.songDownloadDao().getSongIdsForParent("liked", "liked") +
                (if (userId.isNotBlank()) db.songDownloadDao().getSongIdsForParent("liked", userId) else emptyList())).distinct()
            val allTargetIds = (parentSongIds + songs.map { it.id }).distinct()

            val removedIds = mutableListOf<String>()
            val currentPlayingSongId = AudioPlayerManager.playerState.value.currentTrack?.song?.id
            for (songId in allTargetIds) {
                db.songDownloadDao().removeDownloadReference(songId, "liked", "liked")
                if (userId.isNotBlank()) {
                    db.songDownloadDao().removeDownloadReference(songId, "liked", userId)
                }
                val remaining = db.songDownloadDao().getReferenceCount(songId)
                if (remaining <= 0) {
                    if (songId != currentPlayingSongId) {
                        LocalStorageManager.deleteAudioFile(songId)
                        db.songDao().markSongUnDownloaded(songId)
                        removedIds.add(songId)
                    } else {
                        Log.i(TAG, "Preserving physical audio file for active playback song=$songId")
                    }
                }
            }
            if (removedIds.isNotEmpty()) {
                _downloadedSongIds.value = _downloadedSongIds.value - removedIds.toSet()
            }

            db.songDownloadDao().removeParentReferences("liked", "liked")
            if (userId.isNotBlank()) {
                db.songDownloadDao().removeParentReferences("liked", userId)
            }
            db.downloadedCollectionDao().removeCollection("liked", "liked")
            if (userId.isNotBlank()) {
                db.downloadedCollectionDao().removeCollection("liked", userId)
            }

            db.userContextSettingsDao().saveContextSetting(
                UserContextSettingEntity(
                    user_id = userId,
                    context_id = "downloaded:liked",
                    repeat_mode = "false",
                    updated_at = java.time.Instant.now().toString()
                )
            )

            _downloadedParents.value = _downloadedParents.value - "liked" - "liked:liked" - (if (userId.isNotBlank()) setOf("liked:$userId") else emptySet())
            _downloadStates.value = _downloadStates.value - "liked" - (if (userId.isNotBlank()) setOf(userId) else emptySet())
            Log.i(TAG, "Liked songs un-downloaded successfully")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to remove liked songs download: ${e.message}", e)
            false
        }
    }

    /**
     * Remove download for a Generated Mix.
     */
    suspend fun removeMixDownload(mixId: String, songs: List<Song> = emptyList()): Boolean = withContext(Dispatchers.IO) {
        val db = getDb()
        val userId = currentUserId()
        try {
            val parentSongIds = db.songDownloadDao().getSongIdsForParent("mix", mixId).distinct()
            val allTargetIds = (parentSongIds + songs.map { it.id }).distinct()

            db.songDownloadDao().removeParentReferences("mix", mixId)
            db.downloadedCollectionDao().removeCollection("mix", mixId)

            val removedIds = mutableListOf<String>()
            val currentPlayingSongId = AudioPlayerManager.playerState.value.currentTrack?.song?.id
            for (songId in allTargetIds) {
                db.songDownloadDao().removeDownloadReference(songId, "mix", mixId)
                val remaining = db.songDownloadDao().getReferenceCount(songId)
                if (remaining <= 0) {
                    if (songId != currentPlayingSongId) {
                        LocalStorageManager.deleteAudioFile(songId)
                        db.songDao().markSongUnDownloaded(songId)
                        removedIds.add(songId)
                    } else {
                        Log.i(TAG, "Preserving physical audio file for active playback song=$songId")
                    }
                }
            }
            if (removedIds.isNotEmpty()) {
                _downloadedSongIds.value = _downloadedSongIds.value - removedIds.toSet()
            }

            db.userContextSettingsDao().saveContextSetting(
                UserContextSettingEntity(
                    user_id = userId,
                    context_id = "downloaded:mix:$mixId",
                    repeat_mode = "false",
                    updated_at = java.time.Instant.now().toString()
                )
            )

            _downloadedParents.value = _downloadedParents.value - "mix:$mixId"
            _downloadStates.value = _downloadStates.value - mixId

            val existingMix = db.generatedPlaylistDao().getMixById(mixId)
            if (existingMix != null) {
                db.generatedPlaylistDao().insertMix(existingMix.copy(is_downloaded = false))
            }

            Log.i(TAG, "Mix $mixId un-downloaded successfully")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to remove mix download: ${e.message}", e)
            false
        }
    }

    fun getDownloadedSongsFlow(): Flow<List<SongEntity>> {
        return getDb().songDao().getDownloadedSongs()
    }

    fun getDownloadedAlbumsFlow(): Flow<List<AlbumEntity>> {
        return getDb().savedAlbumDao().getDownloadedAlbums()
    }

    fun getDownloadedPlaylistsFlow(): Flow<List<PlaylistEntity>> {
        return getDb().playlistDao().getDownloadedPlaylists()
    }

    private fun downloadStreamToFile(
        urlString: String,
        targetFile: File,
        isCancelled: () -> Boolean = { false },
        onProgress: (progress: Float, downloaded: Long, total: Long) -> Unit
    ): Boolean {
        val tempFile = File(targetFile.parentFile, "${targetFile.name}.downloading")
        var connection: HttpURLConnection? = null
        var input: InputStream? = null
        var renamed = false

        return try {
            val url = URL(urlString)
            connection = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
            }
            connection.connect()

            if (connection.responseCode !in 200..299) {
                Log.e(TAG, "HTTP error ${connection.responseCode} downloading $urlString")
                return false
            }

            val totalBytes = connection.contentLengthLong
            input = connection.inputStream
            var totalRead = 0L

            tempFile.outputStream().use { output ->
                val buffer = ByteArray(8192)
                var bytesRead: Int

                while (input.read(buffer).also { bytesRead = it } != -1) {
                    if (isCancelled()) {
                        Log.i(TAG, "Download stream cancelled mid-flight for $urlString")
                        return false
                    }
                    output.write(buffer, 0, bytesRead)
                    totalRead += bytesRead
                    val progress = if (totalBytes > 0) totalRead.toFloat() / totalBytes else 0f
                    onProgress(progress, totalRead, totalBytes)
                }
                output.flush()
            }

            if (tempFile.length() == 0L || (totalBytes > 0 && totalRead < totalBytes)) {
                Log.e(TAG, "Incomplete download for $urlString: read $totalRead of $totalBytes bytes")
                return false
            }

            if (targetFile.exists()) targetFile.delete()
            renamed = tempFile.renameTo(targetFile)
            Log.i(TAG, "Wrote file to ${targetFile.absolutePath} (size: ${targetFile.length()} bytes, renamed: $renamed)")
            renamed
        } catch (e: Exception) {
            Log.e(TAG, "Exception during stream download of $urlString: ${e.message}", e)
            false
        } finally {
            if (!renamed && tempFile.exists()) {
                try { tempFile.delete() } catch (_: Exception) {}
            }
            try { input?.close() } catch (_: Exception) {}
            try { connection?.disconnect() } catch (_: Exception) {}
        }
    }

    suspend fun downloadAndSaveImageSuspend(imageKey: String, bucket: ImageBucket): File? = withContext(Dispatchers.IO) {
        if (imageKey.isBlank()) return@withContext null

        val existing = LocalStorageManager.findExistingDownloadedImageFile(bucket, imageKey)
        if (existing != null) return@withContext existing

        if (!NetworkMonitor.isCurrentlyOnline()) return@withContext null

        return@withContext try {
            val imageUrl = if (imageKey.startsWith("http://") || imageKey.startsWith("https://")) {
                imageKey
            } else {
                val relativeKey = LocalStorageManager.extractRelativeKey(bucket, imageKey)
                Supabase.client.storage.from(bucket.bucketName).publicUrl(relativeKey)
            }

            val imageFile = LocalStorageManager.getScopedImageFile(bucket, imageKey)
            val ok = downloadStreamToFile(imageUrl, imageFile) { _, _, _ -> }
            if (ok && imageFile.exists() && imageFile.length() > 0) imageFile else null
        } catch (e: Exception) {
            Log.w(TAG, "Failed to download image $imageKey (${bucket.bucketName}): ${e.message}")
            null
        }
    }

    fun downloadAndSaveImage(imageKey: String, bucket: String) {
        val imageBucket = ImageBucket.fromBucketName(bucket)
        if (LocalStorageManager.isImageDownloaded(imageBucket, imageKey)) return

        scope.launch {
            downloadAndSaveImageSuspend(imageKey, imageBucket)
        }
    }

    private suspend fun backfillMissingDownloadedArtwork(db: MuseBuzzDatabase) {
        if (!NetworkMonitor.isCurrentlyOnline()) return
        try {
            // 1. Backfill album & artist artwork for all downloaded songs
            val downloadedSongs = db.songDao().getDownloadedSongs().first()
            val albumIds = downloadedSongs.mapNotNull { it.album_id }.distinct()
            if (albumIds.isNotEmpty()) {
                val albums = db.albumDao().getAlbumsByIds(albumIds)
                for (album in albums) {
                    album.image_path?.takeIf { it.isNotBlank() }?.let { imgPath ->
                        val saved = downloadAndSaveImageSuspend(imgPath, ImageBucket.ALBUMS)
                        if (saved != null && album.local_image_path != saved.absolutePath) {
                            db.albumDao().insertAlbum(album.copy(local_image_path = saved.absolutePath))
                        }
                    }
                }
                val artistIds = albums.mapNotNull { it.artist_id }.distinct()
                if (artistIds.isNotEmpty()) {
                    val artists = db.artistDao().getArtistsByIds(artistIds)
                    for (artist in artists) {
                        artist.image_path?.takeIf { it.isNotBlank() }?.let { imgPath ->
                            val saved = downloadAndSaveImageSuspend(imgPath, ImageBucket.ARTISTS)
                            if (saved != null && artist.local_image_path != saved.absolutePath) {
                                db.artistDao().insertArtist(artist.copy(local_image_path = saved.absolutePath))
                            }
                        }
                    }
                }
            }

            // 2. Backfill downloaded playlists cover art
            val downloadedPlaylists = db.playlistDao().getDownloadedPlaylists().first()
            for (pl in downloadedPlaylists) {
                pl.image_path?.takeIf { it.isNotBlank() }?.let { imgPath ->
                    val saved = downloadAndSaveImageSuspend(imgPath, ImageBucket.PLAYLISTS)
                    if (saved != null && pl.local_image_path != saved.absolutePath) {
                        db.playlistDao().insertPlaylist(pl.copy(local_image_path = saved.absolutePath))
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error backfilling downloaded artwork: ${e.message}")
        }
    }

    /**
     * Proactively sync all downloaded collections (liked songs, playlists, albums, mixes).
     * If on Wi-Fi (or if cellular downloads are allowed), any missing tracks are queued and downloaded.
     */
    suspend fun syncDownloadedCollections() = withContext(Dispatchers.IO) {
        if (!NetworkMonitor.canDownloadNow(appContext)) {
            Log.d(TAG, "Sync downloaded collections skipped: Not allowed on current network")
            return@withContext
        }

        val db = database ?: return@withContext
        val userId = currentUserId()

        try {
            // 1. Sync Liked Songs if downloaded
            val isLikedDownloaded = isParentDownloaded("liked", "liked")
            if (isLikedDownloaded) {
                val likedEntities = db.likedSongDao().getLikedSongs().first().distinctBy { it.id }
                val missingEntities = likedEntities.filter { !LocalStorageManager.isAudioDownloaded(it.id) }
                if (missingEntities.isNotEmpty()) {
                    var completed = likedEntities.size - missingEntities.size
                    val total = likedEntities.size
                    _downloadStates.value = _downloadStates.value + (
                        "liked" to DownloadStatus.Syncing("Syncing ($completed/$total)...", completed.toFloat() / total)
                    )
                    // Mark all missing songs as Queued so individual rows display the queue indicator immediately
                    val queuedMap = missingEntities.associate { it.id to DownloadStatus.Queued }
                    _downloadStates.value = _downloadStates.value + queuedMap

                    for (entity in missingEntities) {
                        val s = Song(
                            id = entity.id,
                            title = entity.title,
                            durationSeconds = entity.duration_seconds,
                            albumId = entity.album_id,
                            songPath = entity.song_path,
                            language = entity.language,
                            lyricsSnippet = entity.lyrics_snippet,
                            createdAt = entity.created_at
                        )
                        val ok = downloadSongInternal(s, "liked", "liked")
                        if (ok) completed++
                        _downloadStates.value = _downloadStates.value + (
                            "liked" to DownloadStatus.Syncing("Syncing ($completed/$total)...", completed.toFloat() / total)
                        )
                    }
                    if (completed == total) {
                        _downloadStates.value = _downloadStates.value + ("liked" to DownloadStatus.Completed)
                    } else {
                        _downloadStates.value = _downloadStates.value + ("liked" to DownloadStatus.Failed("Downloaded $completed/$total tracks. Tap to retry."))
                    }
                } else {
                    _downloadStates.value = _downloadStates.value + ("liked" to DownloadStatus.Completed)
                }
            }

            // 2. Sync Downloaded Playlists
            val downloadedPlaylists = db.playlistDao().getDownloadedPlaylists().first().distinctBy { it.id }
            for (pl in downloadedPlaylists) {
                val plEntities = db.playlistDao().getSongsForPlaylistOnce(pl.id)
                val missingEntities = plEntities.filter { !LocalStorageManager.isAudioDownloaded(it.id) }
                if (missingEntities.isNotEmpty()) {
                    var completed = plEntities.size - missingEntities.size
                    val total = plEntities.size
                    _downloadStates.value = _downloadStates.value + (
                        pl.id to DownloadStatus.Syncing("Syncing ($completed/$total)...", completed.toFloat() / total)
                    )
                    val queuedMap = missingEntities.associate { it.id to DownloadStatus.Queued }
                    _downloadStates.value = _downloadStates.value + queuedMap

                    for (entity in missingEntities) {
                        val s = Song(
                            id = entity.id,
                            title = entity.title,
                            durationSeconds = entity.duration_seconds,
                            albumId = entity.album_id,
                            songPath = entity.song_path,
                            language = entity.language,
                            lyricsSnippet = entity.lyrics_snippet,
                            createdAt = entity.created_at
                        )
                        val ok = downloadSongInternal(s, "playlist", pl.id)
                        if (ok) completed++
                        _downloadStates.value = _downloadStates.value + (
                            pl.id to DownloadStatus.Syncing("Syncing ($completed/$total)...", completed.toFloat() / total)
                        )
                    }
                    if (completed == total) {
                        _downloadStates.value = _downloadStates.value + (pl.id to DownloadStatus.Completed)
                    } else {
                        _downloadStates.value = _downloadStates.value + (pl.id to DownloadStatus.Failed("Downloaded $completed/$total tracks. Tap to retry."))
                    }
                } else {
                    _downloadStates.value = _downloadStates.value + (pl.id to DownloadStatus.Completed)
                }
            }

            // 3. Sync Downloaded Albums
            val downloadedAlbums = db.savedAlbumDao().getDownloadedAlbums().first().distinctBy { it.id }
            for (alb in downloadedAlbums) {
                val albEntities = db.songDao().getSongsByAlbumId(alb.id)
                val missingEntities = albEntities.filter { !LocalStorageManager.isAudioDownloaded(it.id) }
                if (missingEntities.isNotEmpty()) {
                    var completed = albEntities.size - missingEntities.size
                    val total = albEntities.size
                    _downloadStates.value = _downloadStates.value + (
                        alb.id to DownloadStatus.Syncing("Syncing ($completed/$total)...", completed.toFloat() / total)
                    )
                    val queuedMap = missingEntities.associate { it.id to DownloadStatus.Queued }
                    _downloadStates.value = _downloadStates.value + queuedMap

                    for (entity in missingEntities) {
                        val s = Song(
                            id = entity.id,
                            title = entity.title,
                            durationSeconds = entity.duration_seconds,
                            albumId = entity.album_id,
                            songPath = entity.song_path,
                            language = entity.language,
                            lyricsSnippet = entity.lyrics_snippet,
                            createdAt = entity.created_at
                        )
                        val ok = downloadSongInternal(s, "album", alb.id)
                        if (ok) completed++
                        _downloadStates.value = _downloadStates.value + (
                            alb.id to DownloadStatus.Syncing("Syncing ($completed/$total)...", completed.toFloat() / total)
                        )
                    }
                    if (completed == total) {
                        _downloadStates.value = _downloadStates.value + (alb.id to DownloadStatus.Completed)
                    } else {
                        _downloadStates.value = _downloadStates.value + (alb.id to DownloadStatus.Failed("Downloaded $completed/$total tracks. Tap to retry."))
                    }
                } else {
                    _downloadStates.value = _downloadStates.value + (alb.id to DownloadStatus.Completed)
                }
            }

            // 4. Backfill any missing artwork files for already-downloaded songs/collections
            backfillMissingDownloadedArtwork(db)
        } catch (e: Exception) {
            Log.w(TAG, "Error during syncDownloadedCollections: ${e.message}")
        }
    }

    data class PendingWifiDownload(
        val parentType: String,
        val parentId: String,
        val songs: List<Song>,
        val artist: Artist? = null,
        val album: Album? = null,
        val playlist: Playlist? = null
    )

    private val _pendingWifiDownloads = java.util.Collections.synchronizedList(mutableListOf<PendingWifiDownload>())

    fun queueForWifi(
        parentType: String,
        parentId: String,
        songs: List<Song>,
        artist: Artist? = null,
        album: Album? = null,
        playlist: Playlist? = null
    ) {
        _downloadStates.value = _downloadStates.value + (parentId to DownloadStatus.WaitingForWifi)
        if (parentType == "liked") {
            _downloadStates.value = _downloadStates.value + ("liked" to DownloadStatus.WaitingForWifi)
        }
        synchronized(_pendingWifiDownloads) {
            _pendingWifiDownloads.removeAll { it.parentId == parentId && it.parentType == parentType }
            _pendingWifiDownloads.add(
                PendingWifiDownload(parentType, parentId, songs, artist, album, playlist)
            )
        }
        Log.i(TAG, "Queued $parentType:$parentId for Wi-Fi download")
    }

    fun isWaitingForWifi(parentId: String): Boolean {
        return _downloadStates.value[parentId] is DownloadStatus.WaitingForWifi ||
               (parentId == "liked" && _downloadStates.value["liked"] is DownloadStatus.WaitingForWifi)
    }

    fun resumeWifiDownloadsIfConnected() {
        val ctx = appContext ?: return
        if (!NetworkMonitor.canDownloadNow(ctx)) return

        val pending = synchronized(_pendingWifiDownloads) {
            val list = _pendingWifiDownloads.toList()
            _pendingWifiDownloads.clear()
            list
        }

        if (pending.isNotEmpty()) {
            Log.i(TAG, "Resuming ${pending.size} pending Wi-Fi downloads...")
            for (item in pending) {
                toggleParentDownload(
                    parentType = item.parentType,
                    parentId = item.parentId,
                    songs = item.songs,
                    artist = item.artist,
                    album = item.album,
                    playlist = item.playlist
                )
            }
        }
    }
}
