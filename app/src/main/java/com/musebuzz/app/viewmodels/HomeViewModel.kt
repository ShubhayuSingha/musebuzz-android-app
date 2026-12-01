package com.musebuzz.app.viewmodels

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.musebuzz.app.data.Supabase
import com.musebuzz.app.data.local.ImageBucket
import com.musebuzz.app.data.local.LocalStorageManager
import com.musebuzz.app.data.local.MuseBuzzDatabase
import com.musebuzz.app.data.local.NetworkMonitor
import com.musebuzz.app.data.local.SyncStatus
import com.musebuzz.app.data.local.entities.AlbumEntity
import com.musebuzz.app.data.local.entities.ArtistEntity
import com.musebuzz.app.data.local.entities.GeneratedPlaylistEntity
import com.musebuzz.app.data.local.entities.PlaylistEntity
import com.musebuzz.app.data.local.entities.SavedAlbumEntity
import com.musebuzz.app.data.local.entities.SavedArtistEntity
import com.musebuzz.app.data.local.entities.SongEntity
import com.musebuzz.app.data.local.entities.UserContextSettingEntity
import com.musebuzz.app.data.models.Album
import com.musebuzz.app.data.models.AlbumWithSongsAndArtist
import com.musebuzz.app.data.models.GeneratedPlaylist
import com.musebuzz.app.data.models.MediaItem
import com.musebuzz.app.data.models.MediaType
import com.musebuzz.app.data.models.Playlist
import com.musebuzz.app.data.models.SavedAlbumWithRelations
import com.musebuzz.app.data.models.SavedArtistWithRelations
import com.musebuzz.app.data.models.SongNested
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.storage.storage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

private data class TimedMediaItem(
    val item: MediaItem,
    val lastAccessedAt: String?
)

class HomeViewModel(application: Application) : AndroidViewModel(application) {

    private val _userName = MutableStateFlow<String?>(null)
    val userName: StateFlow<String?> = _userName

    private val _jumpBackIn = MutableStateFlow<List<MediaItem>>(emptyList())
    val jumpBackIn: StateFlow<List<MediaItem>> = _jumpBackIn

    private val _madeForYou = MutableStateFlow<List<MediaItem>>(emptyList())
    val madeForYou: StateFlow<List<MediaItem>> = _madeForYou

    private val _yourPlaylists = MutableStateFlow<List<MediaItem>>(emptyList())
    val yourPlaylists: StateFlow<List<MediaItem>> = _yourPlaylists

    private val _newestAlbums = MutableStateFlow<List<MediaItem>>(emptyList())
    val newestAlbums: StateFlow<List<MediaItem>> = _newestAlbums

    private val _isLoading = MutableStateFlow(true)
    val isLoading: StateFlow<Boolean> = _isLoading

    init {
        loadHomeData()
    }

    fun refreshFromRoom() {
        if (_isLoading.value) return
        viewModelScope.launch {
            val db = MuseBuzzDatabase.getInstance(getApplication())
            val currentUser = Supabase.client.auth.currentUserOrNull()
            val userId = currentUser?.id ?: LocalStorageManager.getActiveLocalUserId(getApplication())
            withContext(Dispatchers.IO) {
                try {
                    loadFromRoom(db, userId)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }

    fun loadHomeData(force: Boolean = false) {
        viewModelScope.launch {
            if (!force && (_jumpBackIn.value.isNotEmpty() || _madeForYou.value.isNotEmpty() || _yourPlaylists.value.isNotEmpty() || _newestAlbums.value.isNotEmpty())) {
                _isLoading.value = false
                return@launch
            }
            _isLoading.value = true
            val db = MuseBuzzDatabase.getInstance(getApplication())
            val currentUser = Supabase.client.auth.currentUserOrNull()

            // 1. Fetch User Name
            val metadata = currentUser?.userMetadata
            val name = metadata?.get("full_name")?.jsonPrimitive?.contentOrNull
                ?: metadata?.get("name")?.jsonPrimitive?.contentOrNull
                ?: currentUser?.email?.substringBefore("@")
            _userName.value = name

            val userId = currentUser?.id
            val effectiveUserId = userId ?: LocalStorageManager.getActiveLocalUserId(getApplication())
            val isOnline = NetworkMonitor.isCurrentlyOnline()

            if (isOnline) {
                // When online: do NOT show cached Room data for a split second!
                // Fetch fresh data from Supabase within a 2.5s window.
                val remoteSuccess = try {
                    withTimeoutOrNull(2500L) {
                        coroutineScope {
                            val jbiDeferred = async { if (userId != null) fetchJumpBackIn(userId, db) }
                            val mfyDeferred = async { if (userId != null) fetchMadeForYou(userId, db) }
                            val plDeferred = async { if (userId != null) fetchYourPlaylists(userId, db) }
                            val albDeferred = async { fetchNewestAlbums(db) }
                            jbiDeferred.await()
                            mfyDeferred.await()
                            plDeferred.await()
                            albDeferred.await()
                        }
                    } != null
                } catch (e: Exception) {
                    e.printStackTrace()
                    false
                }

                // If remote fetch timed out (> 2.5s) or failed, fall back to Room DB!
                if (!remoteSuccess) {
                    withContext(Dispatchers.IO) {
                        try {
                            loadFromRoom(db, effectiveUserId)
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                    }
                }
                _isLoading.value = false
            } else {
                // When offline: Immediately load from Room DB with zero skeletons and zero delay
                withContext(Dispatchers.IO) {
                    try {
                        loadFromRoom(db, effectiveUserId)
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
                _isLoading.value = false
            }
        }
    }

    private suspend fun loadFromRoom(db: MuseBuzzDatabase, userId: String?) {
        val timedItems = mutableListOf<TimedMediaItem>()

        val localSavedAlbums = db.savedAlbumDao().getAllAvailableAlbumsWithAccess()
        val artistIds = localSavedAlbums.mapNotNull { it.artist_id }.distinct()
        val artistMap = db.artistDao().getArtistsByIds(artistIds).associateBy { it.id }

        for (album in localSavedAlbums) {
            val url = LocalStorageManager.resolveImageUri(
                ImageBucket.ALBUMS,
                album.image_path ?: album.local_image_path
            )
            val artistName = album.artist_id?.let { artistMap[it]?.name } ?: "Unknown Artist"
            timedItems.add(
                TimedMediaItem(
                    item = MediaItem(album.id, album.title ?: "Album", "Album • $artistName", MediaType.ALBUM, url),
                    lastAccessedAt = album.last_accessed_at ?: album.created_at
                )
            )
        }

        val localSavedArtists = db.savedArtistDao().getAllAvailableArtistsWithAccess()
        for (artist in localSavedArtists) {
            val url = LocalStorageManager.resolveImageUri(
                ImageBucket.ARTISTS,
                artist.image_path ?: artist.local_image_path
            )
            timedItems.add(
                TimedMediaItem(
                    item = MediaItem(artist.id, artist.name ?: "Artist", "Artist", MediaType.ARTIST, url),
                    lastAccessedAt = artist.last_accessed_at ?: artist.created_at
                )
            )
        }

        val localPlaylists = db.playlistDao().getAllAvailablePlaylists()
        for (pl in localPlaylists) {
            val url = LocalStorageManager.resolveImageUri(
                ImageBucket.PLAYLISTS,
                pl.image_path ?: pl.local_image_path
            )
            timedItems.add(
                TimedMediaItem(
                    item = MediaItem(pl.id, pl.title ?: "Playlist", pl.description ?: "Playlist • You", MediaType.PLAYLIST, url),
                    lastAccessedAt = pl.last_accessed_at ?: pl.created_at
                )
            )
        }

        val plItems = localPlaylists.map { pl ->
            val url = LocalStorageManager.resolveImageUri(
                ImageBucket.PLAYLISTS,
                pl.image_path ?: pl.local_image_path
            )
            MediaItem(
                id = pl.id,
                title = pl.title ?: "Playlist",
                subtitle = pl.description ?: "Playlist • You",
                type = MediaType.PLAYLIST,
                imageUrl = url
            )
        }
        if (plItems.isNotEmpty()) {
            _yourPlaylists.value = plItems
        }

        val localMixes = db.generatedPlaylistDao().getAllAvailableMixes()
        for (mix in localMixes) {
            val setting = db.userContextSettingsDao().getContextSetting("saved_mix:${mix.id}")
            val accessTime = setting?.updated_at ?: mix.created_at
            timedItems.add(
                TimedMediaItem(
                    item = MediaItem(
                        id = mix.id,
                        title = mix.title,
                        subtitle = mix.description ?: "Mix • Made for you",
                        type = MediaType.MIX,
                        imageUrl = LocalStorageManager.resolveImageUri(ImageBucket.ALBUMS, mix.image_url)
                    ),
                    lastAccessedAt = accessTime
                )
            )
        }

        val mixItems = localMixes.map { mix ->
            MediaItem(
                id = mix.id,
                title = mix.title,
                subtitle = mix.description ?: "Mix • Made for you",
                type = MediaType.MIX,
                imageUrl = LocalStorageManager.resolveImageUri(ImageBucket.ALBUMS, mix.image_url)
            )
        }
        if (mixItems.isNotEmpty()) {
            _madeForYou.value = mixItems
        }

        val likedCard = MediaItem("liked", "Liked Songs", "Playlist • You", MediaType.LIKED)
        val sortedJumpItems = timedItems.sortedByDescending { it.lastAccessedAt ?: "" }.map { it.item }
        _jumpBackIn.value = (listOf(likedCard) + sortedJumpItems).take(10)

        val cachedFeed = db.userContextSettingsDao().getContextSetting("home:newest_albums")
        val feedAlbumIds = cachedFeed?.repeat_mode?.split(",")?.filter { it.isNotBlank() } ?: emptyList()
        val recentAlbums = if (feedAlbumIds.isNotEmpty()) {
            val albumMap = db.albumDao().getAlbumsByIds(feedAlbumIds).associateBy { it.id }
            feedAlbumIds.mapNotNull { albumMap[it] }
        } else {
            db.albumDao().getRecentAlbums()
        }

        if (recentAlbums.isNotEmpty()) {
            _newestAlbums.value = recentAlbums.map { album ->
                val url = LocalStorageManager.resolveImageUri(
                    ImageBucket.ALBUMS,
                    album.image_path ?: album.local_image_path
                )
                MediaItem(
                    id = album.id,
                    title = album.title ?: "Album",
                    subtitle = "Album",
                    type = MediaType.ALBUM,
                    imageUrl = url
                )
            }
        }
    }

    private suspend fun fetchJumpBackIn(userId: String, db: MuseBuzzDatabase) {
        try {
            // 1. Saved Albums (Single relational query with nested artists and songs)
            val savedAlbums = Supabase.client.from("saved_albums")
                .select(
                    columns = Columns.raw("""
                        user_id,
                        album_id,
                        last_accessed_at,
                        albums (
                            id,
                            title,
                            image_path,
                            genre,
                            release_type,
                            artists (
                                id,
                                name,
                                image_path
                            ),
                            songs (
                                id,
                                title,
                                duration_seconds,
                                song_path,
                                lyrics_snippet,
                                created_at
                            )
                        )
                    """.trimIndent())
                ) {
                    filter { eq("user_id", userId) }
                    limit(10)
                    order("last_accessed_at", Order.DESCENDING)
                }
                .decodeList<SavedAlbumWithRelations>()

            val albumEntities = mutableListOf<AlbumEntity>()
            val savedAlbumEntities = mutableListOf<SavedAlbumEntity>()
            val artistEntitiesFromAlbums = mutableListOf<ArtistEntity>()
            val songEntitiesFromAlbums = mutableListOf<SongEntity>()

            for (sa in savedAlbums) {
                val album = sa.albums ?: continue
                val existing = db.savedAlbumDao().getSavedAlbum(album.id)
                if (existing?.sync_status == SyncStatus.PENDING_DELETE) continue
                val isDownloaded = existing?.is_downloaded ?: (db.songDao().getSongsByAlbumId(album.id).any { it.is_downloaded })
                val finalLastAccessed = if (existing != null && (existing.last_accessed_at > (sa.lastAccessedAt ?: ""))) {
                    existing.last_accessed_at
                } else {
                    sa.lastAccessedAt ?: existing?.last_accessed_at ?: java.time.Instant.now().toString()
                }

                album.artists?.let { art ->
                    if (!art.id.isNullOrBlank()) {
                        val existingArt = db.artistDao().getArtistById(art.id)
                        artistEntitiesFromAlbums.add(
                            ArtistEntity(
                                id = art.id,
                                created_at = existingArt?.created_at ?: java.time.Instant.now().toString(),
                                name = art.name,
                                image_path = art.imagePath,
                                local_image_path = existingArt?.local_image_path
                            )
                        )
                    }
                }

                val existingAlbumObj = db.albumDao().getAlbumById(album.id)
                albumEntities.add(
                    AlbumEntity(
                        id = album.id,
                        created_at = album.createdAt ?: existingAlbumObj?.created_at ?: java.time.Instant.now().toString(),
                        title = album.title,
                        image_path = album.imagePath,
                        artist_id = album.artists?.id,
                        genre = album.genre,
                        release_type = album.releaseType,
                        local_image_path = existingAlbumObj?.local_image_path
                    )
                )
                savedAlbumEntities.add(
                    SavedAlbumEntity(
                        user_id = userId,
                        album_id = album.id,
                        created_at = existing?.created_at ?: java.time.Instant.now().toString(),
                        last_accessed_at = finalLastAccessed,
                        is_downloaded = isDownloaded,
                        sync_status = if (existing != null && existing.last_accessed_at > (sa.lastAccessedAt ?: "")) SyncStatus.PENDING_INSERT else SyncStatus.SYNCED
                    )
                )

                album.songs?.forEach { s ->
                    val existingSong = db.songDao().getSongById(s.id)
                    songEntitiesFromAlbums.add(
                        SongEntity(
                            id = s.id,
                            created_at = s.createdAt ?: java.time.Instant.now().toString(),
                            title = s.title,
                            duration_seconds = s.durationSeconds,
                            album_id = album.id,
                            song_path = s.songPath,
                            language = existingSong?.language,
                            tags = existingSong?.tags,
                            lyrics_snippet = s.lyricsSnippet ?: existingSong?.lyrics_snippet,
                            narration_text = existingSong?.narration_text,
                            local_audio_path = existingSong?.local_audio_path,
                            is_downloaded = existingSong?.is_downloaded ?: false,
                            downloaded_at = existingSong?.downloaded_at
                        )
                    )
                }
            }

            // Cache in Room
            withContext(Dispatchers.IO) {
                try {
                    db.artistDao().insertArtists(artistEntitiesFromAlbums.distinctBy { it.id })
                    db.albumDao().insertAlbums(albumEntities)
                    db.songDao().insertSongs(songEntitiesFromAlbums.distinctBy { it.id })
                    db.savedAlbumDao().insertSavedAlbums(savedAlbumEntities)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }

            // 2. Saved Artists (Single relational query)
            val savedArtists = Supabase.client.from("saved_artists")
                .select(
                    columns = Columns.raw("""
                        user_id,
                        artist_id,
                        last_accessed_at,
                        artists (
                            id,
                            name,
                            image_path
                        )
                    """.trimIndent())
                ) {
                    filter { eq("user_id", userId) }
                    limit(10)
                    order("last_accessed_at", Order.DESCENDING)
                }
                .decodeList<SavedArtistWithRelations>()

            val artistEntities = mutableListOf<ArtistEntity>()
            val savedArtistEntities = mutableListOf<SavedArtistEntity>()

            for (sar in savedArtists) {
                val artist = sar.artists ?: continue
                val existing = db.savedArtistDao().getSavedArtist(artist.id)
                if (existing?.sync_status == SyncStatus.PENDING_DELETE) continue
                val finalLastAccessed = if (existing != null && (existing.last_accessed_at > (sar.lastAccessedAt ?: ""))) {
                    existing.last_accessed_at
                } else {
                    sar.lastAccessedAt ?: existing?.last_accessed_at ?: java.time.Instant.now().toString()
                }

                val existingArtObj = db.artistDao().getArtistById(artist.id)
                artistEntities.add(
                    ArtistEntity(
                        id = artist.id,
                        created_at = existingArtObj?.created_at ?: java.time.Instant.now().toString(),
                        name = artist.name,
                        image_path = artist.imagePath,
                        local_image_path = existingArtObj?.local_image_path
                    )
                )
                savedArtistEntities.add(
                    SavedArtistEntity(
                        user_id = userId,
                        artist_id = artist.id,
                        created_at = existing?.created_at ?: java.time.Instant.now().toString(),
                        last_accessed_at = finalLastAccessed,
                        sync_status = if (existing != null && existing.last_accessed_at > (sar.lastAccessedAt ?: "")) SyncStatus.PENDING_INSERT else SyncStatus.SYNCED
                    )
                )
            }

            // Cache in Room
            withContext(Dispatchers.IO) {
                try {
                    db.artistDao().insertArtists(artistEntities)
                    db.savedArtistDao().insertSavedArtists(savedArtistEntities)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }

            // 3. User Playlists (Single query)
            val playlists = Supabase.client.from("playlists")
                .select {
                    filter { eq("user_id", userId) }
                    limit(10)
                    order("last_accessed_at", Order.DESCENDING)
                }
                .decodeList<Playlist>()

            withContext(Dispatchers.IO) {
                for (pl in playlists) {
                    val existing = db.playlistDao().getPlaylistById(pl.id)
                    val isDownloaded = existing?.is_downloaded ?: false
                    val finalLastAccessed = if (existing != null && (existing.last_accessed_at > (pl.lastAccessedAt ?: ""))) {
                        existing.last_accessed_at
                    } else {
                        pl.lastAccessedAt ?: pl.createdAt ?: java.time.Instant.now().toString()
                    }
                    db.playlistDao().insertPlaylist(
                        PlaylistEntity(
                            id = pl.id,
                            user_id = userId,
                            title = pl.title,
                            description = pl.description,
                            image_path = pl.imagePath,
                            type = pl.type ?: "personal",
                            created_at = pl.createdAt ?: java.time.Instant.now().toString(),
                            last_accessed_at = finalLastAccessed,
                            is_downloaded = isDownloaded,
                            local_image_path = existing?.local_image_path,
                            sync_status = if (existing != null && existing.last_accessed_at > (pl.lastAccessedAt ?: "")) SyncStatus.PENDING_UPDATE else SyncStatus.SYNCED
                        )
                    )
                }
            }

            // 4. Update the UI directly from Room using the exact same unified sorting logic as loadFromRoom
            loadFromRoom(db, userId)

        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun sortedJumpItems(items: List<MediaItem>): List<MediaItem> = items

    private suspend fun fetchMadeForYou(userId: String, db: MuseBuzzDatabase) {
        try {
            val generated = Supabase.client.from("generated_playlists")
                .select {
                    filter { eq("user_id", userId) }
                    limit(5)
                    order("created_at", Order.DESCENDING)
                }
                .decodeList<GeneratedPlaylist>()

            val items = generated.map { mix ->
                MediaItem(
                    id = mix.id,
                    title = mix.title,
                    subtitle = mix.description ?: "Mix • Made for you",
                    type = MediaType.MIX,
                    imageUrl = LocalStorageManager.resolveImageUri(ImageBucket.ALBUMS, mix.imageUrl)
                )
            }

            _madeForYou.value = items

            // Cache mix entities and their track metadata into Room
            withContext(Dispatchers.IO) {
                try {
                    val entities = generated.map { mix ->
                        GeneratedPlaylistEntity(
                            id = mix.id,
                            user_id = mix.userId,
                            title = mix.title,
                            description = mix.description,
                            image_url = mix.imageUrl,
                            song_ids = mix.songIds,
                            type = mix.type,
                            created_at = mix.createdAt ?: java.time.Instant.now().toString()
                        )
                    }
                    db.generatedPlaylistDao().insertMixes(entities)

                    val allMixSongIds = generated.flatMap { it.songIds ?: emptyList() }.filter { it.isNotBlank() }.distinct()
                    if (allMixSongIds.isNotEmpty()) {
                        val mixSongRows = Supabase.client.from("songs")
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
                                filter { isIn("id", allMixSongIds) }
                            }
                            .decodeList<SongNested>()

                        val mixArtists = mutableListOf<ArtistEntity>()
                        val mixAlbums = mutableListOf<AlbumEntity>()
                        val mixSongs = mutableListOf<SongEntity>()

                        mixSongRows.forEach { s ->
                            val aNest = s.albums
                            val artNest = aNest?.artists

                            if (artNest != null && !artNest.id.isNullOrBlank()) {
                                val existingArt = db.artistDao().getArtistById(artNest.id)
                                mixArtists.add(
                                    ArtistEntity(
                                        id = artNest.id,
                                        created_at = existingArt?.created_at ?: java.time.Instant.now().toString(),
                                        name = artNest.name,
                                        image_path = artNest.imagePath,
                                        local_image_path = existingArt?.local_image_path
                                    )
                                )
                            }
                            if (aNest != null && !aNest.id.isNullOrBlank()) {
                                val existingAlb = db.albumDao().getAlbumById(aNest.id)
                                mixAlbums.add(
                                    AlbumEntity(
                                        id = aNest.id,
                                        created_at = existingAlb?.created_at ?: java.time.Instant.now().toString(),
                                        title = aNest.title,
                                        image_path = aNest.imagePath,
                                        artist_id = artNest?.id,
                                        genre = existingAlb?.genre,
                                        release_type = existingAlb?.release_type,
                                        local_image_path = existingAlb?.local_image_path
                                    )
                                )
                            }
                            val existing = db.songDao().getSongById(s.id)
                            mixSongs.add(
                                SongEntity(
                                    id = s.id,
                                    created_at = java.time.Instant.now().toString(),
                                    title = s.title,
                                    duration_seconds = s.durationSeconds,
                                    album_id = s.albumId,
                                    song_path = s.songPath,
                                    language = existing?.language,
                                    tags = existing?.tags,
                                    lyrics_snippet = s.lyricsSnippet ?: existing?.lyrics_snippet,
                                    narration_text = existing?.narration_text,
                                    local_audio_path = existing?.local_audio_path,
                                    is_downloaded = existing?.is_downloaded ?: false,
                                    downloaded_at = existing?.downloaded_at
                                )
                            )
                        }
                        db.artistDao().insertArtists(mixArtists.distinctBy { it.id })
                        db.albumDao().insertAlbums(mixAlbums.distinctBy { it.id })
                        db.songDao().insertSongs(mixSongs.distinctBy { it.id })
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private suspend fun fetchYourPlaylists(userId: String, db: MuseBuzzDatabase) {
        try {
            val playlists = Supabase.client.from("playlists")
                .select {
                    filter { eq("user_id", userId) }
                    order("created_at", Order.DESCENDING)
                }
                .decodeList<Playlist>()

            val items = playlists.map { playlist ->
                val url = LocalStorageManager.resolveImageUri(ImageBucket.PLAYLISTS, playlist.imagePath)

                MediaItem(
                    id = playlist.id,
                    title = playlist.title ?: "Playlist",
                    subtitle = playlist.description ?: "Playlist • You",
                    type = MediaType.PLAYLIST,
                    imageUrl = url
                )
            }

            _yourPlaylists.value = items

            // Cache in Room
            withContext(Dispatchers.IO) {
                try {
                    val entities = playlists.map { pl ->
                        val existing = db.playlistDao().getPlaylistById(pl.id)
                        PlaylistEntity(
                            id = pl.id,
                            user_id = pl.userId ?: userId,
                            title = pl.title,
                            description = pl.description,
                            image_path = pl.imagePath,
                            created_at = pl.createdAt ?: java.time.Instant.now().toString(),
                            last_accessed_at = pl.lastAccessedAt ?: java.time.Instant.now().toString(),
                            type = pl.type,
                            is_downloaded = existing?.is_downloaded ?: false,
                            local_image_path = existing?.local_image_path
                        )
                    }
                    db.playlistDao().insertPlaylists(entities)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private suspend fun fetchNewestAlbums(db: MuseBuzzDatabase) {
        try {
            val albums = Supabase.client.from("albums")
                .select(
                    columns = Columns.raw("""
                        id,
                        title,
                        image_path,
                        genre,
                        release_type,
                        created_at,
                        artists (
                            id,
                            name,
                            image_path
                        ),
                        songs (
                            id,
                            title,
                            duration_seconds,
                            song_path,
                            lyrics_snippet,
                            created_at
                        )
                    """.trimIndent())
                ) {
                    limit(10)
                    order("created_at", Order.DESCENDING)
                }
                .decodeList<AlbumWithSongsAndArtist>()

            val mediaItems = albums.map { album ->
                val url = LocalStorageManager.resolveImageUri(ImageBucket.ALBUMS, album.imagePath)

                MediaItem(
                    id = album.id,
                    title = album.title,
                    subtitle = "Album", 
                    type = MediaType.ALBUM,
                    imageUrl = url
                )
            }

            _newestAlbums.value = mediaItems

            // Cache in Room
            withContext(Dispatchers.IO) {
                try {
                    val artistEntities = mutableListOf<ArtistEntity>()
                    val albumEntities = mutableListOf<AlbumEntity>()
                    val songEntities = mutableListOf<SongEntity>()

                    for (album in albums) {
                        album.artists?.let { a ->
                            if (!a.id.isNullOrBlank()) {
                                val existingArt = db.artistDao().getArtistById(a.id)
                                artistEntities.add(
                                    ArtistEntity(
                                        id = a.id,
                                        created_at = existingArt?.created_at ?: java.time.Instant.now().toString(),
                                        name = a.name,
                                        image_path = a.imagePath,
                                        local_image_path = existingArt?.local_image_path
                                    )
                                )
                            }
                        }

                        val existingAlb = db.albumDao().getAlbumById(album.id)
                        albumEntities.add(
                            AlbumEntity(
                                id = album.id,
                                created_at = album.createdAt ?: java.time.Instant.now().toString(),
                                title = album.title,
                                image_path = album.imagePath,
                                artist_id = album.artists?.id,
                                genre = album.genre,
                                release_type = album.releaseType,
                                local_image_path = existingAlb?.local_image_path
                            )
                        )

                        album.songs?.forEach { s ->
                            val existing = db.songDao().getSongById(s.id)
                            songEntities.add(
                                SongEntity(
                                    id = s.id,
                                    created_at = s.createdAt ?: java.time.Instant.now().toString(),
                                    title = s.title,
                                    duration_seconds = s.durationSeconds,
                                    album_id = album.id,
                                    song_path = s.songPath,
                                    language = existing?.language,
                                    tags = existing?.tags,
                                    lyrics_snippet = s.lyricsSnippet ?: existing?.lyrics_snippet,
                                    narration_text = existing?.narration_text,
                                    local_audio_path = existing?.local_audio_path,
                                    is_downloaded = existing?.is_downloaded ?: false,
                                    downloaded_at = existing?.downloaded_at
                                )
                            )
                        }
                    }

                    db.artistDao().insertArtists(artistEntities.distinctBy { it.id })
                    db.albumDao().insertAlbums(albumEntities.distinctBy { it.id })
                    db.songDao().insertSongs(songEntities.distinctBy { it.id })

                    val albumIdsCsv = albums.map { it.id }.joinToString(",")
                    val currentUser = Supabase.client.auth.currentUserOrNull()
                    val uId = currentUser?.id ?: ""
                    db.userContextSettingsDao().saveContextSetting(
                        UserContextSettingEntity(
                            user_id = uId,
                            context_id = "home:newest_albums",
                            repeat_mode = albumIdsCsv,
                            updated_at = java.time.Instant.now().toString()
                        )
                    )
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}
