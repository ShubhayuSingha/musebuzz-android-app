package com.musebuzz.app.data

import android.content.Context
import android.widget.Toast
import com.musebuzz.app.data.local.DownloadManager
import com.musebuzz.app.data.local.MuseBuzzDatabase
import com.musebuzz.app.data.local.NetworkMonitor
import com.musebuzz.app.data.local.entities.ArtistEntity
import com.musebuzz.app.data.local.entities.SavedArtistEntity
import com.musebuzz.app.data.models.AlbumNested
import com.musebuzz.app.data.models.ArtistNested
import com.musebuzz.app.data.models.ArtistWithAlbumsAndSongs
import com.musebuzz.app.data.models.GeneratedPlaylist
import com.musebuzz.app.data.models.LikedSongWithRelations
import com.musebuzz.app.data.models.MediaItem
import com.musebuzz.app.data.models.MediaType
import com.musebuzz.app.data.models.Playlist
import com.musebuzz.app.data.models.PlaylistInsertRow
import com.musebuzz.app.data.models.PlaylistSongCheckRow
import com.musebuzz.app.data.models.PlaylistSongInsertRow
import com.musebuzz.app.data.models.PlaylistSongWithRelations
import com.musebuzz.app.data.models.PlaylistUpdateRow
import com.musebuzz.app.data.models.SavedAlbum
import com.musebuzz.app.data.models.SavedArtist
import com.musebuzz.app.data.models.Song
import com.musebuzz.app.data.models.SongNested
import com.musebuzz.app.data.models.UserContextSetting
import com.musebuzz.app.player.AudioPlayerManager
import com.musebuzz.app.player.AudioTrack
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.storage.storage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.musebuzz.app.data.local.ImageBucket
import com.musebuzz.app.data.local.SyncStatus
import com.musebuzz.app.data.local.LocalStorageManager
import com.musebuzz.app.data.local.entities.SavedAlbumEntity
import com.musebuzz.app.data.local.entities.UserContextSettingEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.Instant

object LibraryManager {

    private fun resolveEffectiveUserId(context: Context?): String {
        return Supabase.client.auth.currentUserOrNull()?.id
            ?: context?.let { LocalStorageManager.getActiveLocalUserId(it) }
            ?: "local_user"
    }

    /* =========================
       ALBUMS
    ========================= */

    suspend fun addAlbum(albumId: String, context: Context? = null): Boolean {
        return withContext(Dispatchers.IO) {
            val user = Supabase.client.auth.currentUserOrNull()
            val userId = user?.id ?: resolveEffectiveUserId(context)
            val db = context?.let { MuseBuzzDatabase.getInstance(it) }
            val now = Instant.now().toString()

            val isDownloaded = DownloadManager.isParentDownloaded("album", albumId)
            val entity = SavedAlbumEntity(
                user_id = userId,
                album_id = albumId,
                created_at = now,
                last_accessed_at = now,
                is_downloaded = isDownloaded,
                sync_status = if (NetworkMonitor.isCurrentlyOnline() && user != null) SyncStatus.SYNCED else SyncStatus.PENDING_INSERT
            )

            // Save to Room immediately
            db?.savedAlbumDao()?.insertSavedAlbum(entity)

            // Sync to Supabase if online & logged in
            if (NetworkMonitor.isCurrentlyOnline() && user != null) {
                try {
                    Supabase.client.from("saved_albums").upsert(
                        SavedAlbum(userId = user.id, albumId = albumId, createdAt = now, lastAccessedAt = now)
                    )
                } catch (e: Exception) {
                    android.util.Log.e("LibraryManager", "Failed to sync addAlbum to Supabase: ${e.message}")
                    db?.savedAlbumDao()?.insertSavedAlbum(entity.copy(sync_status = SyncStatus.PENDING_INSERT))
                }
            }

            context?.let { ctx ->
                withContext(Dispatchers.Main) { Toast.makeText(ctx, "Added to Library", Toast.LENGTH_SHORT).show() }
            }
            true
        }
    }

    suspend fun removeAlbum(albumId: String, context: Context? = null): Boolean {
        return withContext(Dispatchers.IO) {
            val user = Supabase.client.auth.currentUserOrNull()
            val db = context?.let { MuseBuzzDatabase.getInstance(it) }

            // Mark PENDING_DELETE in Room immediately so UI updates right away
            val entity = db?.savedAlbumDao()?.getSavedAlbum(albumId)
            if (entity != null) {
                db.savedAlbumDao().insertSavedAlbum(entity.copy(sync_status = SyncStatus.PENDING_DELETE))
            }

            // Sync to Supabase if online & logged in
            if (NetworkMonitor.isCurrentlyOnline() && user != null) {
                try {
                    Supabase.client.from("saved_albums").delete {
                        filter {
                            eq("user_id", user.id)
                            eq("album_id", albumId)
                        }
                    }
                    db?.savedAlbumDao()?.deleteSavedAlbum(albumId)
                } catch (e: Exception) {
                    android.util.Log.e("LibraryManager", "Failed to sync removeAlbum to Supabase: ${e.message}")
                }
            }

            context?.let { ctx ->
                withContext(Dispatchers.Main) { Toast.makeText(ctx, "Removed from Library", Toast.LENGTH_SHORT).show() }
            }
            true
        }
    }

    suspend fun isAlbumSaved(albumId: String, context: Context? = null): Boolean {
        return withContext(Dispatchers.IO) {
            val user = Supabase.client.auth.currentUserOrNull()
            val db = context?.let { MuseBuzzDatabase.getInstance(it) }

            // 1. Check local Room first
            val localSaved = db?.savedAlbumDao()?.getSavedAlbum(albumId)
            if (localSaved != null) {
                return@withContext localSaved.sync_status != SyncStatus.PENDING_DELETE
            }

            // 2. If online and not in Room, check Supabase
            if (NetworkMonitor.isCurrentlyOnline() && user != null) {
                try {
                    val list = Supabase.client.from("saved_albums").select {
                        filter {
                            eq("user_id", user.id)
                            eq("album_id", albumId)
                        }
                        limit(1)
                    }.decodeList<SavedAlbum>()
                    if (list.isNotEmpty()) {
                        val sa = list.first()
                        val entity = SavedAlbumEntity(
                            user_id = user.id,
                            album_id = albumId,
                            created_at = sa.createdAt ?: java.time.Instant.now().toString(),
                            last_accessed_at = sa.lastAccessedAt ?: java.time.Instant.now().toString(),
                            is_downloaded = DownloadManager.isParentDownloaded("album", albumId),
                            sync_status = SyncStatus.SYNCED
                        )
                        db?.savedAlbumDao()?.insertSavedAlbum(entity)
                        return@withContext true
                    }
                } catch (_: Exception) {}
            }
            false
        }
    }

    /* =========================
       ARTISTS
    ========================= */

    suspend fun followArtist(artistId: String, context: Context? = null): Boolean {
        return withContext(Dispatchers.IO) {
            val user = Supabase.client.auth.currentUserOrNull()
            val userId = user?.id ?: resolveEffectiveUserId(context)
            val db = context?.let { MuseBuzzDatabase.getInstance(it) }
            val now = java.time.Instant.now().toString()

            val entity = SavedArtistEntity(
                user_id = userId,
                artist_id = artistId,
                created_at = now,
                last_accessed_at = now,
                sync_status = if (NetworkMonitor.isCurrentlyOnline() && user != null) SyncStatus.SYNCED else SyncStatus.PENDING_INSERT
            )

            // Save to Room immediately
            db?.savedArtistDao()?.insertSavedArtist(entity)

            // Cache artist details in Room if available
            if (db != null) {
                try {
                    val localArtist = db.artistDao().getArtistById(artistId)
                    if (localArtist == null && NetworkMonitor.isCurrentlyOnline()) {
                        val artist = Supabase.client.from("artists").select { filter { eq("id", artistId) } }.decodeSingleOrNull<com.musebuzz.app.data.models.Artist>()
                        if (artist != null) {
                            db.artistDao().insertArtist(
                                ArtistEntity(
                                    id = artist.id,
                                    created_at = artist.createdAt ?: now,
                                    name = artist.name,
                                    image_path = artist.imagePath
                                )
                            )
                        }
                    }
                } catch (_: Exception) {}
            }

            // Sync to Supabase if online & logged in
            if (NetworkMonitor.isCurrentlyOnline() && user != null) {
                try {
                    Supabase.client.from("saved_artists").upsert(
                        SavedArtist(userId = user.id, artistId = artistId, createdAt = now, lastAccessedAt = now)
                    )
                } catch (e: Exception) {
                    android.util.Log.e("LibraryManager", "Failed to sync follow to Supabase: ${e.message}")
                    db?.savedArtistDao()?.insertSavedArtist(entity.copy(sync_status = SyncStatus.PENDING_INSERT))
                }
            }

            context?.let { ctx ->
                withContext(Dispatchers.Main) { Toast.makeText(ctx, "Followed Artist", Toast.LENGTH_SHORT).show() }
            }
            true
        }
    }

    suspend fun unfollowArtist(artistId: String, context: Context? = null): Boolean {
        return withContext(Dispatchers.IO) {
            val user = Supabase.client.auth.currentUserOrNull()
            val userId = user?.id ?: resolveEffectiveUserId(context)
            val db = context?.let { MuseBuzzDatabase.getInstance(it) }

            // 1. Immediately delete from local Room database
            db?.savedArtistDao()?.deleteSavedArtist(artistId)
            db?.savedArtistDao()?.deleteSavedArtistEverywhere(artistId)

            // 2. If online, delete from Supabase; otherwise queue in Room outbox
            if (NetworkMonitor.isCurrentlyOnline() && user != null) {
                try {
                    Supabase.client.from("saved_artists").delete {
                        filter {
                            eq("user_id", user.id)
                            eq("artist_id", artistId)
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("LibraryManager", "Failed to delete from Supabase, queueing PENDING_DELETE: ${e.message}")
                    db?.savedArtistDao()?.insertSavedArtist(
                        SavedArtistEntity(
                            user_id = userId,
                            artist_id = artistId,
                            created_at = java.time.Instant.now().toString(),
                            last_accessed_at = java.time.Instant.now().toString(),
                            sync_status = SyncStatus.PENDING_DELETE
                        )
                    )
                }
            } else {
                // Offline: Queue in outbox as PENDING_DELETE so SyncManager flushes it
                db?.savedArtistDao()?.insertSavedArtist(
                    SavedArtistEntity(
                        user_id = userId,
                        artist_id = artistId,
                        created_at = java.time.Instant.now().toString(),
                        last_accessed_at = java.time.Instant.now().toString(),
                        sync_status = SyncStatus.PENDING_DELETE
                    )
                )
            }

            context?.let { ctx ->
                withContext(Dispatchers.Main) { Toast.makeText(ctx, "Unfollowed Artist", Toast.LENGTH_SHORT).show() }
            }
            true
        }
    }

    suspend fun isArtistSaved(artistId: String, context: Context? = null): Boolean {
        return withContext(Dispatchers.IO) {
            val user = Supabase.client.auth.currentUserOrNull()
            val db = context?.let { MuseBuzzDatabase.getInstance(it) }

            if (db != null) {
                val localSaved = db.savedArtistDao().getSavedArtist(artistId)
                if (localSaved != null) {
                    return@withContext localSaved.sync_status != SyncStatus.PENDING_DELETE
                }
            }

            if (!NetworkMonitor.isCurrentlyOnline() || user == null) {
                return@withContext db?.savedArtistDao()?.isArtistSaved(artistId) ?: false
            }

            try {
                val list = Supabase.client.from("saved_artists").select {
                    filter {
                        eq("user_id", user.id)
                        eq("artist_id", artistId)
                    }
                    limit(1)
                }.decodeList<SavedArtist>()
                list.isNotEmpty()
            } catch (e: Exception) {
                db?.savedArtistDao()?.isArtistSaved(artistId) ?: false
            }
        }
    }

    /* =========================
       GENERATED MIXES
    ========================= */

    suspend fun addMix(mixId: String, context: Context? = null): Boolean {
        return withContext(Dispatchers.IO) {
            val user = Supabase.client.auth.currentUserOrNull()
            val userId = user?.id ?: resolveEffectiveUserId(context)

            val db = context?.let { MuseBuzzDatabase.getInstance(it) }
            val now = Instant.now().toString()
            db?.userContextSettingsDao()?.saveContextSetting(
                UserContextSettingEntity(
                    user_id = userId,
                    context_id = "saved_mix:$mixId",
                    updated_at = now,
                    sync_status = if (NetworkMonitor.isCurrentlyOnline() && user != null) SyncStatus.SYNCED else SyncStatus.PENDING_INSERT
                )
            )

            try {
                if (NetworkMonitor.isCurrentlyOnline() && user != null) {
                    Supabase.client.from("user_context_settings").upsert(
                        UserContextSetting(
                            userId = user.id,
                            contextId = "saved_mix:$mixId",
                            updatedAt = now
                        )
                    )
                }
                context?.let { ctx ->
                    withContext(Dispatchers.Main) { Toast.makeText(ctx, "Added Mix to Library", Toast.LENGTH_SHORT).show() }
                }
                true
            } catch (e: Exception) {
                e.printStackTrace()
                false
            }
        }
    }

    suspend fun removeMix(mixId: String, context: Context? = null): Boolean {
        return withContext(Dispatchers.IO) {
            val user = Supabase.client.auth.currentUserOrNull()
            val db = context?.let { MuseBuzzDatabase.getInstance(it) }
            db?.userContextSettingsDao()?.deleteContextSetting("saved_mix:$mixId")

            try {
                if (NetworkMonitor.isCurrentlyOnline() && user != null) {
                    Supabase.client.from("user_context_settings").delete {
                        filter {
                            eq("user_id", user.id)
                            eq("context_id", "saved_mix:$mixId")
                        }
                    }
                }
                context?.let { ctx ->
                    withContext(Dispatchers.Main) { Toast.makeText(ctx, "Removed Mix from Library", Toast.LENGTH_SHORT).show() }
                }
                true
            } catch (e: Exception) {
                e.printStackTrace()
                false
            }
        }
    }

    suspend fun isMixSaved(mixId: String, context: Context? = null): Boolean {
        return withContext(Dispatchers.IO) {
            val user = Supabase.client.auth.currentUserOrNull()
            val db = context?.let { MuseBuzzDatabase.getInstance(it) }
            val localSetting = db?.userContextSettingsDao()?.getContextSetting("saved_mix:$mixId")
            if (localSetting != null) return@withContext localSetting.sync_status != SyncStatus.PENDING_DELETE
            if (!NetworkMonitor.isCurrentlyOnline() || user == null) return@withContext false
            try {
                val list = Supabase.client.from("user_context_settings").select {
                    filter {
                        eq("user_id", user.id)
                        eq("context_id", "saved_mix:$mixId")
                    }
                    limit(1)
                }.decodeList<UserContextSetting>()
                list.isNotEmpty()
            } catch (e: Exception) {
                false
            }
        }
    }

    /* =========================
       PLAYLISTS
    ========================= */

    suspend fun createPlaylist(
        title: String? = null,
        description: String? = null,
        context: Context? = null
    ): Playlist? {
        return withContext(Dispatchers.IO) {
            val user = Supabase.client.auth.currentUserOrNull()
            val userId = user?.id ?: resolveEffectiveUserId(context)
            val db = context?.let { MuseBuzzDatabase.getInstance(it) }

            // Determine playlist title locally or from count
            val localCount = db?.playlistDao()?.getUserPlaylistsList()?.size ?: 0
            val finalTitle = if (!title.isNullOrBlank()) {
                title.trim()
            } else {
                "My Playlist #${localCount + 1}"
            }
            val finalDesc = description?.trim()?.takeIf { it.isNotBlank() } ?: "New playlist"
            val now = Instant.now().toString()

            if (NetworkMonitor.isCurrentlyOnline() && user != null) {
                try {
                    val insertPayload = PlaylistInsertRow(
                        userId = user.id,
                        title = finalTitle,
                        type = "personal",
                        description = finalDesc,
                        imagePath = null,
                        lastAccessedAt = now,
                        createdAt = now
                    )

                    val created = Supabase.client.from("playlists")
                        .insert(insertPayload) {
                            select()
                        }
                        .decodeSingle<Playlist>()

                    // Cache in Room immediately
                    db?.playlistDao()?.insertPlaylist(
                        com.musebuzz.app.data.local.entities.PlaylistEntity(
                            id = created.id,
                            user_id = user.id,
                            title = created.title,
                            description = created.description,
                            image_path = created.imagePath,
                            type = "personal",
                            sync_status = com.musebuzz.app.data.local.SyncStatus.SYNCED,
                            created_at = created.createdAt ?: now,
                            last_accessed_at = created.lastAccessedAt ?: now,
                            is_downloaded = false
                        )
                    )

                    context?.let { ctx ->
                        withContext(Dispatchers.Main) {
                            Toast.makeText(ctx, "Playlist Created!", Toast.LENGTH_SHORT).show()
                        }
                    }
                    return@withContext created
                } catch (e: Exception) {
                    android.util.Log.w("LibraryManager", "Remote playlist create failed, falling back to offline: ${e.message}")
                }
            }

            // Offline fallback / local creation
            val localId = java.util.UUID.randomUUID().toString()
            val localEntity = com.musebuzz.app.data.local.entities.PlaylistEntity(
                id = localId,
                user_id = userId,
                title = finalTitle,
                description = finalDesc,
                image_path = null,
                type = "personal",
                sync_status = if (user != null) com.musebuzz.app.data.local.SyncStatus.PENDING_INSERT else com.musebuzz.app.data.local.SyncStatus.SYNCED,
                created_at = now,
                last_accessed_at = now,
                is_downloaded = false
            )
            db?.playlistDao()?.insertPlaylist(localEntity)

            context?.let { ctx ->
                withContext(Dispatchers.Main) {
                    Toast.makeText(ctx, "Playlist Created!", Toast.LENGTH_SHORT).show()
                }
            }

            Playlist(
                id = localId,
                title = finalTitle,
                description = finalDesc,
                imagePath = null,
                userId = userId,
                createdAt = now,
                lastAccessedAt = now,
                type = "personal"
            )
        }
    }

    suspend fun updatePlaylist(
        playlistId: String,
        newTitle: String,
        newDescription: String?,
        context: Context? = null
    ): Boolean {
        return withContext(Dispatchers.IO) {
            val user = Supabase.client.auth.currentUserOrNull() ?: return@withContext false
            if (newTitle.isBlank()) {
                context?.let { ctx ->
                    withContext(Dispatchers.Main) { Toast.makeText(ctx, "Title cannot be empty", Toast.LENGTH_SHORT).show() }
                }
                return@withContext false
            }

            try {
                Supabase.client.from("playlists").update(
                    PlaylistUpdateRow(
                        title = newTitle.trim(),
                        description = newDescription?.trim()
                    )
                ) {
                    filter {
                        eq("id", playlistId)
                        eq("user_id", user.id) // STRICT PRIVACY: User can only update their own playlist
                    }
                }

                context?.let { ctx ->
                    withContext(Dispatchers.Main) {
                        Toast.makeText(ctx, "Playlist updated", Toast.LENGTH_SHORT).show()
                    }
                }
                true
            } catch (e: Exception) {
                e.printStackTrace()
                context?.let { ctx ->
                    withContext(Dispatchers.Main) {
                        Toast.makeText(ctx, "Failed to update playlist", Toast.LENGTH_SHORT).show()
                    }
                }
                false
            }
        }
    }

    suspend fun getUserPersonalPlaylists(): List<Playlist> {
        return withContext(Dispatchers.IO) {
            val user = Supabase.client.auth.currentUserOrNull() ?: return@withContext emptyList()
            try {
                Supabase.client.from("playlists").select {
                    filter {
                        eq("user_id", user.id) // STRICT PRIVACY: Only current user's playlists
                        eq("type", "personal")
                    }
                    order("title", Order.ASCENDING)
                }.decodeList<Playlist>()
            } catch (e: Exception) {
                e.printStackTrace()
                emptyList()
            }
        }
    }

    suspend fun addSongToPlaylist(
        playlistId: String,
        songId: String,
        context: Context? = null
    ): Boolean {
        return withContext(Dispatchers.IO) {
            val user = Supabase.client.auth.currentUserOrNull() ?: run {
                context?.let { ctx ->
                    withContext(Dispatchers.Main) { Toast.makeText(ctx, "Please log in", Toast.LENGTH_SHORT).show() }
                }
                return@withContext false
            }

            try {
                // 1. STRICT PRIVACY: Verify that this playlist belongs to the current user!
                val ownPlaylist = Supabase.client.from("playlists").select {
                    filter {
                        eq("id", playlistId)
                        eq("user_id", user.id)
                    }
                    limit(1)
                }.decodeList<Playlist>()

                if (ownPlaylist.isEmpty()) {
                    context?.let { ctx ->
                        withContext(Dispatchers.Main) {
                            Toast.makeText(ctx, "Unauthorized action", Toast.LENGTH_SHORT).show()
                        }
                    }
                    return@withContext false
                }

                // 2. Check for duplicate song in playlist
                val existing = Supabase.client.from("playlist_songs").select {
                    filter {
                        eq("playlist_id", playlistId)
                        eq("song_id", songId)
                    }
                    limit(1)
                }.decodeList<PlaylistSongCheckRow>()

                if (existing.isNotEmpty()) {
                    context?.let { ctx ->
                        withContext(Dispatchers.Main) {
                            Toast.makeText(ctx, "Song already in this playlist", Toast.LENGTH_SHORT).show()
                        }
                    }
                    return@withContext false
                }

                // 3. Count existing songs to compute order
                val existingCount = Supabase.client.from("playlist_songs").select {
                    filter {
                        eq("playlist_id", playlistId)
                    }
                }.decodeList<PlaylistSongCheckRow>().size

                val nextOrder = (existingCount + 1).toDouble()

                // 4. Insert row
                Supabase.client.from("playlist_songs").insert(
                    PlaylistSongInsertRow(
                        playlistId = playlistId,
                        songId = songId,
                        songOrder = nextOrder
                    )
                )

                // Keep Room playlist_songs in sync immediately (no auto-download; user taps Sync manually)
                context?.let { ctx ->
                    MuseBuzzDatabase.getInstance(ctx).playlistDao().insertPlaylistSong(
                        com.musebuzz.app.data.local.entities.PlaylistSongEntity(
                            playlist_id = playlistId,
                            song_id = songId,
                            song_order = nextOrder,
                            created_at = Instant.now().toString(),
                            sync_status = SyncStatus.SYNCED
                        )
                    )
                }

                withContext(Dispatchers.Main) {
                    AudioPlayerManager.syncPlaylistQueue(
                        songId = songId,
                        playlistId = playlistId,
                        action = "add"
                    )
                }

                context?.let { ctx ->
                    withContext(Dispatchers.Main) {
                        Toast.makeText(ctx, "Added to playlist", Toast.LENGTH_SHORT).show()
                    }
                }
                true
            } catch (e: Exception) {
                e.printStackTrace()
                context?.let { ctx ->
                    withContext(Dispatchers.Main) {
                        Toast.makeText(ctx, "Failed to add song", Toast.LENGTH_SHORT).show()
                    }
                }
                false
            }
        }
    }

    suspend fun removeSongFromPlaylist(
        playlistId: String,
        songId: String,
        context: Context? = null
    ): Boolean {
        return withContext(Dispatchers.IO) {
            val user = Supabase.client.auth.currentUserOrNull() ?: return@withContext false

            try {
                // STRICT PRIVACY: Verify that this playlist belongs to the current user!
                val ownPlaylist = Supabase.client.from("playlists").select {
                    filter {
                        eq("id", playlistId)
                        eq("user_id", user.id)
                    }
                    limit(1)
                }.decodeList<Playlist>()

                if (ownPlaylist.isEmpty()) {
                    return@withContext false
                }

                Supabase.client.from("playlist_songs").delete {
                    filter {
                        eq("playlist_id", playlistId)
                        eq("song_id", songId)
                    }
                }

                context?.let { ctx ->
                    MuseBuzzDatabase.getInstance(ctx).playlistDao().removePlaylistSong(playlistId, songId)
                }

                withContext(Dispatchers.Main) {
                    AudioPlayerManager.syncPlaylistQueue(
                        songId = songId,
                        playlistId = playlistId,
                        action = "remove"
                    )
                }

                // Always remove any queue/download reference for this song from this playlist and clean up if unreferenced
                DownloadManager.removeSongDownload(songId, parentType = "playlist", parentId = playlistId)

                context?.let { ctx ->
                    withContext(Dispatchers.Main) {
                        Toast.makeText(ctx, "Removed from playlist", Toast.LENGTH_SHORT).show()
                    }
                }
                true
            } catch (e: Exception) {
                e.printStackTrace()
                false
            }
        }
    }

    suspend fun deletePlaylist(playlistId: String, context: Context? = null): Boolean {
        return withContext(Dispatchers.IO) {
            val user = Supabase.client.auth.currentUserOrNull()
            try {
                // 1. Remove downloads for this playlist and delete orphaned audio files
                DownloadManager.removePlaylistDownload(playlistId)

                // 2. Remove songs and playlist from local Room DB
                context?.let { ctx ->
                    val db = MuseBuzzDatabase.getInstance(ctx)
                    db.playlistDao().clearPlaylistSongs(playlistId)
                    if (NetworkMonitor.isCurrentlyOnline() && user != null) {
                        db.playlistDao().deletePlaylist(playlistId)
                    } else {
                        val existing = db.playlistDao().getPlaylistById(playlistId)
                        if (existing != null) {
                            db.playlistDao().insertPlaylist(existing.copy(sync_status = SyncStatus.PENDING_DELETE))
                        }
                    }
                }

                // 3. Delete from Supabase if online
                if (NetworkMonitor.isCurrentlyOnline() && user != null) {
                    Supabase.client.from("playlists").delete {
                        filter {
                            eq("id", playlistId)
                            eq("user_id", user.id)
                        }
                    }
                }

                context?.let { ctx ->
                    withContext(Dispatchers.Main) { Toast.makeText(ctx, "Deleted Playlist", Toast.LENGTH_SHORT).show() }
                }
                true
            } catch (e: Exception) {
                e.printStackTrace()
                false
            }
        }
    }

    /* =========================
       TRACK RESOLUTION
    ========================= */

    suspend fun resolveTracksForMediaItem(item: MediaItem, context: Context? = null): List<AudioTrack> {
        return withContext<List<AudioTrack>>(Dispatchers.IO) {
            val db = context?.let { MuseBuzzDatabase.getInstance(it) }
            try {
                when (item.type) {
                    MediaType.ALBUM -> {
                        if (db != null) {
                            val localSongs = db.songDao().getSongsByAlbumId(item.id)
                            if (localSongs.isNotEmpty()) {
                                val album = db.albumDao().getAlbumById(item.id)
                                val artist = album?.artist_id?.let { db.artistDao().getArtistById(it) }
                                val artistName = artist?.name ?: "Unknown Artist"
                                val imageUrl = LocalStorageManager.resolveImageUri(
                                    ImageBucket.ALBUMS,
                                    album?.image_path ?: album?.local_image_path
                                )
                                return@withContext localSongs.map { s ->
                                    AudioTrack(
                                        song = Song(
                                            id = s.id,
                                            title = s.title,
                                            durationSeconds = s.duration_seconds,
                                            albumId = s.album_id,
                                            songPath = s.song_path
                                        ),
                                        artistName = artistName,
                                        imageUrl = imageUrl,
                                        artistId = artist?.id,
                                        albumTitle = album?.title
                                    )
                                }
                            }
                        }

                        if (!NetworkMonitor.isCurrentlyOnline()) return@withContext emptyList()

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
                                filter { eq("album_id", item.id) }
                                order("created_at", Order.ASCENDING)
                            }
                            .decodeList<SongNested>()

                        songRows.map { s ->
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
                            AudioTrack(song = song, artistName = artistName, imageUrl = imageUrl, artistId = artistId, albumTitle = albumTitle)
                        }
                    }

                    MediaType.PLAYLIST -> {
                        if (db != null) {
                            val localSongs = db.playlistDao().getSongsForPlaylistOnce(item.id)
                            if (localSongs.isNotEmpty()) {
                                val albumIds = localSongs.mapNotNull { it.album_id }.distinct()
                                val albums = db.albumDao().getAlbumsByIds(albumIds).associateBy { it.id }
                                val artistIds = albums.values.mapNotNull { it.artist_id }.distinct()
                                val artists = db.artistDao().getArtistsByIds(artistIds).associateBy { it.id }

                                return@withContext localSongs.map { s ->
                                    val alb = s.album_id?.let { albums[it] }
                                    val art = alb?.artist_id?.let { artists[it] }
                                    val imageUrl = LocalStorageManager.resolveImageUri(
                                        ImageBucket.ALBUMS,
                                        alb?.image_path ?: alb?.local_image_path
                                    )
                                    AudioTrack(
                                        song = Song(
                                            id = s.id,
                                            title = s.title,
                                            durationSeconds = s.duration_seconds,
                                            albumId = s.album_id,
                                            songPath = s.song_path
                                        ),
                                        artistName = art?.name ?: "Unknown Artist",
                                        imageUrl = imageUrl,
                                        artistId = art?.id,
                                        albumTitle = alb?.title
                                    )
                                }
                            }
                        }

                        if (!NetworkMonitor.isCurrentlyOnline()) return@withContext emptyList()

                        val playlistSongs = Supabase.client.from("playlist_songs")
                            .select(
                                columns = Columns.raw("""
                                    created_at,
                                    song_order,
                                    songs (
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
                                    )
                                """.trimIndent())
                            ) {
                                filter { eq("playlist_id", item.id) }
                                order("song_order", Order.ASCENDING)
                            }
                            .decodeList<PlaylistSongWithRelations>()

                        playlistSongs.mapNotNull { ps ->
                            val s = ps.songs ?: return@mapNotNull null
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
                            AudioTrack(song = song, artistName = artistName, imageUrl = imageUrl, artistId = artistId, albumTitle = albumTitle)
                        }
                    }

                    MediaType.MIX -> {
                        if (db != null) {
                            val mix = db.generatedPlaylistDao().getMixById(item.id)
                            val songIds = mix?.song_ids ?: emptyList()
                            if (songIds.isNotEmpty()) {
                                val localSongs = db.songDao().getSongsByIds(songIds)
                                val songMap = localSongs.associateBy { it.id }
                                val albumIds = localSongs.mapNotNull { it.album_id }.distinct()
                                val albums = db.albumDao().getAlbumsByIds(albumIds).associateBy { it.id }
                                val artistIds = albums.values.mapNotNull { it.artist_id }.distinct()
                                val artists = db.artistDao().getArtistsByIds(artistIds).associateBy { it.id }

                                val tracks = songIds.mapNotNull { id ->
                                    val s = songMap[id] ?: return@mapNotNull null
                                    val alb = s.album_id?.let { albums[it] }
                                    val art = alb?.artist_id?.let { artists[it] }
                                    val imageUrl = LocalStorageManager.resolveImageUri(
                                        ImageBucket.ALBUMS,
                                        alb?.image_path ?: alb?.local_image_path
                                    )
                                    AudioTrack(
                                        song = Song(
                                            id = s.id,
                                            title = s.title,
                                            durationSeconds = s.duration_seconds,
                                            albumId = s.album_id,
                                            songPath = s.song_path
                                        ),
                                        artistName = art?.name ?: "Unknown Artist",
                                        imageUrl = imageUrl,
                                        artistId = art?.id,
                                        albumTitle = alb?.title
                                    )
                                }
                                if (tracks.isNotEmpty()) return@withContext tracks
                            }
                        }

                        if (!NetworkMonitor.isCurrentlyOnline()) return@withContext emptyList()

                        val mix = Supabase.client.from("generated_playlists")
                            .select {
                                filter { eq("id", item.id) }
                            }
                            .decodeSingle<GeneratedPlaylist>()

                        val songIds = mix.songIds ?: emptyList()
                        if (songIds.isEmpty()) return@withContext emptyList()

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
                                filter { isIn("id", songIds) }
                            }
                            .decodeList<SongNested>()

                        val songMap = songRows.associateBy { it.id }
                        songIds.mapNotNull { id ->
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
                            AudioTrack(song = song, artistName = artistName, imageUrl = imageUrl, artistId = artistId, albumTitle = albumTitle)
                        }
                    }

                    MediaType.LIKED -> {
                        val user = Supabase.client.auth.currentUserOrNull()
                        if (db != null) {
                            val localLikedSongs = db.likedSongDao().getLikedSongs().first()
                            if (localLikedSongs.isNotEmpty()) {
                                val albumIds = localLikedSongs.mapNotNull { it.album_id }.distinct()
                                val albums = db.albumDao().getAlbumsByIds(albumIds).associateBy { it.id }
                                val artistIds = albums.values.mapNotNull { it.artist_id }.distinct()
                                val artists = db.artistDao().getArtistsByIds(artistIds).associateBy { it.id }

                                val tracks = localLikedSongs.map { s ->
                                    val alb = s.album_id?.let { albums[it] }
                                    val art = alb?.artist_id?.let { artists[it] }
                                    val imageUrl = LocalStorageManager.resolveImageUri(
                                        ImageBucket.ALBUMS,
                                        alb?.image_path ?: alb?.local_image_path
                                    )
                                    AudioTrack(
                                        song = Song(
                                            id = s.id,
                                            title = s.title,
                                            durationSeconds = s.duration_seconds,
                                            albumId = s.album_id,
                                            songPath = s.song_path
                                        ),
                                        artistName = art?.name ?: "Unknown Artist",
                                        imageUrl = imageUrl,
                                        artistId = art?.id,
                                        albumTitle = alb?.title
                                    )
                                }
                                if (tracks.isNotEmpty()) return@withContext tracks
                            }
                        }

                        if (!NetworkMonitor.isCurrentlyOnline()) return@withContext emptyList()
                        if (user == null) return@withContext emptyList()

                        val likedSongs = Supabase.client.from("liked_songs")
                            .select(
                                columns = Columns.raw("""
                                    created_at,
                                    songs (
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
                                    )
                                """.trimIndent())
                            ) {
                                filter { eq("user_id", user.id) }
                                order("created_at", Order.DESCENDING)
                            }
                            .decodeList<LikedSongWithRelations>()

                        likedSongs.mapNotNull { ls ->
                            val s = ls.songs ?: return@mapNotNull null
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
                            AudioTrack(song = song, artistName = artistName, imageUrl = imageUrl, artistId = artistId, albumTitle = albumTitle)
                        }
                    }

                    MediaType.ARTIST -> {
                        if (db != null) {
                            val localAlbums = db.albumDao().getAlbumsByArtistId(item.id)
                            val artist = db.artistDao().getArtistById(item.id)
                            val artistName = artist?.name ?: "Unknown Artist"
                            if (localAlbums.isNotEmpty()) {
                                val tracks = mutableListOf<AudioTrack>()
                                for (alb in localAlbums) {
                                    val imageUrl = LocalStorageManager.resolveImageUri(
                                        ImageBucket.ALBUMS,
                                        alb.image_path ?: alb.local_image_path
                                    )
                                    val songs = db.songDao().getSongsByAlbumId(alb.id)
                                    songs.forEach { s ->
                                        tracks.add(
                                            AudioTrack(
                                                song = Song(
                                                    id = s.id,
                                                    title = s.title,
                                                    durationSeconds = s.duration_seconds,
                                                    albumId = s.album_id,
                                                    songPath = s.song_path
                                                ),
                                                artistName = artistName,
                                                imageUrl = imageUrl,
                                                artistId = item.id,
                                                albumTitle = alb.title
                                            )
                                        )
                                    }
                                }
                                if (tracks.isNotEmpty()) return@withContext tracks
                            }
                        }

                        if (!NetworkMonitor.isCurrentlyOnline()) return@withContext emptyList()

                        val artistData = Supabase.client.from("artists")
                            .select(
                                columns = Columns.raw("""
                                    id,
                                    name,
                                    image_path,
                                    albums (
                                        id,
                                        title,
                                        image_path,
                                        genre,
                                        release_type,
                                        songs (
                                            id,
                                            title,
                                            duration_seconds,
                                            album_id,
                                            song_path
                                        )
                                    )
                                """.trimIndent())
                            ) {
                                filter { eq("id", item.id) }
                            }
                            .decodeSingle<ArtistWithAlbumsAndSongs>()

                        val tracks = mutableListOf<AudioTrack>()
                        artistData.albums?.forEach { alb ->
                            val albumImageUrl = LocalStorageManager.resolveImageUri(ImageBucket.ALBUMS, alb.imagePath)
                            alb.songs?.forEach { s ->
                                tracks.add(
                                    AudioTrack(
                                        song = s,
                                        artistName = artistData.name,
                                        imageUrl = albumImageUrl,
                                        artistId = artistData.id,
                                        albumTitle = alb.title
                                    )
                                )
                            }
                        }
                        tracks
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                emptyList()
            }
        }
    }

    fun updateLastAccessed(type: MediaType, id: String, context: Context) {
        val scope = CoroutineScope(Dispatchers.IO)
        scope.launch {
            try {
                val now = Instant.now().toString()
                val user = Supabase.client.auth.currentUserOrNull()
                val userId = user?.id ?: resolveEffectiveUserId(context)
                val db = MuseBuzzDatabase.getInstance(context)

                when (type) {
                    MediaType.ALBUM -> {
                        val existing = db.savedAlbumDao().getSavedAlbum(id)
                        // Only update last_accessed_at if the user has actually saved this album to library and it is not pending deletion
                        if (existing != null && existing.sync_status != SyncStatus.PENDING_DELETE) {
                            val isDownloaded = DownloadManager.isParentDownloaded("album", id) || existing.is_downloaded
                            db.savedAlbumDao().updateLastAccessed(
                                albumId = id,
                                lastAccessedAt = now,
                                syncStatus = if (NetworkMonitor.isCurrentlyOnline() && user != null) SyncStatus.SYNCED else SyncStatus.PENDING_INSERT
                            )
                            if (existing.is_downloaded != isDownloaded) {
                                db.savedAlbumDao().updateSavedAlbumDownloaded(id, isDownloaded)
                            }
                            if (NetworkMonitor.isCurrentlyOnline() && user != null) {
                                try {
                                    Supabase.client.from("saved_albums").update(
                                        mapOf("last_accessed_at" to now)
                                    ) {
                                        filter {
                                            eq("user_id", user.id)
                                            eq("album_id", id)
                                        }
                                    }
                                } catch (_: Exception) {}
                            }
                        }
                    }
                    MediaType.PLAYLIST -> {
                        db.playlistDao().updateLastAccessed(id, now)
                        if (NetworkMonitor.isCurrentlyOnline() && user != null) {
                            try {
                                Supabase.client.from("playlists").update(
                                    mapOf("last_accessed_at" to now)
                                ) {
                                    filter { eq("id", id) }
                                }
                            } catch (_: Exception) {}
                        }
                    }
                    MediaType.ARTIST -> {
                        val existing = db.savedArtistDao().getSavedArtist(id)
                        // Only update last_accessed_at if the user has actually saved/followed this artist and it is not pending deletion
                        if (existing != null && existing.sync_status != SyncStatus.PENDING_DELETE) {
                            db.savedArtistDao().updateLastAccessed(
                                artistId = id,
                                lastAccessedAt = now,
                                syncStatus = if (NetworkMonitor.isCurrentlyOnline() && user != null) SyncStatus.SYNCED else SyncStatus.PENDING_INSERT
                            )
                            if (NetworkMonitor.isCurrentlyOnline() && user != null) {
                                try {
                                    Supabase.client.from("saved_artists").update(
                                        mapOf("last_accessed_at" to now)
                                    ) {
                                        filter {
                                            eq("user_id", user.id)
                                            eq("artist_id", id)
                                        }
                                    }
                                } catch (_: Exception) {}
                            }
                        }
                    }
                    MediaType.MIX -> {
                        val existing = db.userContextSettingsDao().getContextSetting("saved_mix:$id")
                        // Only update last_accessed_at if the user has actually saved this mix to library and it is not pending deletion
                        if (existing != null && existing.sync_status != SyncStatus.PENDING_DELETE) {
                            val setting = existing.copy(
                                updated_at = now,
                                sync_status = if (NetworkMonitor.isCurrentlyOnline() && user != null) SyncStatus.SYNCED else SyncStatus.PENDING_INSERT
                            )
                            db.userContextSettingsDao().saveContextSetting(setting)
                            if (NetworkMonitor.isCurrentlyOnline() && user != null) {
                                try {
                                    Supabase.client.from("user_context_settings").update(
                                        mapOf("updated_at" to now)
                                    ) {
                                        filter {
                                            eq("user_id", user.id)
                                            eq("context_id", "saved_mix:$id")
                                        }
                                    }
                                } catch (_: Exception) {}
                            }
                        }
                    }
                    MediaType.LIKED -> {
                        // Liked songs is pinned at position 0
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }
}
