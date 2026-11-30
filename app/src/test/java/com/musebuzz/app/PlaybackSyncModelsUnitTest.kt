package com.musebuzz.app

import com.musebuzz.app.data.local.PlaybackOutboxStore
import com.musebuzz.app.data.local.SyncStatus
import com.musebuzz.app.data.local.entities.LikedSongEntity
import com.musebuzz.app.data.local.entities.ListeningHistoryEntity
import com.musebuzz.app.data.local.entities.PlaybackStateEntity
import com.musebuzz.app.data.models.ContextInfo
import com.musebuzz.app.data.models.PlaybackStateRow
import com.musebuzz.app.data.models.PriorityQueueItem
import com.musebuzz.app.data.models.QueueStateJson
import com.musebuzz.app.data.models.Song
import com.musebuzz.app.player.AudioTrack
import com.musebuzz.app.player.LocalPlaybackSnapshot
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackSyncModelsUnitTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    @Test
    fun playbackStateRow_serializesExactSupabaseColumnNames() {
        val queueState = QueueStateJson(
            ids = listOf("song-1", "song-2"),
            priority = listOf(PriorityQueueItem(id = "song-3", uid = "uid-3")),
            autoplay = listOf("song-4"),
            isShuffled = true,
            shuffledOrder = listOf("song-2", "song-1"),
            isPlayingPriority = false,
            isPlayingAutoplay = false,
            lastActiveId = "song-1",
            context = ContextInfo(id = "ctx-1", type = "playlist", title = "Road Trip")
        )
        val row = PlaybackStateRow(
            userId = "user-123",
            activeSongId = "song-1",
            isPlaying = false,
            progressMs = 42500,
            queueState = json.encodeToJsonElement(queueState),
            updatedAt = "2026-11-30T10:15:30Z"
        )

        val raw = json.encodeToString(row)
        val obj = json.parseToJsonElement(raw).jsonObject

        assertEquals("user-123", obj["user_id"]?.jsonPrimitive?.content)
        assertEquals("song-1", obj["active_song_id"]?.jsonPrimitive?.content)
        assertEquals("false", obj["is_playing"]?.jsonPrimitive?.content)
        assertEquals("42500", obj["progress_ms"]?.jsonPrimitive?.content)
        assertEquals("2026-11-30T10:15:30Z", obj["updated_at"]?.jsonPrimitive?.content)
        assertTrue(obj.containsKey("queue_state"))

        val decoded = json.decodeFromString<PlaybackStateRow>(raw)
        assertEquals(row.userId, decoded.userId)
        assertEquals(row.activeSongId, decoded.activeSongId)
        assertEquals(row.progressMs, decoded.progressMs)
        assertEquals(row.updatedAt, decoded.updatedAt)
    }

    @Test
    fun localPlaybackSnapshot_preservesAllQueueBucketsAndTimestamp() {
        val track1 = AudioTrack(
            song = Song(id = "s1", title = "Track One", durationSeconds = 210),
            artistName = "Artist A",
            imageUrl = "cover1.jpg",
            artistId = "art-1",
            albumTitle = "Album X"
        )
        val track2 = AudioTrack(
            song = Song(id = "s2", title = "Track Two", durationSeconds = 180),
            artistName = "Artist B"
        )
        val snapshot = LocalPlaybackSnapshot(
            activeTrack = track1,
            allTracks = listOf(track1, track2),
            bucketATracks = listOf(track1),
            sourceContextTracks = listOf(track1),
            bucketBTracks = listOf(track2),
            autoplayTracks = emptyList(),
            progressMs = 98765L,
            isShuffled = true,
            isPlayingAutoplay = false,
            contextTitle = "Favorites",
            contextId = "liked",
            contextType = "liked",
            contextIdx = 0,
            activeIndex = 0,
            timestamp = 1764480000000L,
            updatedAtIso = "2026-11-30T10:15:30.123Z"
        )

        val encoded = json.encodeToString(snapshot)
        val decoded = json.decodeFromString<LocalPlaybackSnapshot>(encoded)

        assertEquals("s1", decoded.activeTrack.song.id)
        assertEquals(98765L, decoded.progressMs)
        assertEquals(1, decoded.bucketATracks.size)
        assertEquals(1, decoded.bucketBTracks.size)
        assertEquals("2026-11-30T10:15:30.123Z", decoded.updatedAtIso)
        assertTrue(decoded.isShuffled)
        assertFalse(decoded.isPlayingAutoplay)
    }

    @Test
    fun outboxModels_andRoomEntityDefaults_haveExpectedSyncStatus() {
        val playbackEntity = PlaybackStateEntity(
            user_id = "user-1",
            active_song_id = "song-1",
            is_playing = false,
            progress_ms = 12000,
            queue_state = "{}",
            updated_at = "2026-11-30T10:00:00Z"
        )
        val historyEntity = ListeningHistoryEntity(
            id = "hist-1",
            user_id = "user-1",
            song_id = "song-1",
            played_at = "2026-11-30T10:00:00Z"
        )
        val likedEntity = LikedSongEntity(
            user_id = "user-1",
            song_id = "song-1",
            created_at = "2026-11-30T10:00:00Z"
        )

        assertEquals(SyncStatus.SYNCED, playbackEntity.sync_status)
        assertEquals(SyncStatus.SYNCED, historyEntity.sync_status)
        assertEquals(SyncStatus.SYNCED, likedEntity.sync_status)

        val walHistory = PlaybackOutboxStore.PendingHistoryEntry(
            id = "hist-uuid-1",
            ownerUserId = "user-1",
            songId = "song-9",
            contextType = "album",
            playedAt = "2026-11-30T10:05:00Z",
            durationListened = 64,
            skipped = false,
            completed = true
        )
        val decodedHistory = json.decodeFromString<PlaybackOutboxStore.PendingHistoryEntry>(
            json.encodeToString(walHistory)
        )
        assertEquals(walHistory, decodedHistory)
    }
}
