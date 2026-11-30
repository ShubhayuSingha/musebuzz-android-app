package com.musebuzz.app.data.local

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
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
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.musebuzz.app.R
import com.musebuzz.app.data.Supabase
import io.github.jan.supabase.auth.auth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

class PlaybackSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        private const val TAG = "PlaybackSyncWorker"
        const val WORK_NAME = "musebuzz_playback_sync_work"
        private const val CHANNEL_ID = "musebuzz_playback_sync"
        private const val NOTIFICATION_ID = 4102

        fun enqueue(context: Context) {
            try {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()

                val request = OneTimeWorkRequestBuilder<PlaybackSyncWorker>()
                    .setConstraints(constraints)
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                    .build()

                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request)

                Log.i(TAG, "Enqueued expedited PlaybackSyncWorker")
            } catch (e: Exception) {
                Log.w(TAG, "Failed to enqueue PlaybackSyncWorker: ${e.message}")
            }
        }

        fun cancel(context: Context) {
            try {
                WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_NAME)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to cancel PlaybackSyncWorker: ${e.message}")
            }
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Playback Sync",
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }

        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("MuseBuzz")
            .setContentText("Syncing playback state...")
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setSilent(true)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            // Ensure singletons are initialized when OS starts a fresh process for this Worker
            LocalStorageManager.init(applicationContext)
            SyncManager.init(applicationContext)
            NetworkMonitor.init(applicationContext)

            // Wait for Supabase SDK to load persisted session from disk
            Supabase.client.auth.awaitInitialization()

            val user = Supabase.client.auth.currentUserOrNull()
            if (user == null) {
                val hasSession = Supabase.client.auth.currentSessionOrNull() != null
                return@withContext if (!hasSession) {
                    Log.i(TAG, "No authenticated session; skipping background playback sync")
                    Result.success()
                } else {
                    Log.w(TAG, "Auth session not ready yet; retrying PlaybackSyncWorker")
                    Result.retry()
                }
            }

            // Guard single-user boundary: never upload if local active user mismatches
            val savedLocalUserId = LocalStorageManager.getActiveLocalUserId(applicationContext)
            if (savedLocalUserId != null && savedLocalUserId != user.id) {
                Log.w(TAG, "User mismatch in PlaybackSyncWorker (local=$savedLocalUserId, auth=${user.id}); clearing outbox")
                PlaybackOutboxStore.clearAll(applicationContext)
                return@withContext Result.success()
            }

            val success = SyncManager.flushAll(includeRemotePull = false)
            if (success) {
                Log.i(TAG, "PlaybackSyncWorker finished successfully")
                Result.success()
            } else {
                Log.w(TAG, "PlaybackSyncWorker did not complete sync; scheduling retry")
                Result.retry()
            }
        } catch (e: Exception) {
            Log.e(TAG, "PlaybackSyncWorker failed: ${e.message}", e)
            Result.retry()
        }
    }
}
