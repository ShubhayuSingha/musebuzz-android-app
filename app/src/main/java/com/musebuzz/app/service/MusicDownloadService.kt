package com.musebuzz.app.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.musebuzz.app.MainActivity
import com.musebuzz.app.R
import com.musebuzz.app.data.Supabase
import com.musebuzz.app.data.local.*
import com.musebuzz.app.data.models.Song
import io.github.jan.supabase.postgrest.from
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicBoolean

class MusicDownloadService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var downloadJob: Job? = null
    private val isDownloading = AtomicBoolean(false)

    private val notificationManager by lazy {
        getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START
        Log.i(TAG, "onStartCommand with action: $action")

        when (action) {
            ACTION_START, ACTION_RESUME -> {
                startForegroundServiceIfNeeded()
                triggerDownloadLoop()
            }
            ACTION_STOP -> {
                stopForegroundAndService()
            }
        }

        // START_STICKY ensures that if the system terminates the process under severe memory pressure,
        // it recreates the service when resources are available.
        return START_STICKY
    }

    /**
     * CRITICAL: When the user swipes the app from recents, the system invokes onTaskRemoved.
     * We explicitly do NOT stop downloading, allowing the active foreground download to continue
     * undisturbed, exactly like Spotify, YouTube Music, and Netflix.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        Log.i(TAG, "onTaskRemoved: Activity swiped from recents. DownloadService continues in background.")
    }

    private fun startForegroundServiceIfNeeded() {
        val initialNotification = createNotificationBuilder(
            title = "MuseBuzz Downloads",
            content = "Preparing downloads...",
            indeterminate = true
        ).build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, initialNotification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, initialNotification)
        }
    }

    private fun stopForegroundAndService() {
        isDownloading.set(false)
        downloadJob?.cancel()
        downloadJob = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Music Downloads",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows real-time progress for offline song downloads"
                setShowBadge(false)
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun createNotificationBuilder(
        title: String,
        content: String,
        progress: Int = -1,
        max: Int = -1,
        indeterminate: Boolean = false,
        parentType: String? = null,
        parentId: String? = null,
        isPaused: Boolean = false
    ): NotificationCompat.Builder {
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(content)
            .setOngoing(!isPaused)
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

        // Content Intent: Tapping notification opens app and navigates to the active collection
        val tapIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (!parentType.isNullOrBlank() && !parentId.isNullOrBlank()) {
                putExtra("deep_link_type", parentType)
                putExtra("deep_link_id", parentId)
            }
        }
        val pendingContentIntent = PendingIntent.getActivity(
            this,
            2001,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        builder.setContentIntent(pendingContentIntent)

        if (indeterminate) {
            builder.setProgress(100, 0, true)
        } else if (max > 0) {
            builder.setProgress(max, progress, false)
        }

        return builder
    }

    private fun updateNotification(
        title: String,
        content: String,
        progress: Int = -1,
        max: Int = -1,
        indeterminate: Boolean = false,
        parentType: String? = null,
        parentId: String? = null
    ) {
        try {
            val notification = createNotificationBuilder(
                title = title,
                content = content,
                progress = progress,
                max = max,
                indeterminate = indeterminate,
                parentType = parentType,
                parentId = parentId,
                isPaused = false
            ).build()
            notificationManager.notify(NOTIFICATION_ID, notification)
        } catch (e: Exception) {
            Log.w(TAG, "Failed updating notification: ${e.message}")
        }
    }

    private suspend fun resolveCollectionTitle(
        db: MuseBuzzDatabase,
        parentType: String,
        parentId: String
    ): String {
        return when (parentType.lowercase()) {
            "liked" -> "Liked Songs"
            "album" -> db.albumDao().getAlbumById(parentId)?.title ?: "Album"
            "playlist" -> db.playlistDao().getPlaylistById(parentId)?.title ?: "Playlist"
            "mix" -> db.generatedPlaylistDao().getMixById(parentId)?.title ?: "Mix"
            else -> "Collection"
        }
    }

    private fun triggerDownloadLoop() {
        if (downloadJob?.isActive == true) return

        downloadJob = serviceScope.launch {
            DownloadManager.init(applicationContext)
            val db = MuseBuzzDatabase.getInstance(applicationContext)
            val queueDao = db.downloadQueueDao()

            isDownloading.set(true)
            queueDao.resetDownloadingToQueued()

            var totalCompletedInSession = 0

            while (isActive) {
                // 1. Network / Cellular checking
                if (!NetworkMonitor.isCurrentlyOnline()) {
                    Log.i(TAG, "Network offline. Waiting for connection...")
                    updateNotification(
                        title = "MuseBuzz",
                        content = "Download paused • Waiting for internet connection...",
                        indeterminate = true
                    )
                    while (!NetworkMonitor.isCurrentlyOnline() && isActive) {
                        delay(2000)
                    }
                } else if (NetworkMonitor.isCurrentlyCellular() && !NetworkMonitor.isCellularDownloadsAllowed(applicationContext)) {
                    Log.i(TAG, "Cellular restricted. Waiting for Wi-Fi...")
                    updateNotification(
                        title = "MuseBuzz",
                        content = "Download paused • Waiting for Wi-Fi...",
                        indeterminate = true
                    )
                    while (NetworkMonitor.isCurrentlyCellular() && !NetworkMonitor.isCellularDownloadsAllowed(applicationContext) && isActive) {
                        if (NetworkMonitor.isCurrentlyWifi() || !NetworkMonitor.isCurrentlyOnline()) break
                        delay(2000)
                    }
                    continue
                }

                var nextItem = queueDao.getNextQueuedItem()
                if (nextItem == null) {
                    // Give a brief window (up to 3 seconds) for the background insertion to enqueue items
                    var waitAttempts = 0
                    while (nextItem == null && waitAttempts < 6 && isActive) {
                        delay(500)
                        waitAttempts++
                        nextItem = queueDao.getNextQueuedItem()
                    }
                    if (nextItem == null) {
                        Log.i(TAG, "No more items queued in download_queue.")
                        break
                    }
                }

                val songId = nextItem.song_id
                val parentType = nextItem.parent_type
                val parentId = nextItem.parent_id

                // Check authoritative database state (not just in-memory set) to avoid dropping queue on cold-starts
                val col = db.downloadedCollectionDao().getCollectionByParent(parentType, parentId)
                val isCollectionActive = col != null || DownloadManager.isParentDownloaded(parentType, parentId)
                if (!isCollectionActive) {
                    Log.i(TAG, "Parent $parentType:$parentId was cancelled. Discarding song $songId")
                    queueDao.remove(songId, parentType, parentId)
                    if (!queueDao.hasAnyPendingEntryForSong(songId) && !LocalStorageManager.isAudioDownloaded(songId)) {
                        DownloadManager.updateSongState(songId, DownloadStatus.Idle)
                    }
                    continue
                }

                // Check if collection is paused
                if (col?.status == "PAUSED") {
                    Log.i(TAG, "Parent $parentType:$parentId is PAUSED. Pausing song $songId")
                    queueDao.updateStatus(songId, parentType, parentId, "PAUSED")
                    continue
                }

                // Check collection membership before starting download (in case user removed song while queued)
                if (!DownloadManager.isSongStillInCollectionAndQueued(songId, parentType, parentId)) {
                    Log.i(TAG, "Song $songId was removed from $parentType:$parentId before download. Discarding queue entry.")
                    queueDao.remove(songId, parentType, parentId)
                    if (!queueDao.hasAnyPendingEntryForSong(songId) && !LocalStorageManager.isAudioDownloaded(songId)) {
                        DownloadManager.updateSongState(songId, DownloadStatus.Idle)
                    }
                    continue
                }

                // Single source of truth calculation: parentTotal & parentDone
                val remainingInQueue = queueDao.getRemainingCountForParent(parentType, parentId)
                val parentTotal = if (col != null && col.total_songs > 0) col.total_songs else (totalCompletedInSession + remainingInQueue)
                val parentDone = (parentTotal - remainingInQueue).coerceAtLeast(0)

                queueDao.updateStatus(songId, parentType, parentId, "DOWNLOADING")
                DownloadManager.updateSongState(songId, DownloadStatus.Progress(0f, 0L, 0L))

                try {
                    var song = db.songDao().getSongById(songId)?.let {
                        Song(
                            id = it.id,
                            title = it.title,
                            durationSeconds = it.duration_seconds,
                            albumId = it.album_id,
                            songPath = it.song_path,
                            language = it.language,
                            lyricsSnippet = it.lyrics_snippet,
                            createdAt = it.created_at
                        )
                    }

                    if (song == null && NetworkMonitor.isCurrentlyOnline()) {
                        try {
                            song = Supabase.client.from("songs").select {
                                filter { eq("id", songId) }
                            }.decodeSingleOrNull<Song>()
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed resolving metadata for song $songId: ${e.message}")
                        }
                    }

                    if (song == null) {
                        queueDao.updateStatus(songId, parentType, parentId, "FAILED", "Metadata unavailable")
                        DownloadManager.updateSongState(songId, DownloadStatus.Failed("Metadata unavailable"))
                        continue
                    }

                    val songTitle = song.title?.ifBlank { "track" } ?: "track"
                    val collectionTitle = resolveCollectionTitle(db, parentType, parentId)

                    val activeCollections = db.downloadedCollectionDao().getAllCollections().filter { it.status in listOf("DOWNLOADING", "PAUSED") }
                    val extraQueueNotice = if (activeCollections.size > 1) {
                        " • ${activeCollections.size} collections queued"
                    } else ""

                    val progressText = if (parentTotal > 0) {
                        "Downloading $collectionTitle ($parentDone/$parentTotal)$extraQueueNotice"
                    } else {
                        "Downloading $collectionTitle • $songTitle"
                    }

                    updateNotification(
                        title = "MuseBuzz Downloads",
                        content = progressText,
                        progress = parentDone,
                        max = parentTotal.coerceAtLeast(1),
                        parentType = parentType,
                        parentId = parentId
                    )

                    // Execute download with automatic retries on transient network/socket glitches
                    var success = false
                    var attempts = 0
                    while (!success && attempts < 3 && isActive) {
                        val currentColCheck = db.downloadedCollectionDao().getCollectionByParent(parentType, parentId)
                        if (currentColCheck?.status == "PAUSED" ||
                            !DownloadManager.isSongStillInCollectionAndQueued(songId, parentType, parentId)
                        ) {
                            break
                        }
                        attempts++
                        try {
                            success = DownloadManager.downloadSongInternal(song, parentType, parentId)
                            if (!success && attempts < 3) {
                                val afterCol = db.downloadedCollectionDao().getCollectionByParent(parentType, parentId)
                                if (afterCol?.status == "PAUSED" ||
                                    !DownloadManager.isSongStillInCollectionAndQueued(songId, parentType, parentId)
                                ) {
                                    break
                                }
                                delay(1000)
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "Download attempt $attempts failed for ${song.title}: ${e.message}")
                            if (attempts < 3) delay(1000) else throw e
                        }
                    }

                    val currentCol = db.downloadedCollectionDao().getCollectionByParent(parentType, parentId)
                    if (currentCol?.status == "PAUSED") {
                        Log.i(TAG, "Parent $parentType:$parentId paused mid-download for $songId")
                        queueDao.updateStatus(songId, parentType, parentId, "PAUSED")
                        continue
                    }

                    val stillActive = currentCol != null || DownloadManager.isParentDownloaded(parentType, parentId)
                    if (!stillActive || !DownloadManager.isSongStillInCollectionAndQueued(songId, parentType, parentId)) {
                        Log.i(TAG, "Song $songId or parent $parentType:$parentId removed/cancelled mid-download. Discarding queue entry.")
                        queueDao.remove(songId, parentType, parentId)
                        if (!queueDao.hasAnyPendingEntryForSong(songId) && !LocalStorageManager.isAudioDownloaded(songId)) {
                            DownloadManager.updateSongState(songId, DownloadStatus.Idle)
                        }
                        continue
                    }

                    if (success) {
                        queueDao.updateStatus(songId, parentType, parentId, "COMPLETED")
                        DownloadManager.updateSongState(songId, DownloadStatus.Completed)
                        totalCompletedInSession++
                    } else {
                        queueDao.updateStatus(songId, parentType, parentId, "FAILED", "Stream error")
                        DownloadManager.updateSongState(songId, DownloadStatus.Failed("Download failed"))
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error downloading song $songId: ${e.message}", e)
                    val errCol = db.downloadedCollectionDao().getCollectionByParent(parentType, parentId)
                    if (errCol?.status == "PAUSED") {
                        queueDao.updateStatus(songId, parentType, parentId, "PAUSED")
                    } else if (!DownloadManager.isSongStillInCollectionAndQueued(songId, parentType, parentId)) {
                        queueDao.remove(songId, parentType, parentId)
                        if (!queueDao.hasAnyPendingEntryForSong(songId) && !LocalStorageManager.isAudioDownloaded(songId)) {
                            DownloadManager.updateSongState(songId, DownloadStatus.Idle)
                        }
                    } else {
                        queueDao.updateStatus(songId, parentType, parentId, "FAILED", e.message)
                        DownloadManager.updateSongState(songId, DownloadStatus.Failed(e.message ?: "Download error"))
                    }
                }

                val endCol = db.downloadedCollectionDao().getCollectionByParent(parentType, parentId)
                if (endCol != null || DownloadManager.isParentDownloaded(parentType, parentId)) {
                    DownloadManager.updateParentSyncProgress(parentType, parentId)
                }
            }

            queueDao.clearCompleted()
            Log.i(TAG, "Finished processing queued downloads loop.")

            // Check if there are paused collections to leave a persistent paused notification
            val pausedCol = db.downloadedCollectionDao().getAllCollections().firstOrNull { it.status == "PAUSED" }
            if (pausedCol != null) {
                val pTitle = resolveCollectionTitle(db, pausedCol.parent_type, pausedCol.parent_id)
                val remaining = db.downloadQueueDao().getRemainingCountForParent(pausedCol.parent_type, pausedCol.parent_id)
                val total = pausedCol.total_songs
                val done = (total - remaining).coerceAtLeast(0)
                val pausedNotification = createNotificationBuilder(
                    title = "MuseBuzz Downloads",
                    content = "Download Paused • $pTitle ($done/$total)",
                    progress = done,
                    max = total.coerceAtLeast(1),
                    parentType = pausedCol.parent_type,
                    parentId = pausedCol.parent_id,
                    isPaused = true
                ).build()
                stopForeground(STOP_FOREGROUND_DETACH)
                notificationManager.notify(NOTIFICATION_ID, pausedNotification)
            } else {
                stopForeground(STOP_FOREGROUND_REMOVE)
                notificationManager.cancel(NOTIFICATION_ID)
            }

            isDownloading.set(false)
            stopSelf()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        Log.i(TAG, "MusicDownloadService destroyed")
        serviceScope.cancel()
    }

    companion object {
        private const val TAG = "MusicDownloadService"
        private const val CHANNEL_ID = "musebuzz_downloads_channel"
        const val NOTIFICATION_ID = 2001

        const val ACTION_START = "com.musebuzz.app.service.ACTION_START_DOWNLOAD"
        const val ACTION_RESUME = "com.musebuzz.app.service.ACTION_RESUME_DOWNLOAD"
        const val ACTION_STOP = "com.musebuzz.app.service.ACTION_STOP_DOWNLOAD"

        fun start(context: Context) {
            val intent = Intent(context, MusicDownloadService::class.java).apply {
                action = ACTION_START
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                Log.e(TAG, "Failed starting MusicDownloadService: ${e.message}")
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, MusicDownloadService::class.java).apply {
                action = ACTION_STOP
            }
            try {
                context.startService(intent)
            } catch (e: Exception) {
                Log.e(TAG, "Failed stopping MusicDownloadService: ${e.message}")
            }
        }
    }
}
