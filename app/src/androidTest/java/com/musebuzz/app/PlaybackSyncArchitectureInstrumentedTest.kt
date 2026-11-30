package com.musebuzz.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.musebuzz.app.data.local.MuseBuzzDatabase
import com.musebuzz.app.data.local.PlaybackOutboxStore
import com.musebuzz.app.data.local.SyncStatus
import com.musebuzz.app.data.local.entities.LikedSongEntity
import com.musebuzz.app.data.local.entities.PlaybackStateEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PlaybackSyncArchitectureInstrumentedTest {

    private lateinit var testRunPrefix: String
    private lateinit var isolatedContext: Context
    private lateinit var inMemoryDb: MuseBuzzDatabase
    private val tempDbNames = mutableListOf<String>()
    private val usedPrefNames = mutableSetOf<String>()

    /**
     * Isolates all SharedPreferences (even via context.applicationContext) so tests
     * never touch the live user's session, outbox, or playback snapshots on the device.
     */
    private inner class IsolatedPrefsContext(base: Context) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this

        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val prefixed = "${testRunPrefix}_$name"
            usedPrefNames.add(prefixed)
            return super.getSharedPreferences(prefixed, mode)
        }
    }

    @Before
    fun setUp() {
        val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
        testRunPrefix = "test_iso_${UUID.randomUUID().toString().take(8)}"
        isolatedContext = IsolatedPrefsContext(baseContext)
        inMemoryDb = Room.inMemoryDatabaseBuilder(isolatedContext, MuseBuzzDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        inMemoryDb.close()
        val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
        usedPrefNames.forEach { prefName ->
            baseContext.deleteSharedPreferences(prefName)
        }
        tempDbNames.forEach { dbName ->
            baseContext.deleteDatabase(dbName)
        }
    }

    @Test
    fun migration3To4_preservesExistingPlaybackStateRowAndDefaultsSyncStatusToSynced() = runBlocking {
        val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
        val dbName = "test_migration_3_4_${UUID.randomUUID().toString().take(8)}.db"
        tempDbNames.add(dbName)

        // 1. Let Room create all tables at v4 first, then downgrade playback_state to exact v3 schema.
        val initialDb = Room.databaseBuilder(baseContext, MuseBuzzDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        initialDb.openHelper.writableDatabase
        initialDb.close()

        val dbFile = baseContext.getDatabasePath(dbName)
        val sqlite = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
        sqlite.use { sql ->
            sql.execSQL("DROP TABLE playback_state")
            sql.execSQL(
                """
                CREATE TABLE playback_state (
                    user_id TEXT NOT NULL PRIMARY KEY,
                    active_song_id TEXT,
                    is_playing INTEGER,
                    progress_ms INTEGER,
                    queue_state TEXT,
                    updated_at TEXT NOT NULL
                )
                """.trimIndent()
            )
            sql.execSQL(
                """
                INSERT INTO playback_state (user_id, active_song_id, is_playing, progress_ms, queue_state, updated_at)
                VALUES ('user-mig-1', 'song-mig-99', 0, 54321, '{"ids":["song-mig-99"]}', '2026-11-30T09:00:00Z')
                """.trimIndent()
            )
            sql.version = 3
        }

        // 2. Re-open with MIGRATION_3_4 ONLY (no fallbackToDestructiveMigration) to prove non-destructive upgrade.
        val migratedDb = Room.databaseBuilder(baseContext, MuseBuzzDatabase::class.java, dbName)
            .addMigrations(MuseBuzzDatabase.MIGRATION_3_4)
            .allowMainThreadQueries()
            .build()

        try {
            val row = migratedDb.playbackStateDao().getPlaybackStateForUser("user-mig-1")
            assertNotNull("Existing playback_state row should survive migration 3->4", row)
            assertEquals("song-mig-99", row!!.active_song_id)
            assertEquals(54321, row.progress_ms)
            assertEquals(SyncStatus.SYNCED, row.sync_status)
        } finally {
            migratedDb.close()
        }
    }

    @Test
    fun outboxWal_commitAndPromoteToRoom_deduplicatesHistoryMarksPendingAndClearsWal() = runBlocking {
        PlaybackOutboxStore.commitPendingPlayback(
            isolatedContext,
            PlaybackOutboxStore.PendingPlaybackEntry(
                ownerUserId = "user-A",
                activeSongId = "song-101",
                isPlaying = false,
                progressMs = 31200,
                queueStateJson = """{"ids":["song-101","song-102"]}""",
                updatedAtIso = "2026-11-30T10:10:00Z"
            )
        )

        PlaybackOutboxStore.appendPendingHistory(
            isolatedContext,
            PlaybackOutboxStore.PendingHistoryEntry(
                id = "hist-1",
                ownerUserId = "user-A",
                songId = "song-100",
                contextType = "playlist",
                playedAt = "2026-11-30T10:05:00Z",
                durationListened = 45,
                skipped = false,
                completed = false
            )
        )
        // Same ID appended again should update/deduplicate rather than creating two rows
        PlaybackOutboxStore.appendPendingHistory(
            isolatedContext,
            PlaybackOutboxStore.PendingHistoryEntry(
                id = "hist-1",
                ownerUserId = "user-A",
                songId = "song-100",
                contextType = "playlist",
                playedAt = "2026-11-30T10:05:00Z",
                durationListened = 90,
                skipped = false,
                completed = true
            )
        )
        PlaybackOutboxStore.appendPendingHistory(
            isolatedContext,
            PlaybackOutboxStore.PendingHistoryEntry(
                id = "hist-2",
                ownerUserId = "user-A",
                songId = "song-101",
                contextType = "playlist",
                playedAt = "2026-11-30T10:09:00Z",
                durationListened = 31,
                skipped = false,
                completed = false
            )
        )

        assertTrue(PlaybackOutboxStore.hasPendingEntries(isolatedContext))

        PlaybackOutboxStore.promoteToRoom(
            context = isolatedContext,
            db = inMemoryDb,
            verifiedUserId = "user-A"
        )

        val pb = inMemoryDb.playbackStateDao().getPlaybackStateForUser("user-A")
        assertNotNull(pb)
        assertEquals("song-101", pb!!.active_song_id)
        assertEquals(31200, pb.progress_ms)
        assertEquals(SyncStatus.PENDING_UPDATE, pb.sync_status)

        val pendingHistory = inMemoryDb.listeningHistoryDao().getPendingHistory()
        assertEquals(2, pendingHistory.size)
        assertEquals("hist-1", pendingHistory[0].id)
        assertEquals(90, pendingHistory[0].duration_listened)
        assertEquals(true, pendingHistory[0].completed)
        assertEquals(SyncStatus.PENDING_INSERT, pendingHistory[0].sync_status)
        assertEquals("hist-2", pendingHistory[1].id)

        assertFalse("WAL should be cleared after promotion to Room", PlaybackOutboxStore.hasPendingEntries(isolatedContext))
    }

    @Test
    fun outboxWal_discardsForeignUserEntriesOnAccountSwitch() = runBlocking {
        PlaybackOutboxStore.commitPendingPlayback(
            isolatedContext,
            PlaybackOutboxStore.PendingPlaybackEntry(
                ownerUserId = "user-A",
                activeSongId = "song-A",
                isPlaying = false,
                progressMs = 15000,
                queueStateJson = "{}",
                updatedAtIso = "2026-11-30T10:00:00Z"
            )
        )
        PlaybackOutboxStore.appendPendingHistory(
            isolatedContext,
            PlaybackOutboxStore.PendingHistoryEntry(
                id = "hist-foreign",
                ownerUserId = "user-A",
                songId = "song-A",
                contextType = null,
                playedAt = "2026-11-30T10:00:00Z",
                durationListened = 20,
                skipped = false,
                completed = false
            )
        )

        // Active user is now user-B
        PlaybackOutboxStore.promoteToRoom(
            context = isolatedContext,
            db = inMemoryDb,
            verifiedUserId = "user-B"
        )

        assertNull(inMemoryDb.playbackStateDao().getPlaybackState())
        assertTrue(inMemoryDb.listeningHistoryDao().getPendingHistory().isEmpty())
        assertFalse(PlaybackOutboxStore.hasPendingEntries(isolatedContext))
    }

    @Test
    fun outboxWal_doesNotOverwriteNewerRoomPlaybackState() = runBlocking {
        inMemoryDb.playbackStateDao().savePlaybackState(
            PlaybackStateEntity(
                user_id = "user-A",
                active_song_id = "song-newer",
                is_playing = false,
                progress_ms = 75000,
                queue_state = "{}",
                updated_at = "2026-11-30T12:00:00Z",
                sync_status = SyncStatus.PENDING_UPDATE
            )
        )

        PlaybackOutboxStore.commitPendingPlayback(
            isolatedContext,
            PlaybackOutboxStore.PendingPlaybackEntry(
                ownerUserId = "user-A",
                activeSongId = "song-older",
                isPlaying = true,
                progressMs = 10000,
                queueStateJson = "{}",
                updatedAtIso = "2026-11-30T11:59:00Z"
            )
        )

        PlaybackOutboxStore.promoteToRoom(isolatedContext, inMemoryDb, verifiedUserId = "user-A")

        val pb = inMemoryDb.playbackStateDao().getPlaybackStateForUser("user-A")
        assertNotNull(pb)
        assertEquals("song-newer", pb!!.active_song_id)
        assertEquals(75000, pb.progress_ms)
        assertFalse(PlaybackOutboxStore.hasPendingEntries(isolatedContext))
    }

    @Test
    fun daos_enforceSingleUserPlaybackAndPreservePendingLikesWhenPruningStaleSyncedLikes() = runBlocking {
        // 1. Single-user playback_state enforcement
        inMemoryDb.playbackStateDao().savePlaybackState(
            PlaybackStateEntity(
                user_id = "user-old",
                active_song_id = "s-old",
                updated_at = "2026-11-30T08:00:00Z",
                sync_status = SyncStatus.SYNCED
            )
        )
        inMemoryDb.playbackStateDao().savePlaybackState(
            PlaybackStateEntity(
                user_id = "user-current",
                active_song_id = "s-cur",
                updated_at = "2026-11-30T10:00:00Z",
                sync_status = SyncStatus.PENDING_UPDATE
            )
        )
        inMemoryDb.playbackStateDao().deleteOtherUsersPlaybackState("user-current")

        assertNull(inMemoryDb.playbackStateDao().getPlaybackStateForUser("user-old"))
        assertNotNull(inMemoryDb.playbackStateDao().getPendingPlaybackState())

        // Mark synced with exact updated_at
        inMemoryDb.playbackStateDao().markPlaybackStateSynced("user-current", "2026-11-30T10:00:00Z")
        assertNull(inMemoryDb.playbackStateDao().getPendingPlaybackState())

        // 2. Liked songs pruning preserves pending local toggles
        inMemoryDb.likedSongDao().insertLikedSongs(
            listOf(
                LikedSongEntity("user-current", "song-keep-synced", "2026-11-30T09:00:00Z", SyncStatus.SYNCED),
                LikedSongEntity("user-current", "song-stale-unliked-remotely", "2026-11-30T09:00:00Z", SyncStatus.SYNCED),
                LikedSongEntity("user-current", "song-local-pending-like", "2026-11-30T09:05:00Z", SyncStatus.PENDING_INSERT),
                LikedSongEntity("user-current", "song-local-pending-unlike", "2026-11-30T09:06:00Z", SyncStatus.PENDING_DELETE)
            )
        )

        // Remote currently only has song-keep-synced
        inMemoryDb.likedSongDao().deleteSyncedLikesNotIn(listOf("song-keep-synced"))

        val visibleLikedIds = inMemoryDb.likedSongDao().getAllLikedSongIds().first().toSet()
        assertTrue(visibleLikedIds.contains("song-keep-synced"))
        assertTrue(visibleLikedIds.contains("song-local-pending-like"))
        assertFalse(visibleLikedIds.contains("song-stale-unliked-remotely"))
        assertFalse(visibleLikedIds.contains("song-local-pending-unlike"))

        // Pending unlike row must still exist for outbound sync flush
        val pendingLikes = inMemoryDb.likedSongDao().getPendingLikedSongs().map { it.song_id }.toSet()
        assertEquals(setOf("song-local-pending-like", "song-local-pending-unlike"), pendingLikes)
    }

    @Test
    fun outboxWal_clearIfNotNewerThan_and_removePendingHistory_preserveNewerEntries() {
        PlaybackOutboxStore.commitPendingPlayback(
            isolatedContext,
            PlaybackOutboxStore.PendingPlaybackEntry(
                ownerUserId = "user-A",
                activeSongId = "song-new",
                isPlaying = false,
                progressMs = 22000,
                queueStateJson = "{}",
                updatedAtIso = "2026-11-30T10:00:10Z"
            )
        )

        // Older timestamp must NOT erase newer WAL entry
        PlaybackOutboxStore.clearPendingPlaybackIfNotNewerThan(isolatedContext, "2026-11-30T10:00:05Z")
        assertTrue(PlaybackOutboxStore.hasPendingEntries(isolatedContext))

        // Equal/newer timestamp SHOULD clear WAL entry
        PlaybackOutboxStore.clearPendingPlaybackIfNotNewerThan(isolatedContext, "2026-11-30T10:00:10Z")
        assertFalse(PlaybackOutboxStore.hasPendingEntries(isolatedContext))

        PlaybackOutboxStore.appendPendingHistory(
            isolatedContext,
            PlaybackOutboxStore.PendingHistoryEntry(
                id = "h1",
                ownerUserId = "user-A",
                songId = "s1",
                playedAt = "2026-11-30T10:00:00Z",
                durationListened = 20,
                skipped = true,
                completed = false
            )
        )
        PlaybackOutboxStore.appendPendingHistory(
            isolatedContext,
            PlaybackOutboxStore.PendingHistoryEntry(
                id = "h2",
                ownerUserId = "user-A",
                songId = "s2",
                playedAt = "2026-11-30T10:01:00Z",
                durationListened = 40,
                skipped = false,
                completed = false
            )
        )

        PlaybackOutboxStore.removePendingHistory(isolatedContext, "h1")
        assertTrue(PlaybackOutboxStore.hasPendingEntries(isolatedContext))
        PlaybackOutboxStore.removePendingHistory(isolatedContext, "h2")
        assertFalse(PlaybackOutboxStore.hasPendingEntries(isolatedContext))
    }
}
