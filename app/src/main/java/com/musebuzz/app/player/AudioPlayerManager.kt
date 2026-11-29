package com.musebuzz.app.player

import android.content.ComponentName
import android.content.Context
import android.widget.Toast
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.musebuzz.app.data.Supabase
import com.musebuzz.app.data.local.DownloadManager
import com.musebuzz.app.data.local.ImageBucket
import com.musebuzz.app.data.local.LocalStorageManager
import com.musebuzz.app.data.local.MuseBuzzDatabase
import com.musebuzz.app.data.local.NetworkMonitor
import com.musebuzz.app.data.local.SyncStatus
import com.musebuzz.app.data.local.entities.AlbumEntity
import com.musebuzz.app.data.local.entities.ArtistEntity
import com.musebuzz.app.data.local.entities.ListeningHistoryEntity
import com.musebuzz.app.data.local.entities.PlaybackStateEntity
import com.musebuzz.app.data.local.entities.SongEntity
import com.musebuzz.app.data.local.entities.UserContextSettingEntity
import com.musebuzz.app.data.models.ContextInfo
import com.musebuzz.app.data.models.ListeningHistoryRow
import com.musebuzz.app.data.models.PlaybackStateRow
import com.musebuzz.app.data.models.PriorityQueueItem
import com.musebuzz.app.data.models.QueueStateJson
import com.musebuzz.app.data.models.Song
import com.musebuzz.app.data.models.SongNested
import com.musebuzz.app.data.models.UserContextSetting
import android.os.Looper
import android.util.Log
import com.musebuzz.app.service.PlaybackService
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonPrimitive

enum class RepeatMode {
    OFF, ALL, ONE
}

@Serializable
data class LocalPlaybackSnapshot(
    val activeTrack: AudioTrack,
    val allTracks: List<AudioTrack> = emptyList(),
    val bucketATracks: List<AudioTrack> = emptyList(),
    val sourceContextTracks: List<AudioTrack> = emptyList(),
    val bucketBTracks: List<AudioTrack> = emptyList(),
    val autoplayTracks: List<AudioTrack> = emptyList(),
    val progressMs: Long = 0L,
    val isShuffled: Boolean = false,
    val contextTitle: String? = "Queue",
    val contextId: String? = null,
    val contextType: String? = null,
    val contextIdx: Int = 0,
    val activeIndex: Int = 0,
    val timestamp: Long = System.currentTimeMillis(),
    val updatedAtIso: String? = null
)

data class PlayerState(
    val currentTrack: AudioTrack? = null,
    val isPlaying: Boolean = false,
    val currentPositionMs: Long = 0L,
    val durationMs: Long = 0L,

    // 3 Buckets
    val bucketA: List<AudioTrack> = emptyList(),              // Active Context Queue
    val sourceContextTracks: List<AudioTrack> = emptyList(),  // Preserved original context order
    val bucketB: List<AudioTrack> = emptyList(),              // Priority Queue (Drained on play)
    val autoplay: List<AudioTrack> = emptyList(),             // AI Autoplay Queue

    val isShuffled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,

    val activeContextTitle: String? = null,
    val activeContextId: String? = null,
    val activeContextType: String? = null,
    val isPlayingPriority: Boolean = false,
    val isPlayingAutoplay: Boolean = false,
    val contextIndex: Int = 0,
    val lastActiveContextTrack: AudioTrack? = null,
    val queue: List<AudioTrack> = emptyList(),
    val queueIndex: Int = 0
)

object AudioPlayerManager {

    private val _playerState = MutableStateFlow(PlayerState())
    val playerState: StateFlow<PlayerState> = _playerState

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null

    private val scope = CoroutineScope(Dispatchers.Main + Job())
    private var progressJob: Job? = null
    private var syncJob: Job? = null
    private var tickCount = 0
    @Volatile
    private var isRestoringSession = false
    @Volatile
    private var isFlushingFinalSession = false
    @Volatile
    private var isQueueResolutionIncomplete = false
    private val restoreSessionMutex = Mutex()

    // Listening History Telemetry Tracker State
    private var trackedSongId: String? = null
    private var trackedSongDurationSeconds: Long = 0L
    private var trackedContextType: String? = null
    private var activeListeningStartTimeMs: Long? = null
    private var accumulatedListeningSeconds: Double = 0.0
    private var applicationContext: Context? = null

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    fun init(context: Context) {
        val appContext = context.applicationContext
        applicationContext = appContext

        scope.launch(Dispatchers.IO) {
            preloadFallbackArtwork(appContext)
        }

        // Instant Cold-Start Hydration: Restore local self-contained snapshot immediately on frame 1
        if (_playerState.value.currentTrack == null) {
            restoreLocalPlaybackSnapshot(appContext)
        }

        if (mediaController != null || controllerFuture != null) return

        val sessionToken = SessionToken(appContext, ComponentName(appContext, PlaybackService::class.java))
        val future = MediaController.Builder(appContext, sessionToken).buildAsync()
        controllerFuture = future

        scope.launch(Dispatchers.Main) {
            try {
                val controller = withContext(Dispatchers.IO) {
                    future.get()
                } ?: return@launch

                mediaController = controller
                setupPlayerListener(controller)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        scope.launch {
            NetworkMonitor.isOnline.collect { online ->
                if (online) {
                    enrichMissingActiveMetadata(context)
                }
            }
        }
    }

    fun setPlayerExpanded(expanded: Boolean, context: Context? = null) {
        try {
            val ctx = context?.applicationContext ?: applicationContext ?: return
            val prefs = ctx.getSharedPreferences("musebuzz_player_ui", Context.MODE_PRIVATE)
            prefs.edit().putBoolean("is_player_expanded", expanded).apply()
        } catch (e: Exception) {
            Log.w("AudioPlayerManager", "Failed to save player expanded state: ${e.message}")
        }
    }

    fun isPlayerExpanded(context: Context? = null): Boolean {
        return try {
            val ctx = context?.applicationContext ?: applicationContext ?: return false
            val prefs = ctx.getSharedPreferences("musebuzz_player_ui", Context.MODE_PRIVATE)
            prefs.getBoolean("is_player_expanded", false)
        } catch (e: Exception) {
            false
        }
    }

    fun setPlayerViewMode(mode: String, context: Context? = null) {
        try {
            val ctx = context?.applicationContext ?: applicationContext ?: return
            val prefs = ctx.getSharedPreferences("musebuzz_player_ui", Context.MODE_PRIVATE)
            prefs.edit().putString("player_view_mode", mode).apply()
        } catch (e: Exception) {
            Log.w("AudioPlayerManager", "Failed to save player view mode: ${e.message}")
        }
    }

    fun getPlayerViewMode(context: Context? = null): String {
        return try {
            val ctx = context?.applicationContext ?: applicationContext ?: return "ARTWORK"
            val prefs = ctx.getSharedPreferences("musebuzz_player_ui", Context.MODE_PRIVATE)
            prefs.getString("player_view_mode", "ARTWORK") ?: "ARTWORK"
        } catch (e: Exception) {
            "ARTWORK"
        }
    }

    private var lastLowVolumeToastTimeMs = 0L

    fun checkLowVolume(context: Context? = null) {
        try {
            val now = System.currentTimeMillis()
            if (now - lastLowVolumeToastTimeMs < 8000L) return
            val ctx = context?.applicationContext ?: applicationContext ?: return
            val audioManager = ctx.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager ?: return
            val currentVolume = audioManager.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
            val maxVolume = audioManager.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
            Log.i("AudioPlayerManager", "checkLowVolume: current=$currentVolume, max=$maxVolume")
            if (maxVolume > 0) {
                val volumeRatio = currentVolume.toFloat() / maxVolume.toFloat()
                if (volumeRatio <= 0.10f) {
                    lastLowVolumeToastTimeMs = now
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        android.widget.Toast.makeText(ctx, "Please turn up the volume.", android.widget.Toast.LENGTH_SHORT).show()
                    }
                    Log.i("AudioPlayerManager", "checkLowVolume: Toast triggered")
                }
            }
        } catch (e: Exception) {
            Log.w("AudioPlayerManager", "Failed to check volume: ${e.message}")
        }
    }

    private fun setupPlayerListener(player: Player) {
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                val controller = mediaController
                val userIntentPlay = controller?.playWhenReady ?: isPlaying
                val state = controller?.playbackState ?: Player.STATE_IDLE

                if (isPlaying) {
                    _playerState.value = _playerState.value.copy(isPlaying = true)
                    activeListeningStartTimeMs = System.currentTimeMillis()
                    startProgressTracker()
                    checkLowVolume()
                } else if (!userIntentPlay || state == Player.STATE_ENDED || state == Player.STATE_IDLE) {
                    _playerState.value = _playerState.value.copy(isPlaying = false)
                    activeListeningStartTimeMs?.let { start ->
                        accumulatedListeningSeconds += (System.currentTimeMillis() - start) / 1000.0
                    }
                    activeListeningStartTimeMs = null
                    stopProgressTracker()
                }
                schedulePlaybackStateSync(immediate = true)
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                _playerState.value = _playerState.value.copy(isPlaying = playWhenReady)
                if (playWhenReady) {
                    startProgressTracker()
                } else {
                    activeListeningStartTimeMs?.let { start ->
                        accumulatedListeningSeconds += (System.currentTimeMillis() - start) / 1000.0
                    }
                    activeListeningStartTimeMs = null
                    stopProgressTracker()
                }
                schedulePlaybackStateSync(immediate = true)
            }

            override fun onMediaItemTransition(mediaItem: ExoMediaItem?, reason: Int) {
                if (isRestoringSession) return
                val songId = mediaItem?.mediaId
                if (!songId.isNullOrBlank()) {
                    val state = _playerState.value
                    if (state.currentTrack?.song?.id != songId) {
                        // Advanced to next track (e.g. automatically at end of track or via seek)
                        if (state.bucketB.isNotEmpty() && state.bucketB.first().song.id == songId) {
                            val nextPriority = state.bucketB.first()
                            _playerState.value = state.copy(
                                currentTrack = nextPriority,
                                bucketB = state.bucketB.drop(1),
                                isPlayingPriority = true,
                                isPlayingAutoplay = false,
                                isPlaying = true,
                                currentPositionMs = 0L,
                                durationMs = ((nextPriority.song.durationSeconds ?: 0L) * 1000L).coerceAtLeast(0L)
                            )
                        } else if (state.bucketA.isNotEmpty()) {
                            val currentIdx = state.bucketA.indexOfFirst { it.song.id == songId }
                            if (currentIdx != -1) {
                                val track = state.bucketA[currentIdx]
                                _playerState.value = state.copy(
                                    currentTrack = track,
                                    contextIndex = currentIdx,
                                    lastActiveContextTrack = track,
                                    isPlayingPriority = false,
                                    isPlayingAutoplay = false,
                                    isPlaying = true,
                                    currentPositionMs = 0L,
                                    durationMs = ((track.song.durationSeconds ?: 0L) * 1000L).coerceAtLeast(0L)
                                )
                            }
                        } else if (state.autoplay.isNotEmpty()) {
                            val currentIdx = state.autoplay.indexOfFirst { it.song.id == songId }
                            if (currentIdx != -1) {
                                val track = state.autoplay[currentIdx]
                                _playerState.value = state.copy(
                                    currentTrack = track,
                                    isPlayingPriority = false,
                                    isPlayingAutoplay = true,
                                    isPlaying = true,
                                    currentPositionMs = 0L,
                                    durationMs = ((track.song.durationSeconds ?: 0L) * 1000L).coerceAtLeast(0L)
                                )
                            }
                        }

                        flushListeningHistory()
                        val newCurrent = _playerState.value.currentTrack
                        if (newCurrent != null) {
                            trackedSongId = newCurrent.song.id
                            trackedSongDurationSeconds = newCurrent.song.durationSeconds ?: 0L
                            trackedContextType = _playerState.value.activeContextType
                            accumulatedListeningSeconds = 0.0
                            activeListeningStartTimeMs = System.currentTimeMillis()
                        }

                        if (player.currentMediaItemIndex > 0) {
                            player.removeMediaItem(0)
                        }
                        preloadNextTrack()
                        schedulePlaybackStateSync(immediate = true)
                    } else {
                        val trackDurationMs = if (player.duration > 0) {
                            player.duration
                        } else {
                            ((state.currentTrack?.song?.durationSeconds ?: 0L) * 1000L).coerceAtLeast(0L)
                        }
                        _playerState.value = state.copy(
                            durationMs = trackDurationMs
                        )
                    }
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    _playerState.value = _playerState.value.copy(
                        durationMs = player.duration.coerceAtLeast(0L),
                        isPlaying = player.playWhenReady
                    )
                } else if (playbackState == Player.STATE_ENDED) {
                    _playerState.value = _playerState.value.copy(isPlaying = false)
                    stopProgressTracker()
                    flushListeningHistory()
                    val state = _playerState.value
                    if (state.repeatMode == RepeatMode.ONE) {
                        seekTo(0L)
                        mediaController?.play()
                    } else {
                        skipToNext()
                    }
                }
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                Log.e("AudioPlayerManager", "onPlayerError: ${error.message}", error)
                _playerState.value = _playerState.value.copy(isPlaying = false)
                stopProgressTracker()

                if (!NetworkMonitor.isCurrentlyOnline()) {
                    applicationContext?.let { ctx ->
                        scope.launch(Dispatchers.Main) {
                            Toast.makeText(ctx, "Track unavailable offline", Toast.LENGTH_SHORT).show()
                        }
                    }
                    val downloadedIds = DownloadManager.downloadedSongIds.value
                    val state = _playerState.value
                    val currentIndex = state.contextIndex
                    val nextDownloadedTrack = state.bucketA.drop(currentIndex + 1).firstOrNull {
                        downloadedIds.contains(it.song.id) || LocalStorageManager.isAudioDownloaded(it.song.id)
                    }
                    if (nextDownloadedTrack != null) {
                        playContextTrack(nextDownloadedTrack.song.id)
                    }
                }
            }
        })
    }

    fun flushListeningHistory() {
        activeListeningStartTimeMs?.let { start ->
            accumulatedListeningSeconds += (System.currentTimeMillis() - start) / 1000.0
        }
        activeListeningStartTimeMs = null

        val songIdToLog = trackedSongId
        val durationListened = accumulatedListeningSeconds
        val totalDuration = trackedSongDurationSeconds
        val contextTypeToLog = trackedContextType

        accumulatedListeningSeconds = 0.0
        trackedSongId = null
        trackedSongDurationSeconds = 0L
        trackedContextType = null

        // Only log if listened for >= 5 seconds (filtering micro-clicks, matching Next.js)
        if (songIdToLog != null && durationListened >= 5.0) {
            val isCompleted = totalDuration > 0 && durationListened >= (totalDuration * 0.9)
            val isSkipped = durationListened < 30.0

            scope.launch(Dispatchers.IO) {
                val user = Supabase.client.auth.currentUserOrNull() ?: return@launch
                val rowId = java.util.UUID.randomUUID().toString()
                val payload = ListeningHistoryRow(
                    id = rowId,
                    userId = user.id,
                    songId = songIdToLog,
                    contextType = contextTypeToLog,
                    playedAt = java.time.Instant.now().toString(),
                    durationListened = durationListened.toInt(),
                    skipped = isSkipped,
                    completed = isCompleted
                )

                // 1. Cache into local Room outbox
                applicationContext?.let { ctx ->
                    try {
                        val db = MuseBuzzDatabase.getInstance(ctx)
                        db.listeningHistoryDao().insertHistory(
                            ListeningHistoryEntity(
                                id = rowId,
                                user_id = user.id,
                                song_id = songIdToLog,
                                context_type = contextTypeToLog,
                                played_at = payload.playedAt,
                                duration_listened = payload.durationListened,
                                skipped = payload.skipped,
                                completed = payload.completed,
                                sync_status = SyncStatus.PENDING_INSERT
                            )
                        )
                    } catch (e: Exception) {
                        Log.e("ListeningHistory", "Failed caching listening history to Room: ${e.message}")
                    }
                }

                // 2. If online, send to Supabase and mark SYNCED
                if (NetworkMonitor.isCurrentlyOnline()) {
                    try {
                        Supabase.client.from("listening_history").insert(payload)
                        applicationContext?.let { ctx ->
                            MuseBuzzDatabase.getInstance(ctx).listeningHistoryDao().markHistorySynced(rowId)
                        }
                        Log.i("ListeningHistory", "SUCCESS: Logged history for song $songIdToLog: duration=${durationListened.toInt()}s, skipped=$isSkipped, completed=$isCompleted, context=$contextTypeToLog")
                    } catch (e: Exception) {
                        Log.w("ListeningHistory", "Failed to insert listening history (queued in Room): ${e.message}")
                    }
                } else {
                    Log.i("ListeningHistory", "Device offline: listening history queued in Room outbox for song $songIdToLog")
                }
            }
        }
    }

    fun flushFinalSessionSync(forcedPositionMs: Long? = null) {
        if (isFlushingFinalSession) {
            Log.w("PlaybackSync", "flushFinalSessionSync: already running, skipping re-entry")
            return
        }
        isFlushingFinalSession = true

        val exactPos = forcedPositionMs
            ?: mediaController?.currentPosition?.coerceAtLeast(0L)
            ?: _playerState.value.currentPositionMs
        // Commit immediately to flash storage before task removal can kill background threads!
        saveLocalPlaybackSnapshot(exactPos)

        try {
            Log.i("PlaybackSync", "flushFinalSessionSync START: forcedPositionMs=$forcedPositionMs")
            runBlocking(Dispatchers.IO) {
                withTimeoutOrNull(3000L) {
                    val user = Supabase.client.auth.currentUserOrNull()

                    // 1. Flush listening history (only if authenticated)
                    activeListeningStartTimeMs?.let { start ->
                        accumulatedListeningSeconds += (System.currentTimeMillis() - start) / 1000.0
                    }
                    activeListeningStartTimeMs = null

                    val songIdToLog = trackedSongId
                    val durationListened = accumulatedListeningSeconds
                    val totalDuration = trackedSongDurationSeconds
                    val contextTypeToLog = trackedContextType

                    accumulatedListeningSeconds = 0.0
                    trackedSongId = null
                    trackedSongDurationSeconds = 0L
                    trackedContextType = null

                    if (user != null && songIdToLog != null && durationListened >= 5.0) {
                        val isCompleted = totalDuration > 0 && durationListened >= (totalDuration * 0.9)
                        val isSkipped = durationListened < 30.0
                        val payload = ListeningHistoryRow(
                            userId = user.id,
                            songId = songIdToLog,
                            contextType = contextTypeToLog,
                            playedAt = java.time.Instant.now().toString(),
                            durationListened = durationListened.toInt(),
                            skipped = isSkipped,
                            completed = isCompleted
                        )
                        try {
                            Supabase.client.from("listening_history").insert(payload)
                            Log.i("ListeningHistory", "flushFinalSessionSync: Logged history for song $songIdToLog: duration=${durationListened.toInt()}s")
                        } catch (e: Exception) {
                            Log.e("ListeningHistory", "flushFinalSessionSync: Failed to insert history: ${e.message}", e)
                        }
                    }

                    // 2. Final playback state sync (stop playing & save exact position)
                    syncJob?.cancel()
                    val exactPosition = forcedPositionMs
                        ?: mediaController?.currentPosition?.coerceAtLeast(0L)
                        ?: _playerState.value.currentPositionMs

                    _playerState.value = _playerState.value.copy(
                        isPlaying = false,
                        currentPositionMs = exactPosition
                    )
                    Log.i("PlaybackSync", "flushFinalSessionSync: Syncing final state with position=$exactPosition ms")
                    syncPlaybackStateToSupabase()
                    Log.i("PlaybackSync", "flushFinalSessionSync: SUCCESS synced final state with position=$exactPosition ms")
                }
            }
        } catch (e: Exception) {
            Log.e("PlaybackSync", "flushFinalSessionSync error: ${e.message}", e)
        } finally {
            isFlushingFinalSession = false
        }
    }

    fun hasActiveSession(): Boolean {
        return _playerState.value.currentTrack != null || mediaController?.playWhenReady == true || mediaController?.isPlaying == true
    }

    fun hasNext(): Boolean {
        val state = _playerState.value
        if (state.bucketB.isNotEmpty()) return true
        if (state.bucketA.isNotEmpty()) {
            val currentIdx = if (state.currentTrack != null) {
                state.bucketA.indexOfFirst { it.song.id == state.currentTrack.song.id }
            } else -1
            if (currentIdx + 1 in state.bucketA.indices) return true
            if (state.repeatMode == RepeatMode.ALL) return true
        }
        if (state.autoplay.isNotEmpty()) return true
        return false
    }

    fun hasPrevious(): Boolean {
        val state = _playerState.value
        return state.currentTrack != null || state.bucketA.isNotEmpty()
    }

    data class ParsedQueue(
        val isShuffled: Boolean,
        val contextIds: List<String>,
        val priorityIds: List<String>,
        val autoplayIds: List<String>,
        val contextTitle: String,
        val contextId: String?,
        val contextType: String?,
        val shuffledOrder: List<String>
    )

    private fun parseQueueJson(rawString: String?): ParsedQueue {
        if (rawString.isNullOrBlank()) {
            return ParsedQueue(false, emptyList(), emptyList(), emptyList(), "Queue", null, null, emptyList())
        }
        return try {
            val parsedQueue = json.decodeFromString<QueueStateJson>(rawString)
            val isShuffled = parsedQueue.isShuffled ?: false
            val shuffledOrder = parsedQueue.shuffledOrder?.filter { it.isNotBlank() } ?: emptyList()
            val originalIds = parsedQueue.ids?.filter { it.isNotBlank() } ?: emptyList()
            val activeContextIds = if (isShuffled && shuffledOrder.isNotEmpty()) shuffledOrder else originalIds
            val priorityIds = parsedQueue.priority?.mapNotNull { it.id.takeIf { id -> id.isNotBlank() } } ?: emptyList()
            val autoplayIds = parsedQueue.autoplay?.filter { it.isNotBlank() } ?: emptyList()
            val contextTitle = parsedQueue.context?.title ?: "Queue"
            val contextId = parsedQueue.context?.id
            val contextType = parsedQueue.context?.type
            ParsedQueue(isShuffled, activeContextIds, priorityIds, autoplayIds, contextTitle, contextId, contextType, shuffledOrder)
        } catch (e: Exception) {
            Log.e("PlaybackSync", "Failed to parse queueState: ${e.message}")
            ParsedQueue(false, emptyList(), emptyList(), emptyList(), "Queue", null, null, emptyList())
        }
    }

    private suspend fun cacheTracksInRoom(tracks: List<AudioTrack>, db: MuseBuzzDatabase) {
        if (tracks.isEmpty()) return
        try {
            val songIds = tracks.map { it.song.id }.filter { it.isNotBlank() }.distinct()
            val existingSongs = songIds.chunked(500)
                .flatMap { db.songDao().getSongsByIds(it) }
                .associateBy { it.id }

            val albumIds = tracks.mapNotNull { it.song.albumId }.filter { it.isNotBlank() }.distinct()
            val existingAlbums = if (albumIds.isNotEmpty()) {
                albumIds.chunked(500).flatMap { db.albumDao().getAlbumsByIds(it) }.associateBy { it.id }
            } else emptyMap()

            val artistIds = tracks.mapNotNull { it.artistId }.filter { it.isNotBlank() }.distinct()
            val existingArtists = if (artistIds.isNotEmpty()) {
                artistIds.chunked(500).flatMap { db.artistDao().getArtistsByIds(it) }.associateBy { it.id }
            } else emptyMap()

            val artistsToSave = mutableListOf<ArtistEntity>()
            val seenArtists = mutableSetOf<String>()
            val albumsToSave = mutableListOf<AlbumEntity>()
            val seenAlbums = mutableSetOf<String>()
            val songsToSave = mutableListOf<SongEntity>()
            val seenSongs = mutableSetOf<String>()
            val now = java.time.Instant.now().toString()

            for (track in tracks) {
                val s = track.song
                if (s.id.isBlank() || !seenSongs.add(s.id)) continue

                val existingSong = existingSongs[s.id]
                songsToSave.add(
                    SongEntity(
                        id = s.id,
                        created_at = existingSong?.created_at ?: s.createdAt ?: now,
                        title = s.title ?: existingSong?.title,
                        duration_seconds = s.durationSeconds ?: existingSong?.duration_seconds,
                        album_id = s.albumId ?: existingSong?.album_id,
                        song_path = s.songPath ?: existingSong?.song_path,
                        language = s.language ?: existingSong?.language,
                        tags = existingSong?.tags,
                        lyrics_snippet = s.lyricsSnippet ?: existingSong?.lyrics_snippet,
                        narration_text = existingSong?.narration_text,
                        local_audio_path = existingSong?.local_audio_path,
                        is_downloaded = existingSong?.is_downloaded ?: false,
                        downloaded_at = existingSong?.downloaded_at
                    )
                )

                val artId = track.artistId
                if (!artId.isNullOrBlank() && seenArtists.add(artId)) {
                    val existingArtist = existingArtists[artId]
                    if (existingArtist == null || (existingArtist.name.isNullOrBlank() && !track.artistName.isNullOrBlank())) {
                        artistsToSave.add(
                            ArtistEntity(
                                id = artId,
                                created_at = existingArtist?.created_at ?: now,
                                name = track.artistName ?: existingArtist?.name,
                                image_path = existingArtist?.image_path,
                                local_image_path = existingArtist?.local_image_path
                            )
                        )
                    }
                }

                val albId = s.albumId
                if (!albId.isNullOrBlank() && seenAlbums.add(albId)) {
                    val existingAlbum = existingAlbums[albId]
                    val extractedImageKey = track.imageUrl
                        ?.takeIf { it.isNotBlank() && !it.startsWith("file://") && !it.startsWith("content://") }
                        ?.let { LocalStorageManager.extractRelativeKey(ImageBucket.ALBUMS, it) }
                        ?.takeIf { it.isNotBlank() }

                    if (existingAlbum == null ||
                        (existingAlbum.image_path.isNullOrBlank() && !extractedImageKey.isNullOrBlank()) ||
                        (existingAlbum.title.isNullOrBlank() && !track.albumTitle.isNullOrBlank())
                    ) {
                        albumsToSave.add(
                            AlbumEntity(
                                id = albId,
                                created_at = existingAlbum?.created_at ?: now,
                                title = track.albumTitle ?: existingAlbum?.title,
                                image_path = existingAlbum?.image_path ?: extractedImageKey,
                                artist_id = existingAlbum?.artist_id ?: artId,
                                genre = existingAlbum?.genre,
                                release_type = existingAlbum?.release_type,
                                local_image_path = existingAlbum?.local_image_path
                            )
                        )
                    }
                }
            }

            if (artistsToSave.isNotEmpty()) db.artistDao().insertArtists(artistsToSave)
            if (albumsToSave.isNotEmpty()) db.albumDao().insertAlbums(albumsToSave)
            if (songsToSave.isNotEmpty()) db.songDao().insertSongs(songsToSave)
        } catch (e: Exception) {
            Log.w("AudioPlayerManager", "cacheTracksInRoom failed: ${e.message}")
        }
    }

    private suspend fun resolveTracksLocally(ids: List<String>, db: MuseBuzzDatabase): List<AudioTrack> {
        if (ids.isEmpty()) return emptyList()
        val songEntities = ids.distinct().chunked(500).flatMap { db.songDao().getSongsByIds(it) }
        if (songEntities.isEmpty()) return emptyList()
        val albumIds = songEntities.mapNotNull { it.album_id }.distinct()
        val albumEntities = albumIds.chunked(500).flatMap { db.albumDao().getAlbumsByIds(it) }.associateBy { it.id }
        val artistIds = albumEntities.values.mapNotNull { it.artist_id }.distinct()
        val artistEntities = artistIds.chunked(500).flatMap { db.artistDao().getArtistsByIds(it) }.associateBy { it.id }
        val songMap = songEntities.associateBy { it.id }

        return ids.mapNotNull { id ->
            val s = songMap[id] ?: return@mapNotNull null
            val song = Song(
                id = s.id,
                title = s.title,
                durationSeconds = s.duration_seconds,
                albumId = s.album_id,
                songPath = s.song_path
            )
            val album = s.album_id?.let { albumEntities[it] }
            val artist = album?.artist_id?.let { artistEntities[it] }
            val artistName = artist?.name ?: "Unknown Artist"
            val artistId = artist?.id
            val albumTitle = album?.title
            val imageUrl = LocalStorageManager.resolveImageUri(
                ImageBucket.ALBUMS,
                album?.image_path ?: album?.local_image_path
            )
            AudioTrack(
                song = song,
                artistName = artistName,
                imageUrl = imageUrl,
                artistId = artistId,
                albumTitle = albumTitle
            )
        }
    }

    private suspend fun resolveTracksRemotely(ids: List<String>): List<AudioTrack> {
        if (ids.isEmpty()) return emptyList()
        return try {
            val songRows = ids.distinct().chunked(50).flatMap { chunk ->
                Supabase.client.from("songs")
                    .select(
                        columns = Columns.raw("""
                            id,
                            title,
                            duration_seconds,
                            song_path,
                            album_id,
                            albums (
                                id,
                                title,
                                image_path,
                                artists (
                                    id,
                                    name
                                )
                            )
                        """.trimIndent())
                    ) {
                        filter {
                            isIn("id", chunk)
                        }
                    }
                    .decodeList<SongNested>()
            }

            val songMap = songRows.associateBy { it.id }

            ids.mapNotNull { id ->
                val s = songMap[id] ?: return@mapNotNull null
                val song = Song(
                    id = s.id,
                    title = s.title,
                    durationSeconds = s.durationSeconds,
                    albumId = s.albumId,
                    songPath = s.songPath
                )
                val artistName = s.albums?.artists?.name ?: "Unknown Artist"
                val artistId = s.albums?.artists?.id
                val albumTitle = s.albums?.title
                val imageUrl = LocalStorageManager.resolveImageUri(ImageBucket.ALBUMS, s.albums?.imagePath)
                AudioTrack(
                    song = song,
                    artistName = artistName,
                    imageUrl = imageUrl,
                    artistId = artistId,
                    albumTitle = albumTitle
                )
            }
        } catch (e: Exception) {
            Log.e("PlaybackSync", "Failed resolving tracks remotely: ${e.message}")
            emptyList()
        }
    }

    private suspend fun applyRestoredSession(
        activeTrack: AudioTrack?,
        allTracks: List<AudioTrack>,
        bucketATracks: List<AudioTrack>,
        sourceContextTracks: List<AudioTrack>,
        bucketBTracks: List<AudioTrack>,
        autoplayTracks: List<AudioTrack>,
        isShuffled: Boolean,
        contextTitle: String,
        contextId: String?,
        contextType: String?,
        contextIdx: Int,
        activeIndex: Int,
        restoreProgressMs: Long
    ) {
        val targetActiveTrack = activeTrack ?: allTracks.getOrNull(activeIndex)
        val targetTrackId = targetActiveTrack?.song?.id

        // 1. Update _playerState IMMEDIATELY so UI and hasActiveSession() reflect restored queue without waiting for MediaController bind
        withContext(Dispatchers.Main.immediate) {
            if (_playerState.value.isPlaying) {
                Log.i("PlaybackSync", "applyRestoredSession: Skipping state update because playback already started")
                return@withContext
            }
            isRestoringSession = true
            _playerState.value = PlayerState(
                currentTrack = targetActiveTrack,
                isPlaying = false,
                currentPositionMs = restoreProgressMs,
                durationMs = ((targetActiveTrack?.song?.durationSeconds ?: 0L) * 1000L).coerceAtLeast(0L),
                bucketA = bucketATracks,
                sourceContextTracks = sourceContextTracks,
                bucketB = bucketBTracks,
                autoplay = autoplayTracks,
                isShuffled = isShuffled,
                activeContextTitle = contextTitle,
                activeContextId = contextId,
                activeContextType = contextType,
                contextIndex = contextIdx,
                lastActiveContextTrack = targetActiveTrack,
                queue = allTracks,
                queueIndex = activeIndex
            )
        }

        // 2. Bind ExoPlayer MediaItem once MediaController is ready
        val exoItem = targetActiveTrack?.let { buildExoMediaItem(it) }
        val controller = mediaController ?: withContext(Dispatchers.IO) {
            try {
                controllerFuture?.get()
            } catch (_: Exception) {
                null
            }
        }

        withContext(Dispatchers.Main.immediate) {
            try {
                val cur = _playerState.value
                if (!cur.isPlaying && cur.currentTrack?.song?.id == targetTrackId && controller != null && exoItem != null) {
                    isRestoringSession = true
                    controller.setMediaItem(exoItem, restoreProgressMs)
                    controller.prepare()
                    controller.pause()
                    preloadNextTrack()
                }
                Log.i("PlaybackSync", "applyRestoredSession: Restored song=${targetActiveTrack?.song?.title}, queue=${bucketATracks.size}, progress=${restoreProgressMs}ms, isShuffled=$isShuffled")
            } finally {
                scope.launch {
                    delay(1000)
                    isRestoringSession = false
                }
            }
        }
    }

    fun restoreSessionFromSupabase(context: Context) {
        restoreSession(context)
        scope.launch(Dispatchers.IO) {
            enrichMissingActiveMetadata(context)
        }
    }

    suspend fun enrichMissingActiveMetadata(context: Context) = withContext(Dispatchers.IO) {
        if (!NetworkMonitor.isCurrentlyOnline()) return@withContext
        val state = _playerState.value
        val allActiveTracks = (state.bucketA + state.bucketB + state.autoplay + listOfNotNull(state.currentTrack)).distinctBy { it.song.id }
        val missingTracks = allActiveTracks.filter {
            it.artistName == "Unknown Artist" || it.imageUrl.isNullOrBlank() || it.albumTitle.isNullOrBlank()
        }
        if (missingTracks.isEmpty()) return@withContext

        val db = MuseBuzzDatabase.getInstance(context)
        val missingIds = missingTracks.map { it.song.id }

        try {
            val remoteSongs = missingIds.chunked(50).flatMap { chunk ->
                Supabase.client.from("songs")
                    .select(
                        columns = Columns.raw("""
                            id,
                            title,
                            duration_seconds,
                            song_path,
                            album_id,
                            lyrics_snippet,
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
                        filter { isIn("id", chunk) }
                    }
                    .decodeList<SongNested>()
            }

            val enrichedMap = mutableMapOf<String, AudioTrack>()

            for (s in remoteSongs) {
                val albumNested = s.albums
                val artistNested = albumNested?.artists
                val artistName = artistNested?.name ?: "Unknown Artist"
                val artistId = artistNested?.id
                val albumTitle = albumNested?.title
                val imageUrl = LocalStorageManager.resolveImageUri(ImageBucket.ALBUMS, albumNested?.imagePath)

                if (!artistId.isNullOrBlank()) {
                    val prevArtist = db.artistDao().getArtistById(artistId)
                    db.artistDao().insertArtist(
                        ArtistEntity(
                            id = artistId,
                            created_at = prevArtist?.created_at ?: java.time.Instant.now().toString(),
                            name = artistName,
                            image_path = artistNested?.imagePath ?: prevArtist?.image_path,
                            local_image_path = prevArtist?.local_image_path
                        )
                    )
                }
                if (albumNested?.id != null) {
                    val prevAlbum = db.albumDao().getAlbumById(albumNested.id)
                    db.albumDao().insertAlbum(
                        AlbumEntity(
                            id = albumNested.id,
                            created_at = prevAlbum?.created_at ?: java.time.Instant.now().toString(),
                            title = albumNested.title,
                            image_path = albumNested.imagePath ?: prevAlbum?.image_path,
                            artist_id = artistId ?: prevAlbum?.artist_id,
                            genre = prevAlbum?.genre,
                            release_type = prevAlbum?.release_type,
                            local_image_path = prevAlbum?.local_image_path
                        )
                    )
                }

                val originalTrack = missingTracks.firstOrNull { it.song.id == s.id }
                if (originalTrack != null) {
                    enrichedMap[s.id] = originalTrack.copy(
                        artistName = if (artistName != "Unknown Artist") artistName else originalTrack.artistName,
                        imageUrl = imageUrl ?: originalTrack.imageUrl,
                        artistId = artistId ?: originalTrack.artistId,
                        albumTitle = albumTitle ?: originalTrack.albumTitle
                    )
                }
            }

            if (enrichedMap.isNotEmpty()) {
                withContext(Dispatchers.Main) {
                    val cur = _playerState.value
                    fun enrichTrack(t: AudioTrack): AudioTrack = enrichedMap[t.song.id] ?: t

                    val newCurrent = cur.currentTrack?.let { enrichTrack(it) }
                    val newBucketA = cur.bucketA.map { enrichTrack(it) }
                    val newBucketB = cur.bucketB.map { enrichTrack(it) }
                    val newAutoplay = cur.autoplay.map { enrichTrack(it) }
                    val newSource = cur.sourceContextTracks.map { enrichTrack(it) }
                    val newQueue = cur.queue.map { enrichTrack(it) }

                    _playerState.value = cur.copy(
                        currentTrack = newCurrent,
                        bucketA = newBucketA,
                        bucketB = newBucketB,
                        autoplay = newAutoplay,
                        sourceContextTracks = newSource,
                        queue = newQueue
                    )
                    Log.i("AudioPlayerManager", "Enriched ${enrichedMap.size} tracks with authoritative metadata")

                    // Push enriched metadata to active ExoPlayer controller so notification/lockscreen update
                    mediaController?.let { ctrl ->
                        val curIndex = ctrl.currentMediaItemIndex
                        if (curIndex >= 0 && newCurrent != null) {
                            val updatedMediaItem = buildExoMediaItem(newCurrent)
                            ctrl.replaceMediaItem(curIndex, updatedMediaItem)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w("AudioPlayerManager", "enrichMissingActiveMetadata failed: ${e.message}")
        }
    }

    fun saveLocalPlaybackSnapshot(forcedPositionMs: Long? = null, updatedAtIso: String? = null) {
        if (isQueueResolutionIncomplete) return
        val ctx = applicationContext ?: return
        val state = _playerState.value
        val activeTrack = state.currentTrack ?: return
        try {
            val pos = forcedPositionMs
                ?: mediaController?.currentPosition?.coerceAtLeast(0L)
                ?: state.currentPositionMs

            val snapshot = LocalPlaybackSnapshot(
                activeTrack = activeTrack,
                allTracks = (state.bucketA + state.bucketB + state.autoplay).ifEmpty { listOf(activeTrack) },
                bucketATracks = state.bucketA,
                sourceContextTracks = state.sourceContextTracks.ifEmpty { state.bucketA },
                bucketBTracks = state.bucketB,
                autoplayTracks = state.autoplay,
                progressMs = pos,
                isShuffled = state.isShuffled,
                contextTitle = state.activeContextTitle ?: "Queue",
                contextId = state.activeContextId,
                contextType = state.activeContextType,
                contextIdx = state.contextIndex,
                activeIndex = state.queueIndex,
                timestamp = System.currentTimeMillis(),
                updatedAtIso = updatedAtIso ?: java.time.Instant.now().toString()
            )
            val jsonStr = json.encodeToString(snapshot)
            ctx.getSharedPreferences("playback_snapshot_pref", Context.MODE_PRIVATE)
                .edit()
                .putString("last_playback_snapshot", jsonStr)
                .commit() // Synchronous commit guarantees persistence to flash before task can be killed
            Log.i("PlaybackSync", "saveLocalPlaybackSnapshot: Persisted ${activeTrack.song.title} (queue=${snapshot.bucketATracks.size}) at $pos ms")
        } catch (e: Exception) {
            Log.w("PlaybackSync", "saveLocalPlaybackSnapshot error: ${e.message}")
        }
    }

    private fun refreshTrackImageUri(track: AudioTrack): AudioTrack {
        val resolved = LocalStorageManager.resolveImageUri(ImageBucket.ALBUMS, track.imageUrl)
        return if (resolved != null && resolved != track.imageUrl) track.copy(imageUrl = resolved) else track
    }

    fun restoreLocalPlaybackSnapshot(context: Context): Boolean {
        if (hasActiveSession() && _playerState.value.isPlaying) {
            return false
        }
        try {
            val prefs = context.getSharedPreferences("playback_snapshot_pref", Context.MODE_PRIVATE)
            val jsonStr = prefs.getString("last_playback_snapshot", null) ?: return false
            val snapshot = json.decodeFromString<LocalPlaybackSnapshot>(jsonStr)

            val refreshedActive = refreshTrackImageUri(snapshot.activeTrack)
            val refreshedAll = snapshot.allTracks.ifEmpty { listOf(refreshedActive) }.map(::refreshTrackImageUri)
            val refreshedBucketA = snapshot.bucketATracks.map(::refreshTrackImageUri)
            val refreshedSource = snapshot.sourceContextTracks.ifEmpty { snapshot.bucketATracks }.map(::refreshTrackImageUri)
            val refreshedBucketB = snapshot.bucketBTracks.map(::refreshTrackImageUri)
            val refreshedAutoplay = snapshot.autoplayTracks.map(::refreshTrackImageUri)

            // Hydrate StateFlow synchronously when called on Main thread so frame 1 & subsequent checks see full queue
            if (Looper.myLooper() == Looper.getMainLooper() && !_playerState.value.isPlaying) {
                isRestoringSession = true
                _playerState.value = PlayerState(
                    currentTrack = refreshedActive,
                    isPlaying = false,
                    currentPositionMs = snapshot.progressMs,
                    durationMs = ((refreshedActive.song.durationSeconds ?: 0L) * 1000L).coerceAtLeast(0L),
                    bucketA = refreshedBucketA,
                    sourceContextTracks = refreshedSource,
                    bucketB = refreshedBucketB,
                    autoplay = refreshedAutoplay,
                    isShuffled = snapshot.isShuffled,
                    activeContextTitle = snapshot.contextTitle ?: "Queue",
                    activeContextId = snapshot.contextId,
                    activeContextType = snapshot.contextType,
                    contextIndex = snapshot.contextIdx,
                    lastActiveContextTrack = refreshedActive,
                    queue = refreshedAll,
                    queueIndex = snapshot.activeIndex
                )
            }

            scope.launch(Dispatchers.Main) {
                applyRestoredSession(
                    activeTrack = refreshedActive,
                    allTracks = refreshedAll,
                    bucketATracks = refreshedBucketA,
                    sourceContextTracks = refreshedSource,
                    bucketBTracks = refreshedBucketB,
                    autoplayTracks = refreshedAutoplay,
                    isShuffled = snapshot.isShuffled,
                    contextTitle = snapshot.contextTitle ?: "Queue",
                    contextId = snapshot.contextId,
                    contextType = snapshot.contextType,
                    contextIdx = snapshot.contextIdx,
                    activeIndex = snapshot.activeIndex,
                    restoreProgressMs = snapshot.progressMs
                )
            }
            Log.i("PlaybackSync", "restoreLocalPlaybackSnapshot: Restored ${refreshedActive.song.title} (queue=${refreshedBucketA.size}) at ${snapshot.progressMs} ms")
            return true
        } catch (e: Exception) {
            Log.w("PlaybackSync", "restoreLocalPlaybackSnapshot error: ${e.message}")
            return false
        }
    }

    fun restoreSession(context: Context) {
        init(context)

        // Never override active live playback if a track is playing right now
        if (hasActiveSession() && _playerState.value.isPlaying) {
            Log.i("PlaybackSync", "restoreSession: Active session playing in memory, skipping restore")
            return
        }

        // STEP 0: If still empty, restore from self-contained local snapshot (0ms latency, works 100% offline and after force-kill!)
        if (!hasActiveSession() || _playerState.value.currentTrack == null) {
            restoreLocalPlaybackSnapshot(context)
        }

        scope.launch(Dispatchers.IO) {
            restoreSessionMutex.withLock {
                val db = MuseBuzzDatabase.getInstance(context)
                val currentUser = Supabase.client.auth.currentUserOrNull()

                // 1. OFFLINE-FIRST: Check local Room DB
                var localEntity: PlaybackStateEntity? = null
                try {
                    localEntity = db.playbackStateDao().getPlaybackState()
                        ?: db.playbackStateDao().getLatestPlaybackState()

                    if (localEntity != null && !_playerState.value.isPlaying) {
                        val activeSongId = localEntity.active_song_id
                        val pq = parseQueueJson(localEntity.queue_state)
                        val allIds = (pq.contextIds + pq.priorityIds + pq.autoplayIds + (activeSongId ?: "")).filter { it.isNotBlank() }.distinct()

                        if (allIds.isNotEmpty()) {
                            val tracks = resolveTracksLocally(allIds, db)
                            if (tracks.size < allIds.size) {
                                isQueueResolutionIncomplete = true
                                Log.w("PlaybackSync", "restoreSession: Local Room resolved ${tracks.size}/${allIds.size} tracks (marking incomplete to protect queue)")
                            }

                            val trackMap = tracks.associateBy { it.song.id }
                            val bucketATracks = pq.contextIds.mapNotNull { trackMap[it] }
                            val bucketBTracks = pq.priorityIds.mapNotNull { trackMap[it] }
                            val autoplayTracks = pq.autoplayIds.mapNotNull { trackMap[it] }
                            val activeTrack = activeSongId?.let { trackMap[it] } ?: bucketATracks.firstOrNull() ?: tracks.firstOrNull()

                            val curState = _playerState.value
                            val currentTotalCount = (curState.bucketA + curState.bucketB + curState.autoplay).distinctBy { it.song.id }.size
                            val roomTracks = (bucketATracks + bucketBTracks + autoplayTracks + listOfNotNull(activeTrack)).distinctBy { it.song.id }

                            val shouldApplyRoom = activeTrack != null && (
                                curState.currentTrack == null ||
                                    (roomTracks.size > currentTotalCount) ||
                                    (roomTracks.size == currentTotalCount && tracks.size == allIds.size)
                            )

                            if (shouldApplyRoom) {
                                val activeIndex = roomTracks.indexOfFirst { it.song.id == activeTrack.song.id }.coerceAtLeast(0)
                                val contextIdx = bucketATracks.indexOfFirst { it.song.id == activeTrack.song.id }.coerceAtLeast(0)
                                val progressMs = localEntity.progress_ms?.toLong() ?: 0L

                                applyRestoredSession(
                                    activeTrack = activeTrack,
                                    allTracks = roomTracks,
                                    bucketATracks = bucketATracks,
                                    sourceContextTracks = bucketATracks,
                                    bucketBTracks = bucketBTracks,
                                    autoplayTracks = autoplayTracks,
                                    isShuffled = pq.isShuffled,
                                    contextTitle = pq.contextTitle,
                                    contextId = pq.contextId,
                                    contextType = pq.contextType,
                                    contextIdx = contextIdx,
                                    activeIndex = activeIndex,
                                    restoreProgressMs = progressMs
                                )
                                Log.i("PlaybackSync", "restoreSession: Offline Room session restored (${activeTrack.song.title}, queue=${bucketATracks.size})")
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.w("PlaybackSync", "restoreSession: Local restore exception: ${e.message}", e)
                }

                // 2. ONLINE-SYNC: If online and authenticated, check remote with LWW (or heal incomplete local resolution)
                if (NetworkMonitor.isCurrentlyOnline() && currentUser != null) {
                    try {
                        val stateRow = Supabase.client.from("playback_state")
                            .select {
                                filter { eq("user_id", currentUser.id) }
                            }
                            .decodeSingleOrNull<PlaybackStateRow>()

                        if (stateRow != null && stateRow.activeSongId != null) {
                            val remoteUpdatedAt = stateRow.updatedAt ?: ""
                            val localUpdatedAt = localEntity?.updated_at ?: ""

                            val remoteIsNewer = try {
                                if (localUpdatedAt.isBlank()) true
                                else if (remoteUpdatedAt.isBlank()) false
                                else java.time.Instant.parse(remoteUpdatedAt).isAfter(java.time.Instant.parse(localUpdatedAt))
                            } catch (_: Exception) {
                                localUpdatedAt.isBlank()
                            }

                            // Active Playback Guard: Never interrupt user if they started playback while sync was running
                            if ((remoteIsNewer || isQueueResolutionIncomplete || _playerState.value.currentTrack == null) &&
                                (!_playerState.value.isPlaying)
                            ) {
                                val activeSongId = stateRow.activeSongId
                                val rawQueueString = try {
                                    stateRow.queueState?.let { q ->
                                        try { q.jsonPrimitive.content } catch (_: Exception) { q.toString() }
                                    }
                                } catch (_: Exception) { null }

                                val pq = parseQueueJson(rawQueueString)
                                val allIds = (pq.contextIds + pq.priorityIds + pq.autoplayIds + activeSongId).filter { it.isNotBlank() }.distinct()

                                if (allIds.isNotEmpty()) {
                                    var remoteTracks = resolveTracksRemotely(allIds)
                                    // If remote is missing any tracks, fall back to local DB
                                    if (remoteTracks.size < allIds.size) {
                                        val missingIds = allIds - remoteTracks.map { it.song.id }.toSet()
                                        val localFallback = resolveTracksLocally(missingIds, db)
                                        remoteTracks = (remoteTracks + localFallback).distinctBy { it.song.id }
                                    }

                                    isQueueResolutionIncomplete = remoteTracks.size < allIds.size

                                    val trackMap = remoteTracks.associateBy { it.song.id }
                                    val bucketATracks = pq.contextIds.mapNotNull { trackMap[it] }
                                    val bucketBTracks = pq.priorityIds.mapNotNull { trackMap[it] }
                                    val autoplayTracks = pq.autoplayIds.mapNotNull { trackMap[it] }
                                    val activeTrack = trackMap[activeSongId] ?: bucketATracks.firstOrNull() ?: remoteTracks.firstOrNull()

                                    if (activeTrack != null) {
                                        val allTracks = (bucketATracks + bucketBTracks + autoplayTracks + activeTrack).distinctBy { it.song.id }
                                        val activeIndex = allTracks.indexOfFirst { it.song.id == activeTrack.song.id }.coerceAtLeast(0)
                                        val contextIdx = bucketATracks.indexOfFirst { it.song.id == activeTrack.song.id }.coerceAtLeast(0)
                                        val progressMs = stateRow.progressMs?.toLong() ?: 0L

                                        // Persist resolved tracks into Room so next offline cold-start has full queue metadata!
                                        cacheTracksInRoom(allTracks, db)

                                        applyRestoredSession(
                                            activeTrack = activeTrack,
                                            allTracks = allTracks,
                                            bucketATracks = bucketATracks,
                                            sourceContextTracks = bucketATracks,
                                            bucketBTracks = bucketBTracks,
                                            autoplayTracks = autoplayTracks,
                                            isShuffled = pq.isShuffled,
                                            contextTitle = pq.contextTitle,
                                            contextId = pq.contextId,
                                            contextType = pq.contextType,
                                            contextIdx = contextIdx,
                                            activeIndex = activeIndex,
                                            restoreProgressMs = progressMs
                                        )

                                        // Persist remote state to local Room and snapshot so local is up to date
                                        val effectiveUpdatedAt = remoteUpdatedAt.ifBlank { java.time.Instant.now().toString() }
                                        db.playbackStateDao().savePlaybackState(
                                            PlaybackStateEntity(
                                                user_id = currentUser.id,
                                                active_song_id = activeSongId,
                                                is_playing = stateRow.isPlaying,
                                                progress_ms = stateRow.progressMs,
                                                queue_state = rawQueueString ?: "",
                                                updated_at = effectiveUpdatedAt
                                            )
                                        )
                                        saveLocalPlaybackSnapshot(progressMs, effectiveUpdatedAt)
                                        Log.i("PlaybackSync", "restoreSession: Remote session applied (LWW) and saved to Room (${allTracks.size} tracks)")
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.w("PlaybackSync", "restoreSession: Remote restore skipped/failed: ${e.message}")
                    }
                }
            }
        }
    }

    fun playQueue(
        tracks: List<AudioTrack>,
        startIndex: Int = 0,
        context: Context,
        contextTitle: String? = "Queue",
        contextId: String? = null,
        contextType: String? = null
    ) {
        init(context)

        scope.launch(Dispatchers.Main) {
            isQueueResolutionIncomplete = false
            val isOnline = NetworkMonitor.isCurrentlyOnline()
            val effectiveTracks = if (!isOnline) {
                val downloadedIds = DownloadManager.downloadedSongIds.value
                tracks.filter { downloadedIds.contains(it.song.id) && LocalStorageManager.isAudioDownloaded(it.song.id) }
            } else {
                tracks
            }

            val targetTrack = tracks.getOrNull(startIndex)
            val newStartIndex = if (!isOnline && targetTrack != null) {
                val idx = effectiveTracks.indexOfFirst { it.song.id == targetTrack.song.id }
                if (idx >= 0) idx else 0
            } else {
                startIndex
            }

            val startTrack = effectiveTracks.getOrNull(newStartIndex) ?: return@launch
            val isShuffled = _playerState.value.isShuffled

            val activeBucketA = if (isShuffled) {
                val rest = effectiveTracks.filter { it.song.id != startTrack.song.id }.shuffled()
                listOf(startTrack) + rest
            } else {
                effectiveTracks
            }
            val activeIndex = if (isShuffled) 0 else newStartIndex

            _playerState.value = PlayerState(
                currentTrack = startTrack,
                isPlaying = true,
                bucketA = activeBucketA,
                sourceContextTracks = effectiveTracks,
                bucketB = emptyList(),
                autoplay = emptyList(),
                isShuffled = isShuffled,
                repeatMode = _playerState.value.repeatMode,
                activeContextTitle = contextTitle,
                activeContextId = contextId,
                activeContextType = contextType,
                contextIndex = activeIndex,
                lastActiveContextTrack = startTrack,
                queue = activeBucketA,
                queueIndex = activeIndex
            )

            playTrackInternal(startTrack)
            schedulePlaybackStateSync(immediate = true)

            // Persist all queued track metadata into Room so offline launch restores full queue reliably
            scope.launch(Dispatchers.IO) {
                cacheTracksInRoom(effectiveTracks, MuseBuzzDatabase.getInstance(context))
            }

            // Update last accessed time for this context so it immediately surfaces on top of Jump Back In / Library
            if (!contextId.isNullOrBlank() && !contextType.isNullOrBlank()) {
                val mediaType = when (contextType.lowercase()) {
                    "album" -> com.musebuzz.app.data.models.MediaType.ALBUM
                    "playlist" -> com.musebuzz.app.data.models.MediaType.PLAYLIST
                    "artist" -> com.musebuzz.app.data.models.MediaType.ARTIST
                    "mix" -> com.musebuzz.app.data.models.MediaType.MIX
                    else -> null
                }
                if (mediaType != null) {
                    applicationContext?.let { ctx ->
                        com.musebuzz.app.data.LibraryManager.updateLastAccessed(mediaType, contextId, ctx)
                    }
                }
            }

            // Restore saved user_context_settings for this specific context (offline-first from Room, then remote if online)
            if (!contextId.isNullOrBlank() && !contextType.isNullOrBlank()) {
                val canonicalContextId = "$contextType:$contextId"
                scope.launch(Dispatchers.IO) {
                    val user = Supabase.client.auth.currentUserOrNull()
                    val db = MuseBuzzDatabase.getInstance(context)
                    var targetShuffle: Boolean? = null
                    var targetRepeat: RepeatMode? = null

                    try {
                        val localSetting = db.userContextSettingsDao().getContextSettingByContextId(canonicalContextId)
                        if (localSetting != null) {
                            targetShuffle = localSetting.shuffle_mode
                            targetRepeat = when (localSetting.repeat_mode) {
                                "context" -> RepeatMode.ALL
                                "one" -> RepeatMode.ONE
                                else -> RepeatMode.OFF
                            }
                        }

                        if (NetworkMonitor.isCurrentlyOnline() && user != null) {
                            val settings = Supabase.client.from("user_context_settings")
                                .select {
                                    filter {
                                        eq("user_id", user.id)
                                        eq("context_id", canonicalContextId)
                                    }
                                    limit(1)
                                }
                                .decodeList<UserContextSetting>()
                                .firstOrNull()

                            if (settings != null) {
                                targetShuffle = settings.shuffleMode ?: false
                                targetRepeat = when (settings.repeatMode) {
                                    "context" -> RepeatMode.ALL
                                    "one" -> RepeatMode.ONE
                                    else -> RepeatMode.OFF
                                }
                            }
                        }

                        if (targetShuffle != null || targetRepeat != null) {
                            val finalShuffle = targetShuffle ?: false
                            val finalRepeat = targetRepeat ?: RepeatMode.OFF
                            withContext(Dispatchers.Main) {
                                val curState = _playerState.value
                                if (curState.activeContextId != contextId || curState.activeContextType != contextType) return@withContext

                                if (finalShuffle != curState.isShuffled) {
                                    val source = curState.sourceContextTracks.ifEmpty { curState.bucketA }
                                    val activeTrack = curState.currentTrack
                                    val activeId = activeTrack?.song?.id

                                    if (finalShuffle) {
                                        val rest = if (activeId != null) source.filter { it.song.id != activeId }.shuffled() else source.shuffled()
                                        val newOrder = if (activeTrack != null) listOf(activeTrack) + rest else rest
                                        _playerState.value = curState.copy(
                                            isShuffled = true,
                                            bucketA = newOrder,
                                            repeatMode = finalRepeat,
                                            contextIndex = 0,
                                            queue = newOrder,
                                            queueIndex = 0
                                        )
                                    } else {
                                        val newIdx = if (activeTrack != null) source.indexOfFirst { it.song.id == activeTrack.song.id }.coerceAtLeast(0) else 0
                                        _playerState.value = curState.copy(
                                            isShuffled = false,
                                            bucketA = source,
                                            repeatMode = finalRepeat,
                                            contextIndex = newIdx,
                                            queue = source,
                                            queueIndex = newIdx
                                        )
                                    }
                                } else if (finalRepeat != curState.repeatMode) {
                                    _playerState.value = curState.copy(repeatMode = finalRepeat)
                                }

                                val ctrl = mediaController
                                when (finalRepeat) {
                                    RepeatMode.OFF -> ctrl?.repeatMode = Player.REPEAT_MODE_OFF
                                    RepeatMode.ALL -> ctrl?.repeatMode = Player.REPEAT_MODE_OFF
                                    RepeatMode.ONE -> ctrl?.repeatMode = Player.REPEAT_MODE_ONE
                                }
                                schedulePlaybackStateSync()
                            }
                        }
                    } catch (e: Exception) {
                        Log.e("AudioPlayerManager", "Failed to load user_context_settings: ${e.message}", e)
                    }
                }
            }
        }
    }

    fun getNextTrack(): AudioTrack? {
        val state = _playerState.value

        // 1. Priority queue (Bucket B)
        if (state.bucketB.isNotEmpty()) {
            return state.bucketB.first()
        }

        // 2. Base context queue (Bucket A)
        if (state.bucketA.isNotEmpty()) {
            val currentIdx = if (state.currentTrack != null) {
                state.bucketA.indexOfFirst { it.song.id == state.currentTrack.song.id }
            } else -1

            val nextIdx = currentIdx + 1
            if (nextIdx in state.bucketA.indices) {
                return state.bucketA[nextIdx]
            } else if (state.repeatMode == RepeatMode.ALL && state.bucketA.isNotEmpty()) {
                return state.bucketA.first()
            }
        }

        // 3. Autoplay queue
        if (state.autoplay.isNotEmpty()) {
            val currentIdx = if (state.currentTrack != null) {
                state.autoplay.indexOfFirst { it.song.id == state.currentTrack.song.id }
            } else -1

            val nextIdx = currentIdx + 1
            if (nextIdx in state.autoplay.indices) {
                return state.autoplay[nextIdx]
            }
        }

        return null
    }

    private fun resolveArtworkUri(track: AudioTrack): android.net.Uri? {
        val rawUrl = track.imageUrl
        if (!rawUrl.isNullOrBlank()) {
            if (rawUrl.startsWith("file://") || rawUrl.startsWith("content://")) {
                return android.net.Uri.parse(rawUrl)
            }
            val inferredBucket = ImageBucket.inferFromPathOrUrl(rawUrl)
            val downloadedFile = LocalStorageManager.findExistingDownloadedImageFile(inferredBucket, rawUrl)
                ?: if (inferredBucket != ImageBucket.ALBUMS) {
                    LocalStorageManager.findExistingDownloadedImageFile(ImageBucket.ALBUMS, rawUrl)
                } else null
            if (downloadedFile != null) {
                return android.net.Uri.fromFile(downloadedFile)
            }
            val resolved = LocalStorageManager.resolveImageUri(inferredBucket, rawUrl)
            if (!resolved.isNullOrBlank()) {
                return android.net.Uri.parse(resolved)
            }
        }
        return null
    }

    @Volatile
    private var fallbackArtworkBytes: ByteArray? = null

    suspend fun getOrLoadFallbackArtworkBytes(context: Context): ByteArray? {
        fallbackArtworkBytes?.let { return it }
        preloadFallbackArtwork(context.applicationContext)
        return fallbackArtworkBytes
    }

    private suspend fun preloadFallbackArtwork(ctx: Context) = withContext(Dispatchers.IO) {
        if (fallbackArtworkBytes != null) return@withContext
        try {
            val loader = coil.ImageLoader.Builder(ctx)
                .components { add(coil.decode.SvgDecoder.Factory()) }
                .build()
            val request = coil.request.ImageRequest.Builder(ctx)
                .data("file:///android_asset/album_placeholder.svg")
                .size(512, 512)
                .allowHardware(false)
                .build()
            val result = loader.execute(request)
            val drawable = result.drawable
            val bitmap = when (drawable) {
                is android.graphics.drawable.BitmapDrawable -> drawable.bitmap
                else -> {
                    val bmp = android.graphics.Bitmap.createBitmap(512, 512, android.graphics.Bitmap.Config.ARGB_8888)
                    val canvas = android.graphics.Canvas(bmp)
                    drawable?.setBounds(0, 0, 512, 512)
                    drawable?.draw(canvas)
                    bmp
                }
            }
            val stream = java.io.ByteArrayOutputStream()
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream)
            fallbackArtworkBytes = stream.toByteArray()
        } catch (e: Exception) {
            Log.w("AudioPlayerManager", "Failed to rasterize fallback artwork for notification: ${e.message}")
        }
    }

    private fun buildExoMediaItem(track: AudioTrack): ExoMediaItem {
        val audioUrl = LocalStorageManager.getAudioUri(track.song.id, track.song.songPath)
        val artworkUri = resolveArtworkUri(track)

        val metadataBuilder = MediaMetadata.Builder()
            .setTitle(track.song.title ?: "Untitled Track")
            .setArtist(track.artistName ?: "Unknown Artist")

        if (artworkUri != null) {
            metadataBuilder.setArtworkUri(artworkUri)
        } else {
            fallbackArtworkBytes?.let { bytes ->
                metadataBuilder.setArtworkData(bytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
            }
        }

        return ExoMediaItem.Builder()
            .setUri(audioUrl)
            .setMediaId(track.song.id)
            .setMediaMetadata(metadataBuilder.build())
            .build()
    }

    fun preloadNextTrack() {
        val controller = mediaController ?: return
        val nextTrack = getNextTrack()

        if (nextTrack == null) {
            while (controller.mediaItemCount > 1) {
                controller.removeMediaItem(controller.mediaItemCount - 1)
            }
            return
        }

        // Don't preload if next track is already the same as current
        if (nextTrack.song.id == _playerState.value.currentTrack?.song?.id) {
            return
        }

        if (controller.mediaItemCount > 1) {
            val existingNext = controller.getMediaItemAt(1)
            if (existingNext.mediaId == nextTrack.song.id) {
                // If the track is now available offline as a local file, upgrade the preloaded MediaItem
                val targetUri = LocalStorageManager.getAudioUri(nextTrack.song.id, nextTrack.song.songPath)
                val preloadedUri = existingNext.localConfiguration?.uri?.toString() ?: ""
                if (targetUri.startsWith("file:") && !preloadedUri.startsWith("file:")) {
                    Log.i("AudioPlayerManager", "Upgrading preloaded next track ${nextTrack.song.title} to local offline file")
                    controller.removeMediaItem(1)
                    controller.addMediaItem(1, buildExoMediaItem(nextTrack))
                }
                return
            } else {
                controller.removeMediaItem(1)
            }
        }

        val nextExoItem = buildExoMediaItem(nextTrack)
        controller.addMediaItem(nextExoItem)
        Log.i("AudioPlayerManager", "Preloaded next track into ExoPlayer: ${nextTrack.song.title} (${nextTrack.song.id})")
    }

    fun onSongDownloaded(songId: String) {
        val controller = mediaController ?: return
        scope.launch(Dispatchers.Main) {
            if (controller.mediaItemCount > 1) {
                val nextItem = controller.getMediaItemAt(1)
                if (nextItem.mediaId == songId) {
                    val nextTrack = getNextTrack()
                    if (nextTrack != null && nextTrack.song.id == songId) {
                        Log.i("AudioPlayerManager", "onSongDownloaded: Refreshing preloaded MediaItem to local file for $songId")
                        controller.removeMediaItem(1)
                        controller.addMediaItem(1, buildExoMediaItem(nextTrack))
                    }
                }
            }
        }
    }

    private fun playTrackInternal(track: AudioTrack) {
        isFlushingFinalSession = false
        val controller = mediaController ?: return

        // Flush previously tracked track if switching songs
        if (trackedSongId != null && trackedSongId != track.song.id) {
            flushListeningHistory()
        }

        // Start tracking active listening duration for this new song
        trackedSongId = track.song.id
        trackedSongDurationSeconds = track.song.durationSeconds ?: 0L
        trackedContextType = _playerState.value.activeContextType
        accumulatedListeningSeconds = 0.0
        activeListeningStartTimeMs = System.currentTimeMillis()

        _playerState.value = _playerState.value.copy(
            currentTrack = track,
            isPlaying = true,
            currentPositionMs = 0L,
            durationMs = ((track.song.durationSeconds ?: 0L) * 1000L).coerceAtLeast(0L)
        )

        // Check if controller already has this track preloaded at index 1
        if (controller.mediaItemCount > 1 && controller.getMediaItemAt(1).mediaId == track.song.id) {
            val existingItem = controller.getMediaItemAt(1)
            val targetUri = LocalStorageManager.getAudioUri(track.song.id, track.song.songPath)
            val preloadedUri = existingItem.localConfiguration?.uri?.toString() ?: ""
            if (targetUri.startsWith("file:") && !preloadedUri.startsWith("file:")) {
                Log.i("AudioPlayerManager", "Upgrading preloaded track ${track.song.title} from remote URL to local offline file")
                controller.removeMediaItem(1)
                controller.addMediaItem(1, buildExoMediaItem(track))
            }
            controller.seekToDefaultPosition(1)
            controller.removeMediaItem(0)
            controller.play()
            checkLowVolume()
            preloadNextTrack()
            return
        }

        val exoItem = buildExoMediaItem(track)
        val nextTrack = getNextTrack()
        if (nextTrack != null && nextTrack.song.id != track.song.id) {
            val nextExoItem = buildExoMediaItem(nextTrack)
            controller.setMediaItems(listOf(exoItem, nextExoItem))
        } else {
            controller.setMediaItem(exoItem)
        }
        controller.prepare()
        controller.play()
        checkLowVolume()
        preloadNextTrack()
    }

    fun reorderPriorityBucket(fromIndex: Int, toIndex: Int) {
        val list = _playerState.value.bucketB.toMutableList()
        if (fromIndex in list.indices && toIndex in list.indices) {
            val moved = list.removeAt(fromIndex)
            list.add(toIndex, moved)
            _playerState.value = _playerState.value.copy(bucketB = list)
            preloadNextTrack()
            schedulePlaybackStateSync()
        }
    }

    fun reorderContextBucket(fromIndex: Int, toIndex: Int) {
        val list = _playerState.value.bucketA.toMutableList()
        if (fromIndex in list.indices && toIndex in list.indices) {
            val moved = list.removeAt(fromIndex)
            list.add(toIndex, moved)
            _playerState.value = _playerState.value.copy(bucketA = list)
            preloadNextTrack()
            schedulePlaybackStateSync()
        }
    }

    fun reorderAutoplayBucket(fromIndex: Int, toIndex: Int) {
        val list = _playerState.value.autoplay.toMutableList()
        if (fromIndex in list.indices && toIndex in list.indices) {
            val moved = list.removeAt(fromIndex)
            list.add(toIndex, moved)
            _playerState.value = _playerState.value.copy(autoplay = list)
            preloadNextTrack()
            schedulePlaybackStateSync()
        }
    }

    fun skipToNext() {
        val state = _playerState.value

        // 1. Priority Queue (Bucket B) - drained first
        if (state.bucketB.isNotEmpty()) {
            val nextPriorityTrack = state.bucketB.first()
            val remainingPriority = state.bucketB.drop(1)

            _playerState.value = state.copy(
                currentTrack = nextPriorityTrack,
                bucketB = remainingPriority,
                isPlayingPriority = true,
                isPlayingAutoplay = false,
                isPlaying = true
            )
            playTrackInternal(nextPriorityTrack)
            schedulePlaybackStateSync(immediate = true)
            return
        }

        // 2. Base Context Queue (Bucket A)
        if (state.bucketA.isNotEmpty()) {
            val currentIdx = if (state.currentTrack != null) {
                state.bucketA.indexOfFirst { it.song.id == state.currentTrack.song.id }
            } else -1

            val nextIdx = currentIdx + 1
            if (nextIdx in state.bucketA.indices) {
                val nextTrack = state.bucketA[nextIdx]
                _playerState.value = state.copy(
                    currentTrack = nextTrack,
                    contextIndex = nextIdx,
                    lastActiveContextTrack = nextTrack,
                    isPlayingPriority = false,
                    isPlayingAutoplay = false,
                    isPlaying = true
                )
                playTrackInternal(nextTrack)
                schedulePlaybackStateSync(immediate = true)
                return
            } else if (state.repeatMode == RepeatMode.ALL && state.bucketA.isNotEmpty()) {
                val firstTrack = state.bucketA.first()
                _playerState.value = state.copy(
                    currentTrack = firstTrack,
                    contextIndex = 0,
                    lastActiveContextTrack = firstTrack,
                    isPlayingPriority = false,
                    isPlayingAutoplay = false,
                    isPlaying = true
                )
                playTrackInternal(firstTrack)
                schedulePlaybackStateSync(immediate = true)
                return
            }
        }

        // 3. Autoplay Queue (Bucket C)
        if (state.autoplay.isNotEmpty()) {
            val currentIdx = if (state.currentTrack != null) {
                state.autoplay.indexOfFirst { it.song.id == state.currentTrack.song.id }
            } else -1

            val nextIdx = currentIdx + 1
            if (nextIdx in state.autoplay.indices) {
                val nextTrack = state.autoplay[nextIdx]
                _playerState.value = state.copy(
                    currentTrack = nextTrack,
                    isPlayingPriority = false,
                    isPlayingAutoplay = true,
                    isPlaying = true
                )
                playTrackInternal(nextTrack)
                schedulePlaybackStateSync(immediate = true)
                return
            }
        }
    }

    fun skipToPrevious() {
        val state = _playerState.value

        // If played more than 3 seconds, replay current song from beginning
        if (state.currentPositionMs > 3000L) {
            seekTo(0L)
            return
        }

        if (state.isPlayingPriority && state.lastActiveContextTrack != null) {
            _playerState.value = state.copy(
                currentTrack = state.lastActiveContextTrack,
                isPlayingPriority = false,
                isPlaying = true
            )
            playTrackInternal(state.lastActiveContextTrack)
            schedulePlaybackStateSync(immediate = true)
            return
        }

        if (state.bucketA.isNotEmpty()) {
            val currentIdx = if (state.currentTrack != null) {
                state.bucketA.indexOfFirst { it.song.id == state.currentTrack.song.id }
            } else -1

            val prevIdx = if (currentIdx > 0) currentIdx - 1 else 0
            val prevTrack = state.bucketA[prevIdx]

            _playerState.value = state.copy(
                currentTrack = prevTrack,
                contextIndex = prevIdx,
                lastActiveContextTrack = prevTrack,
                isPlayingPriority = false,
                isPlayingAutoplay = false,
                isPlaying = true
            )
            playTrackInternal(prevTrack)
            schedulePlaybackStateSync(immediate = true)
            return
        }
    }

    fun toggleShuffle() {
        val state = _playerState.value
        val newShuffled = !state.isShuffled

        if (!newShuffled) {
            // Restore original unshuffled context order
            val original = state.sourceContextTracks.ifEmpty { state.bucketA }
            val activeTrack = state.currentTrack
            val newIdx = if (activeTrack != null) original.indexOfFirst { it.song.id == activeTrack.song.id }.coerceAtLeast(0) else 0

            _playerState.value = state.copy(
                isShuffled = false,
                bucketA = original,
                contextIndex = newIdx
            )
        } else {
            val source = state.sourceContextTracks.ifEmpty { state.bucketA }
            if (source.isEmpty()) return

            val activeTrack = state.currentTrack
            val activeId = activeTrack?.song?.id

            val rest = if (activeId != null) source.filter { it.song.id != activeId }.shuffled() else source.shuffled()
            val newOrder = if (activeTrack != null) listOf(activeTrack) + rest else rest

            _playerState.value = state.copy(
                isShuffled = true,
                sourceContextTracks = source,
                bucketA = newOrder,
                contextIndex = 0
            )
        }
        preloadNextTrack()
        schedulePlaybackStateSync(immediate = true)
    }

    fun toggleRepeat() {
        val current = _playerState.value.repeatMode
        val next = when (current) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        _playerState.value = _playerState.value.copy(repeatMode = next)

        val controller = mediaController
        when (next) {
            RepeatMode.OFF -> controller?.repeatMode = Player.REPEAT_MODE_OFF
            RepeatMode.ALL -> controller?.repeatMode = Player.REPEAT_MODE_OFF // Handled via queue loop in skipToNext
            RepeatMode.ONE -> controller?.repeatMode = Player.REPEAT_MODE_ONE
        }
        preloadNextTrack()
        schedulePlaybackStateSync(immediate = true)
    }

    fun clearPriorityQueue() {
        _playerState.value = _playerState.value.copy(bucketB = emptyList())
        preloadNextTrack()
        schedulePlaybackStateSync()
    }

    fun setBucketB(tracks: List<AudioTrack>) {
        _playerState.value = _playerState.value.copy(bucketB = tracks)
        preloadNextTrack()
        schedulePlaybackStateSync()
    }

    fun setBucketA(tracks: List<AudioTrack>) {
        _playerState.value = _playerState.value.copy(bucketA = tracks)
        preloadNextTrack()
        schedulePlaybackStateSync()
    }

    fun setAutoplay(tracks: List<AudioTrack>) {
        _playerState.value = _playerState.value.copy(autoplay = tracks)
        preloadNextTrack()
        schedulePlaybackStateSync()
    }

    fun addToPriorityQueue(track: AudioTrack) {
        addToPriorityQueue(listOf(track))
    }

    fun addToPriorityQueue(tracks: List<AudioTrack>) {
        val currentPriority = _playerState.value.bucketB
        _playerState.value = _playerState.value.copy(bucketB = currentPriority + tracks)
        applicationContext?.let { ctx ->
            scope.launch(Dispatchers.IO) {
                cacheTracksInRoom(tracks, MuseBuzzDatabase.getInstance(ctx))
            }
        }
        preloadNextTrack()
        schedulePlaybackStateSync()
    }

    fun playPriorityTrack(trackId: String) {
        val state = _playerState.value
        val index = state.bucketB.indexOfFirst { it.song.id == trackId }
        if (index != -1) {
            val track = state.bucketB[index]
            val remainingPriority = state.bucketB.drop(index + 1)
            _playerState.value = state.copy(
                currentTrack = track,
                bucketB = remainingPriority,
                isPlayingPriority = true,
                isPlayingAutoplay = false,
                isPlaying = true
            )
            playTrackInternal(track)
            schedulePlaybackStateSync(immediate = true)
        }
    }

    fun playContextTrack(trackId: String) {
        val state = _playerState.value
        val index = state.bucketA.indexOfFirst { it.song.id == trackId }
        if (index != -1) {
            val track = state.bucketA[index]
            _playerState.value = state.copy(
                currentTrack = track,
                contextIndex = index,
                lastActiveContextTrack = track,
                isPlayingPriority = false,
                isPlayingAutoplay = false,
                isPlaying = true
            )
            playTrackInternal(track)
            schedulePlaybackStateSync(immediate = true)
        }
    }

    fun playAutoplayTrack(trackId: String) {
        val state = _playerState.value
        val index = state.autoplay.indexOfFirst { it.song.id == trackId }
        if (index != -1) {
            val track = state.autoplay[index]
            _playerState.value = state.copy(
                currentTrack = track,
                isPlayingPriority = false,
                isPlayingAutoplay = true,
                isPlaying = true
            )
            playTrackInternal(track)
            schedulePlaybackStateSync(immediate = true)
        }
    }

    fun removeFromPriorityBucket(trackId: String) {
        val list = _playerState.value.bucketB.filter { it.song.id != trackId }
        _playerState.value = _playerState.value.copy(bucketB = list)
        schedulePlaybackStateSync()
    }

    fun removeFromContextBucket(trackId: String) {
        val state = _playerState.value
        val list = state.bucketA.filter { it.song.id != trackId }
        val source = state.sourceContextTracks.filter { it.song.id != trackId }
        val activeTrack = state.currentTrack
        val newIndex = if (activeTrack != null) list.indexOfFirst { it.song.id == activeTrack.song.id }.coerceAtLeast(0) else 0
        _playerState.value = state.copy(
            bucketA = list,
            sourceContextTracks = source,
            contextIndex = newIndex,
            queue = list,
            queueIndex = newIndex
        )
        schedulePlaybackStateSync()
    }

    fun syncLikedSongs(songId: String, action: String) {
        val state = _playerState.value
        val isLikedContext = state.activeContextType == "liked" ||
                state.activeContextId == "liked-songs" ||
                state.activeContextId == "liked"
        if (!isLikedContext) return

        if (action == "remove") {
            val newBucketA = state.bucketA.filter { it.song.id != songId }
            val newSource = state.sourceContextTracks.filter { it.song.id != songId }
            val activeTrack = state.currentTrack
            val newIndex = if (activeTrack != null) {
                newBucketA.indexOfFirst { it.song.id == activeTrack.song.id }.coerceAtLeast(0)
            } else 0

            _playerState.value = state.copy(
                bucketA = newBucketA,
                sourceContextTracks = newSource,
                contextIndex = newIndex,
                queue = newBucketA,
                queueIndex = newIndex
            )
            schedulePlaybackStateSync()
        } else if (action == "add") {
            if (state.bucketA.any { it.song.id == songId }) return
            scope.launch(Dispatchers.IO) {
                val track = fetchTrackById(songId) ?: return@launch
                withContext(Dispatchers.Main) {
                    val curState = _playerState.value
                    val curIsLiked = curState.activeContextType == "liked" ||
                            curState.activeContextId == "liked-songs" ||
                            curState.activeContextId == "liked"
                    if (!curIsLiked || curState.bucketA.any { it.song.id == songId }) return@withContext

                    val newSource = listOf(track) + curState.sourceContextTracks
                    val currentList = curState.bucketA.toMutableList()
                    val activeIdx = if (curState.currentTrack != null) currentList.indexOfFirst { it.song.id == curState.currentTrack.song.id } else -1

                    val min = (activeIdx + 1).coerceAtMost(currentList.size)
                    val max = currentList.size
                    val insertIdx = if (max >= min) (min..max).random() else currentList.size
                    currentList.add(insertIdx, track)

                    val newIndex = if (curState.currentTrack != null) {
                        currentList.indexOfFirst { it.song.id == curState.currentTrack.song.id }.coerceAtLeast(0)
                    } else 0

                    _playerState.value = curState.copy(
                        bucketA = currentList,
                        sourceContextTracks = newSource,
                        contextIndex = newIndex,
                        queue = currentList,
                        queueIndex = newIndex
                    )
                    schedulePlaybackStateSync()
                }
            }
        }
    }

    fun syncPlaylistQueue(songId: String, playlistId: String, action: String) {
        val state = _playerState.value
        if (state.activeContextId != playlistId) return

        if (action == "remove") {
            val newBucketA = state.bucketA.filter { it.song.id != songId }
            val newSource = state.sourceContextTracks.filter { it.song.id != songId }
            val activeTrack = state.currentTrack
            val newIndex = if (activeTrack != null) {
                newBucketA.indexOfFirst { it.song.id == activeTrack.song.id }.coerceAtLeast(0)
            } else 0

            _playerState.value = state.copy(
                bucketA = newBucketA,
                sourceContextTracks = newSource,
                contextIndex = newIndex,
                queue = newBucketA,
                queueIndex = newIndex
            )
            schedulePlaybackStateSync()
        } else if (action == "add") {
            if (state.bucketA.any { it.song.id == songId }) return
            scope.launch(Dispatchers.IO) {
                val track = fetchTrackById(songId) ?: return@launch
                withContext(Dispatchers.Main) {
                    val curState = _playerState.value
                    if (curState.activeContextId != playlistId || curState.bucketA.any { it.song.id == songId }) return@withContext

                    val newSource = curState.sourceContextTracks + track
                    val currentList = curState.bucketA.toMutableList()
                    val activeIdx = if (curState.currentTrack != null) currentList.indexOfFirst { it.song.id == curState.currentTrack.song.id } else -1

                    if (curState.isShuffled && currentList.isNotEmpty()) {
                        val min = (activeIdx + 1).coerceAtMost(currentList.size)
                        val max = currentList.size
                        val insertIdx = if (max >= min) (min..max).random() else currentList.size
                        currentList.add(insertIdx, track)
                    } else {
                        currentList.add(track)
                    }

                    val newIndex = if (curState.currentTrack != null) {
                        currentList.indexOfFirst { it.song.id == curState.currentTrack.song.id }.coerceAtLeast(0)
                    } else 0

                    _playerState.value = curState.copy(
                        bucketA = currentList,
                        sourceContextTracks = newSource,
                        contextIndex = newIndex,
                        queue = currentList,
                        queueIndex = newIndex
                    )
                    schedulePlaybackStateSync()
                }
            }
        }
    }

    private suspend fun fetchTrackById(songId: String): AudioTrack? {
        return try {
            val songRows = Supabase.client.from("songs")
                .select(
                    columns = Columns.raw("""
                        id,
                        title,
                        duration_seconds,
                        song_path,
                        album_id,
                        albums (
                            id,
                            title,
                            image_path,
                            artists (
                                id,
                                name
                            )
                        )
                    """.trimIndent())
                ) {
                    filter {
                        eq("id", songId)
                    }
                    limit(1)
                }
                .decodeList<SongNested>()

            val s = songRows.firstOrNull() ?: return null
            val song = Song(
                id = s.id,
                title = s.title,
                durationSeconds = s.durationSeconds,
                albumId = s.albumId,
                songPath = s.songPath
            )
            val artistName = s.albums?.artists?.name ?: "Unknown Artist"
            val artistId = s.albums?.artists?.id
            val albumTitle = s.albums?.title
            val imageUrl = LocalStorageManager.resolveImageUri(ImageBucket.ALBUMS, s.albums?.imagePath)
            AudioTrack(
                song = song,
                artistName = artistName,
                imageUrl = imageUrl,
                artistId = artistId,
                albumTitle = albumTitle
            )
        } catch (e: Exception) {
            Log.e("AudioPlayerManager", "fetchTrackById error: ${e.message}", e)
            null
        }
    }

    fun removeFromAutoplayBucket(trackId: String) {
        val list = _playerState.value.autoplay.filter { it.song.id != trackId }
        _playerState.value = _playerState.value.copy(autoplay = list)
        preloadNextTrack()
        schedulePlaybackStateSync()
    }

    fun togglePlayPause() {
        val controller = mediaController ?: return
        if (controller.mediaItemCount == 0 && _playerState.value.currentTrack != null) {
            val track = _playerState.value.currentTrack!!
            playTrackInternal(track)
            if (_playerState.value.currentPositionMs > 0) {
                controller.seekTo(_playerState.value.currentPositionMs)
            }
            checkLowVolume()
            return
        }
        val willPlay = !controller.playWhenReady
        _playerState.value = _playerState.value.copy(isPlaying = willPlay)
        if (willPlay) {
            controller.play()
            checkLowVolume()
        } else {
            controller.pause()
        }
        schedulePlaybackStateSync(immediate = true)
    }

    fun seekTo(positionMs: Long) {
        val controller = mediaController ?: return
        controller.seekTo(positionMs)
        _playerState.value = _playerState.value.copy(currentPositionMs = positionMs)
        schedulePlaybackStateSync(immediate = false)
    }

    fun getCurrentPositionMs(): Long {
        return mediaController?.currentPosition?.coerceAtLeast(0L) ?: _playerState.value.currentPositionMs
    }

    fun resetPlaybackOnLogout() {
        try {
            stopProgressTracker()
            syncJob?.cancel()
            isQueueResolutionIncomplete = false
            mediaController?.let { ctrl ->
                ctrl.stop()
                ctrl.clearMediaItems()
            }
            _playerState.value = PlayerState()
            applicationContext?.getSharedPreferences("playback_snapshot_pref", Context.MODE_PRIVATE)
                ?.edit()
                ?.clear()
                ?.apply()
            Log.i("AudioPlayerManager", "Playback stopped and session reset on logout")
        } catch (e: Exception) {
            Log.w("AudioPlayerManager", "Error resetting playback on logout: ${e.message}")
        }
    }

    private fun startProgressTracker() {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (isActive) {
                val controller = mediaController
                if (controller != null && controller.playbackState == Player.STATE_READY && controller.playWhenReady) {
                    _playerState.value = _playerState.value.copy(
                        currentPositionMs = controller.currentPosition.coerceAtLeast(0L),
                        durationMs = controller.duration.coerceAtLeast(0L)
                    )
                    tickCount++
                    if (tickCount % 40 == 0) {
                        schedulePlaybackStateSync(immediate = false)
                    }
                }
                delay(500)
            }
        }
    }

    private fun stopProgressTracker() {
        progressJob?.cancel()
        progressJob = null
    }

    fun schedulePlaybackStateSync(immediate: Boolean = false) {
        if (isRestoringSession) {
            Log.i("PlaybackSync", "Skipping sync because session is currently being restored")
            return
        }
        val pos = mediaController?.currentPosition?.coerceAtLeast(0L) ?: _playerState.value.currentPositionMs
        if (pos > 0L || mediaController?.isPlaying == true) {
            _playerState.value = _playerState.value.copy(
                currentPositionMs = pos
            )
        }

        // Instant local snapshot persisted immediately to flash storage on every state change
        saveLocalPlaybackSnapshot(pos)

        syncJob?.cancel()
        syncJob = scope.launch(Dispatchers.IO) {
            if (!immediate) {
                delay(500)
            }
            syncPlaybackStateToSupabase()
        }
    }

    private suspend fun syncPlaybackStateToSupabase() {
        if (isQueueResolutionIncomplete) {
            Log.w("PlaybackSync", "Skipping syncPlaybackStateToSupabase because offline queue resolution was incomplete")
            return
        }
        try {
            Log.i("PlaybackSync", "syncPlaybackStateToSupabase START")
            val state = _playerState.value
            val activeSongId = state.currentTrack?.song?.id ?: run {
                Log.w("PlaybackSync", "No active track to sync (state.currentTrack is null)")
                return
            }

            val currentUser = Supabase.client.auth.currentUserOrNull()
            val localUserId = currentUser?.id
                ?: Supabase.client.auth.currentSessionOrNull()?.user?.id
                ?: applicationContext?.let { LocalStorageManager.getActiveLocalUserId(it) }
                ?: "local_user"

            val sourceIds = (state.sourceContextTracks.ifEmpty { state.bucketA })
                .map { it.song.id }
                .filter { it.isNotBlank() }

            val shuffledIds = if (state.isShuffled) {
                state.bucketA.map { it.song.id }.filter { it.isNotBlank() }
            } else {
                emptyList()
            }

            val priorityItems = state.bucketB.map { PriorityQueueItem(id = it.song.id) }.filter { it.id.isNotBlank() }
            val autoplayIds = state.autoplay.map { it.song.id }.filter { it.isNotBlank() }

            val contextInfo = if (!state.activeContextTitle.isNullOrBlank()) {
                ContextInfo(
                    id = state.activeContextId,
                    type = state.activeContextType,
                    title = state.activeContextTitle
                )
            } else null

            val queueStateObj = QueueStateJson(
                ids = sourceIds,
                priority = priorityItems,
                autoplay = autoplayIds,
                isShuffled = state.isShuffled,
                shuffledOrder = shuffledIds,
                isPlayingPriority = state.isPlayingPriority,
                isPlayingAutoplay = state.isPlayingAutoplay,
                lastActiveId = state.lastActiveContextTrack?.song?.id ?: activeSongId,
                context = contextInfo
            )

            val queueStateElement = json.encodeToJsonElement(queueStateObj)
            val currentMs = state.currentPositionMs.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
            val nowIso = java.time.Instant.now().toString()

            // 1. Always persist to Room locally first (offline-safe)
            applicationContext?.let { ctx ->
                try {
                    val db = MuseBuzzDatabase.getInstance(ctx)
                    db.playbackStateDao().savePlaybackState(
                        PlaybackStateEntity(
                            user_id = localUserId,
                            active_song_id = activeSongId,
                            is_playing = state.isPlaying,
                            progress_ms = currentMs,
                            queue_state = queueStateElement.toString(),
                            updated_at = nowIso
                        )
                    )
                } catch (e: Exception) {
                    Log.w("PlaybackSync", "Failed saving playback state to local Room: ${e.message}")
                }
            }

            // 2. If online and authenticated, sync to Supabase using live authenticated user ID only
            if (NetworkMonitor.isCurrentlyOnline() && currentUser != null) {
                val payload = PlaybackStateRow(
                    userId = currentUser.id,
                    activeSongId = activeSongId,
                    isPlaying = state.isPlaying,
                    progressMs = currentMs,
                    queueState = queueStateElement,
                    updatedAt = nowIso
                )
                Log.i("PlaybackSync", "Upserting playback_state: user=${currentUser.id}, song=$activeSongId, progressMs=$currentMs, isPlaying=${state.isPlaying}, isShuffled=${state.isShuffled}")
                Supabase.client.from("playback_state").upsert(payload) {
                    onConflict = "user_id"
                }
                Log.i("PlaybackSync", "SUCCESS: synced playback_state to Supabase for song $activeSongId (progressMs=$currentMs)")
            } else {
                Log.i("PlaybackSync", "Device offline or session unauthenticated: playback state persisted to Room only")
            }

            // Also persist context shuffle & repeat settings to user_context_settings if context is active
            if (!state.activeContextId.isNullOrBlank() && !state.activeContextType.isNullOrBlank()) {
                val contextCanonicalId = "${state.activeContextType}:${state.activeContextId}"
                val repeatStr = when (state.repeatMode) {
                    RepeatMode.OFF -> "off"
                    RepeatMode.ALL -> "context"
                    RepeatMode.ONE -> "one"
                }

                // Save to Room
                applicationContext?.let { ctx ->
                    try {
                        MuseBuzzDatabase.getInstance(ctx).userContextSettingsDao().saveContextSetting(
                            UserContextSettingEntity(
                                user_id = localUserId,
                                context_id = contextCanonicalId,
                                shuffle_mode = state.isShuffled,
                                repeat_mode = repeatStr,
                                updated_at = nowIso,
                                sync_status = if (NetworkMonitor.isCurrentlyOnline() && currentUser != null) SyncStatus.SYNCED else SyncStatus.PENDING_UPDATE
                            )
                        )
                    } catch (e: Exception) {
                        Log.w("PlaybackSync", "Failed saving context setting to local Room: ${e.message}")
                    }
                }

                if (NetworkMonitor.isCurrentlyOnline() && currentUser != null) {
                    try {
                        val contextSetting = UserContextSetting(
                            userId = currentUser.id,
                            contextId = contextCanonicalId,
                            shuffleMode = state.isShuffled,
                            repeatMode = repeatStr,
                            updatedAt = nowIso
                        )
                        Supabase.client.from("user_context_settings").upsert(contextSetting) {
                            onConflict = "user_id,context_id"
                        }
                        Log.i("PlaybackSync", "SUCCESS: synced user_context_settings for $contextCanonicalId: shuffle=${state.isShuffled}, repeat=$repeatStr")
                    } catch (e: Exception) {
                        Log.e("PlaybackSync", "Failed to sync user_context_settings: ${e.message}", e)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("PlaybackSync", "CRITICAL ERROR syncing playback state to Supabase: ${e.message}", e)
        }
    }
}
