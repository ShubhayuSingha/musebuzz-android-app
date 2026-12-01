package com.musebuzz.app.data.local

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.musebuzz.app.MainActivity
import com.musebuzz.app.R
import com.musebuzz.app.data.Supabase
import com.musebuzz.app.data.models.Song
import io.github.jan.supabase.postgrest.from
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

class DownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val notificationManager =
        applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    init {
        createNotificationChannel()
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
        val builder = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(content)
            .setOngoing(!isPaused)
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

        // 1. Content Intent: Tapping notification opens app and navigates to the downloading/paused collection
        val tapIntent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (!parentType.isNullOrBlank() && !parentId.isNullOrBlank()) {
                putExtra("deep_link_type", parentType)
                putExtra("deep_link_id", parentId)
            }
        }
        val pendingContentIntent = PendingIntent.getActivity(
            applicationContext,
            2001,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        builder.setContentIntent(pendingContentIntent)

        // 2. Action Buttons
        if (isPaused) {
            val resumeIntent = Intent(applicationContext, DownloadActionReceiver::class.java).apply {
                action = DownloadActionReceiver.ACTION_RESUME
                putExtra(DownloadActionReceiver.EXTRA_PARENT_TYPE, parentType)
                putExtra(DownloadActionReceiver.EXTRA_PARENT_ID, parentId)
            }
            val resumePendingIntent = PendingIntent.getBroadcast(
                applicationContext,
                2002,
                resumeIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(android.R.drawable.ic_media_play, "Resume", resumePendingIntent)

            val cancelIntent = Intent(applicationContext, DownloadActionReceiver::class.java).apply {
                action = DownloadActionReceiver.ACTION_CANCEL
                putExtra(DownloadActionReceiver.EXTRA_PARENT_TYPE, parentType)
                putExtra(DownloadActionReceiver.EXTRA_PARENT_ID, parentId)
            }
            val cancelPendingIntent = PendingIntent.getBroadcast(
                applicationContext,
                2003,
                cancelIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelPendingIntent)
        } else if (!parentType.isNullOrBlank() && !parentId.isNullOrBlank()) {
            val pauseIntent = Intent(applicationContext, DownloadActionReceiver::class.java).apply {
                action = DownloadActionReceiver.ACTION_PAUSE
                putExtra(DownloadActionReceiver.EXTRA_PARENT_TYPE, parentType)
                putExtra(DownloadActionReceiver.EXTRA_PARENT_ID, parentId)
            }
            val pausePendingIntent = PendingIntent.getBroadcast(
                applicationContext,
                2004,
                pauseIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(android.R.drawable.ic_media_pause, "Pause", pausePendingIntent)
        }

        if (indeterminate) {
            builder.setProgress(100, 0, true)
        } else if (max > 0) {
            builder.setProgress(max, progress, false)
        }

        return builder
    }

    private fun createForegroundInfo(
        title: String,
        content: String,
        progress: Int = -1,
        max: Int = -1,
        indeterminate: Boolean = false,
        parentType: String? = null,
        parentId: String? = null
    ): ForegroundInfo {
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

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private suspend fun updateNotification(
        title: String,
        content: String,
        progress: Int = -1,
        max: Int = -1,
        indeterminate: Boolean = false,
        parentType: String? = null,
        parentId: String? = null
    ) {
        try {
            setForeground(createForegroundInfo(title, content, progress, max, indeterminate, parentType, parentId))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to setForeground notification: ${e.message}")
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

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val db = MuseBuzzDatabase.getInstance(applicationContext)
        val queueDao = db.downloadQueueDao()

        Log.i(TAG, "DownloadWorker started processing queue in foreground...")
        updateNotification(
            title = "MuseBuzz",
            content = "Preparing downloads...",
            indeterminate = true
        )

        queueDao.resetDownloadingToQueued()

        var totalCompletedInSession = 0

        try {
            while (true) {
                if (isStopped) {
                    Log.i(TAG, "DownloadWorker stopped by system constraints or cancellation")
                    return@withContext Result.retry()
                }

                // 1. Check network availability and cellular data policy
                if (!NetworkMonitor.isCurrentlyOnline()) {
                    Log.i(TAG, "Internet disconnected. Waiting for connection...")
                    updateNotification(
                        title = "MuseBuzz",
                        content = "Download paused • Waiting for internet connection...",
                        indeterminate = true
                    )
                    while (!NetworkMonitor.isCurrentlyOnline()) {
                        if (isStopped) return@withContext Result.retry()
                        delay(2000)
                    }
                } else if (NetworkMonitor.isCurrentlyCellular() && !NetworkMonitor.isCellularDownloadsAllowed(applicationContext)) {
                    Log.i(TAG, "On cellular data without permission. Waiting for Wi-Fi...")
                    updateNotification(
                        title = "MuseBuzz",
                        content = "Download paused • Waiting for Wi-Fi...",
                        indeterminate = true
                    )
                    while (NetworkMonitor.isCurrentlyCellular() && !NetworkMonitor.isCellularDownloadsAllowed(applicationContext)) {
                        if (isStopped) return@withContext Result.retry()
                        if (NetworkMonitor.isCurrentlyWifi() || !NetworkMonitor.isCurrentlyOnline()) break
                        delay(2000)
                    }
                    continue
                }

                val nextItem = queueDao.getNextQueuedItem() ?: break
                val songId = nextItem.song_id
                val parentType = nextItem.parent_type
                val parentId = nextItem.parent_id

                // Check if the parent collection was cancelled while this song was waiting in queue
                if (!DownloadManager.isParentDownloaded(parentType, parentId)) {
                    Log.i(TAG, "Parent $parentType:$parentId was cancelled. Discarding queued song $songId")
                    queueDao.remove(songId, parentType, parentId)
                    if (!queueDao.hasAnyPendingEntryForSong(songId) && !LocalStorageManager.isAudioDownloaded(songId)) {
                        DownloadManager.updateSongState(songId, DownloadStatus.Idle)
                    }
                    continue
                }

                // Check if collection download is paused
                val col = db.downloadedCollectionDao().getCollectionByParent(parentType, parentId)
                if (col?.status == "PAUSED") {
                    Log.i(TAG, "Parent $parentType:$parentId is PAUSED. Pausing queued item $songId")
                    queueDao.updateStatus(songId, parentType, parentId, "PAUSED")
                    continue
                }

                if (!DownloadManager.isSongStillInCollectionAndQueued(songId, parentType, parentId)) {
                    Log.i(TAG, "Song $songId was removed from $parentType:$parentId before download. Discarding.")
                    queueDao.remove(songId, parentType, parentId)
                    if (!queueDao.hasAnyPendingEntryForSong(songId) && !LocalStorageManager.isAudioDownloaded(songId)) {
                        DownloadManager.updateSongState(songId, DownloadStatus.Idle)
                    }
                    continue
                }

                // Calculate overall progress across queued items
                val remainingInQueue = queueDao.getRemainingCountForParent(parentType, parentId)
                val parentTotal = col?.total_songs ?: (totalCompletedInSession + remainingInQueue)
                val parentDone = (parentTotal - remainingInQueue).coerceAtLeast(totalCompletedInSession)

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
                            val remote = Supabase.client.from("songs").select {
                                filter { eq("id", songId) }
                            }.decodeSingleOrNull<Song>()
                            song = remote
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed resolving remote song metadata for $songId: ${e.message}")
                        }
                    }

                    if (song == null) {
                        queueDao.updateStatus(songId, parentType, parentId, "FAILED", "Metadata unavailable")
                        DownloadManager.updateSongState(songId, DownloadStatus.Failed("Metadata unavailable"))
                        continue
                    }

                    val songTitle = song.title?.ifBlank { "track" } ?: "track"
                    val collectionTitle = resolveCollectionTitle(db, parentType, parentId)

                    // Multi-collection queue summary
                    val activeCollections = db.downloadedCollectionDao().getAllCollections().filter { it.status in listOf("DOWNLOADING", "PAUSED") }
                    val extraQueueNotice = if (activeCollections.size > 1) {
                        " • ${activeCollections.size} collections queued"
                    } else {
                        ""
                    }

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

                    val success = DownloadManager.downloadSongInternal(song, parentType, parentId)
                    val endCol = db.downloadedCollectionDao().getCollectionByParent(parentType, parentId)
                    if (endCol?.status == "PAUSED") {
                        queueDao.updateStatus(songId, parentType, parentId, "PAUSED")
                        continue
                    }
                    if (!DownloadManager.isParentDownloaded(parentType, parentId) ||
                        !DownloadManager.isSongStillInCollectionAndQueued(songId, parentType, parentId)
                    ) {
                        Log.i(TAG, "Parent or song $songId removed/cancelled during download. Discarding.")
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
                    Log.e(TAG, "DownloadWorker failed on song $songId: ${e.message}", e)
                    queueDao.updateStatus(songId, parentType, parentId, "FAILED", e.message)
                    DownloadManager.updateSongState(songId, DownloadStatus.Failed(e.message ?: "Download error"))
                }

                if (DownloadManager.isParentDownloaded(parentType, parentId)) {
                    DownloadManager.updateParentSyncProgress(parentType, parentId)
                }
            }
        } finally {
            if (isStopped) {
                withContext(NonCancellable) {
                    try {
                        val pausedCol = db.downloadedCollectionDao().getAllCollections().firstOrNull { it.status in listOf("DOWNLOADING", "PAUSED") }
                        if (pausedCol != null) {
                            db.downloadedCollectionDao().updateStatus(pausedCol.parent_type, pausedCol.parent_id, "PAUSED")
                            db.downloadQueueDao().pauseQueueForParent(pausedCol.parent_type, pausedCol.parent_id)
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
                            notificationManager.notify(NOTIFICATION_ID, pausedNotification)
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed posting paused notification in finally: ${e.message}")
                    }
                }
            }
        }

        queueDao.clearCompleted()
        Log.i(TAG, "DownloadWorker finished all active queued items.")

        // Check if there are remaining paused collections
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
            notificationManager.notify(NOTIFICATION_ID, pausedNotification)
        } else {
            try {
                notificationManager.cancel(NOTIFICATION_ID)
            } catch (_: Exception) {}
        }

        Result.success()
    }

    companion object {
        private const val TAG = "DownloadWorker"
        const val WORK_NAME = "musebuzz_download_worker"
        private const val CHANNEL_ID = "musebuzz_downloads_channel"
        const val NOTIFICATION_ID = 2001

        fun enqueue(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val workRequest = OneTimeWorkRequestBuilder<DownloadWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
                .build()

            WorkManager.getInstance(context)
                .enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, workRequest)
        }
    }
}
