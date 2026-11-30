package com.musebuzz.app.data.local

import android.content.Context
import android.util.Log
import com.musebuzz.app.data.local.entities.ListeningHistoryEntity
import com.musebuzz.app.data.local.entities.PlaybackStateEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Instant

/**
 * Synchronous, crash-safe write-ahead journal backed by SharedPreferences (.commit()).
 *
 * Used strictly so onTaskRemoved() / abrupt process death can persist final playback state
 * and final listening history to flash in ~5 ms before the OS kills the process.
 *
 * Room remains the Single Source of Truth: every sync or session restore first promotes
 * any pending entries from this journal into Room under SyncManager's mutex before reading Room.
 */
object PlaybackOutboxStore {

    private const val TAG = "PlaybackOutboxStore"
    private const val PREFS_NAME = "playback_outbox_pref"
    private const val KEY_PENDING_PLAYBACK = "pending_playback_entry"
    private const val KEY_PENDING_HISTORY = "pending_history_entries"

    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    @Serializable
    data class PendingPlaybackEntry(
        val ownerUserId: String,
        val activeSongId: String,
        val isPlaying: Boolean,
        val progressMs: Int,
        val queueStateJson: String,
        val updatedAtIso: String
    )

    @Serializable
    data class PendingHistoryEntry(
        val id: String,
        val ownerUserId: String,
        val songId: String,
        val contextType: String? = null,
        val playedAt: String,
        val durationListened: Int,
        val skipped: Boolean,
        val completed: Boolean
    )

    fun commitPendingPlayback(context: Context, entry: PendingPlaybackEntry) {
        synchronized(lock) {
            try {
                val encoded = json.encodeToString(entry)
                context.applicationContext
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_PENDING_PLAYBACK, encoded)
                    .commit()
            } catch (e: Exception) {
                Log.w(TAG, "Failed committing pending playback WAL: ${e.message}")
            }
        }
    }

    fun appendPendingHistory(context: Context, entry: PendingHistoryEntry) {
        synchronized(lock) {
            try {
                val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val existingRaw = prefs.getString(KEY_PENDING_HISTORY, null)
                val list = if (!existingRaw.isNullOrBlank()) {
                    runCatching { json.decodeFromString<List<PendingHistoryEntry>>(existingRaw) }
                        .getOrDefault(emptyList())
                        .toMutableList()
                } else {
                    mutableListOf()
                }

                list.removeAll { it.id == entry.id }
                list.add(entry)

                prefs.edit()
                    .putString(KEY_PENDING_HISTORY, json.encodeToString(list))
                    .commit()
            } catch (e: Exception) {
                Log.w(TAG, "Failed committing pending history WAL: ${e.message}")
            }
        }
    }

    fun hasPendingEntries(context: Context): Boolean {
        synchronized(lock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return !prefs.getString(KEY_PENDING_PLAYBACK, null).isNullOrBlank() ||
                !prefs.getString(KEY_PENDING_HISTORY, null).isNullOrBlank()
        }
    }

    /**
     * Atomically promotes unpromoted WAL entries into Room so Room stays the single source of truth.
     * Safe against crashes mid-promotion: entries are only cleared from WAL after Room persists them.
     */
    suspend fun promoteToRoom(
        context: Context,
        db: MuseBuzzDatabase,
        verifiedUserId: String?
    ) {
        val app = context.applicationContext
        val (snapshotPlayback, snapshotHistory) = synchronized(lock) {
            val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val pb = prefs.getString(KEY_PENDING_PLAYBACK, null)?.let { raw ->
                runCatching { json.decodeFromString<PendingPlaybackEntry>(raw) }.getOrNull()
            }
            val hist = prefs.getString(KEY_PENDING_HISTORY, null)?.let { raw ->
                runCatching { json.decodeFromString<List<PendingHistoryEntry>>(raw) }.getOrNull()
            } ?: emptyList()
            pb to hist
        }

        if (snapshotPlayback == null && snapshotHistory.isEmpty()) return

        val fallbackLocalId = LocalStorageManager.getActiveLocalUserId(app) ?: "local_user"

        if (snapshotPlayback != null) {
            val belongsToForeignUser = verifiedUserId != null &&
                snapshotPlayback.ownerUserId.isNotBlank() &&
                snapshotPlayback.ownerUserId != "local_user" &&
                snapshotPlayback.ownerUserId != verifiedUserId

            if (!belongsToForeignUser) {
                val targetUserId = verifiedUserId
                    ?: snapshotPlayback.ownerUserId.takeIf { it.isNotBlank() && it != "local_user" }
                    ?: fallbackLocalId

                val existing = db.playbackStateDao().getPlaybackState()
                val shouldOverwrite = when {
                    existing == null -> true
                    existing.user_id != targetUserId -> true
                    else -> !isBefore(snapshotPlayback.updatedAtIso, existing.updated_at)
                }

                if (shouldOverwrite) {
                    db.playbackStateDao().savePlaybackState(
                        PlaybackStateEntity(
                            user_id = targetUserId,
                            active_song_id = snapshotPlayback.activeSongId,
                            is_playing = snapshotPlayback.isPlaying,
                            progress_ms = snapshotPlayback.progressMs,
                            queue_state = snapshotPlayback.queueStateJson,
                            updated_at = snapshotPlayback.updatedAtIso,
                            sync_status = SyncStatus.PENDING_UPDATE
                        )
                    )
                    db.playbackStateDao().deleteOtherUsersPlaybackState(targetUserId)
                    Log.i(TAG, "Promoted WAL playback_state into Room (song=${snapshotPlayback.activeSongId}, updatedAt=${snapshotPlayback.updatedAtIso})")
                }
            } else {
                Log.w(TAG, "Discarding foreign user's WAL playback_state (walUser=${snapshotPlayback.ownerUserId}, activeUser=$verifiedUserId)")
            }
        }

        val promotedHistoryIds = mutableSetOf<String>()
        for (item in snapshotHistory) {
            val belongsToForeignUser = verifiedUserId != null &&
                item.ownerUserId.isNotBlank() &&
                item.ownerUserId != "local_user" &&
                item.ownerUserId != verifiedUserId

            if (!belongsToForeignUser) {
                val targetUserId = verifiedUserId
                    ?: item.ownerUserId.takeIf { it.isNotBlank() && it != "local_user" }
                    ?: fallbackLocalId

                db.listeningHistoryDao().insertHistory(
                    ListeningHistoryEntity(
                        id = item.id,
                        user_id = targetUserId,
                        song_id = item.songId,
                        context_type = item.contextType,
                        played_at = item.playedAt,
                        duration_listened = item.durationListened,
                        skipped = item.skipped,
                        completed = item.completed,
                        sync_status = SyncStatus.PENDING_INSERT
                    )
                )
            }
            promotedHistoryIds.add(item.id)
        }
        if (promotedHistoryIds.isNotEmpty()) {
            Log.i(TAG, "Promoted ${promotedHistoryIds.size} WAL listening_history item(s) into Room")
        }

        // Remove ONLY the exact entries we just handled, preserving anything written concurrently after Step A.
        synchronized(lock) {
            val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val editor = prefs.edit()

            if (snapshotPlayback != null) {
                val currentPb = prefs.getString(KEY_PENDING_PLAYBACK, null)?.let { raw ->
                    runCatching { json.decodeFromString<PendingPlaybackEntry>(raw) }.getOrNull()
                }
                if (currentPb == null || currentPb.updatedAtIso == snapshotPlayback.updatedAtIso) {
                    editor.remove(KEY_PENDING_PLAYBACK)
                }
            }

            if (promotedHistoryIds.isNotEmpty()) {
                val currentList = prefs.getString(KEY_PENDING_HISTORY, null)?.let { raw ->
                    runCatching { json.decodeFromString<List<PendingHistoryEntry>>(raw) }.getOrNull()
                } ?: emptyList()
                val remaining = currentList.filterNot { promotedHistoryIds.contains(it.id) }
                if (remaining.isEmpty()) {
                    editor.remove(KEY_PENDING_HISTORY)
                } else {
                    editor.putString(KEY_PENDING_HISTORY, json.encodeToString(remaining))
                }
            }

            editor.commit()
        }
    }

    fun clearPendingPlaybackIfNotNewerThan(context: Context, updatedAtIso: String) {
        synchronized(lock) {
            try {
                val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val currentPb = prefs.getString(KEY_PENDING_PLAYBACK, null)?.let { raw ->
                    runCatching { json.decodeFromString<PendingPlaybackEntry>(raw) }.getOrNull()
                } ?: return
                if (!isBefore(updatedAtIso, currentPb.updatedAtIso)) {
                    prefs.edit().remove(KEY_PENDING_PLAYBACK).commit()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed clearing superseded WAL playback: ${e.message}")
            }
        }
    }

    fun removePendingHistory(context: Context, historyId: String) {
        synchronized(lock) {
            try {
                val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val existingRaw = prefs.getString(KEY_PENDING_HISTORY, null) ?: return
                val currentList = runCatching { json.decodeFromString<List<PendingHistoryEntry>>(existingRaw) }
                    .getOrNull() ?: return
                val remaining = currentList.filterNot { it.id == historyId }
                if (remaining.size != currentList.size) {
                    val editor = prefs.edit()
                    if (remaining.isEmpty()) {
                        editor.remove(KEY_PENDING_HISTORY)
                    } else {
                        editor.putString(KEY_PENDING_HISTORY, json.encodeToString(remaining))
                    }
                    editor.commit()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed removing WAL history item $historyId: ${e.message}")
            }
        }
    }

    fun clearAll(context: Context) {
        synchronized(lock) {
            try {
                context.applicationContext
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .commit()
            } catch (e: Exception) {
                Log.w(TAG, "Failed clearing WAL prefs: ${e.message}")
            }
        }
    }

    private fun isBefore(candidateIso: String, baselineIso: String): Boolean {
        return try {
            Instant.parse(candidateIso).isBefore(Instant.parse(baselineIso))
        } catch (_: Exception) {
            candidateIso < baselineIso
        }
    }
}
