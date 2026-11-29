package com.musebuzz.app.viewmodels

import android.app.Application
import android.content.Context
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.musebuzz.app.data.LibraryManager
import com.musebuzz.app.data.LikeManager
import com.musebuzz.app.data.Supabase
import com.musebuzz.app.data.local.DownloadManager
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
import com.musebuzz.app.data.local.entities.UserContextSettingEntity
import com.musebuzz.app.data.models.GeneratedPlaylist
import com.musebuzz.app.data.models.MediaItem
import com.musebuzz.app.data.models.MediaType
import com.musebuzz.app.data.models.Playlist
import com.musebuzz.app.data.models.SavedAlbumLibraryRow
import com.musebuzz.app.data.models.SavedArtistLibraryRow
import com.musebuzz.app.data.models.UserContextSetting
import com.musebuzz.app.player.AudioPlayerManager
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.user.UserInfo
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.query.Order
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

enum class AvailabilityFilter(val label: String) {
    ALL("All"),
    DOWNLOADS("Downloads")
}

enum class LibraryFilter(val label: String) {
    ALL("All"),
    PLAYLISTS("Playlists"),
    ALBUMS("Albums"),
    ARTISTS("Artists"),
    MIXES("Mixes")
}

enum class LibrarySortOption(val label: String) {
    RECENTLY_PLAYED("Recently Played"),
    ALPHABETICAL_ASC("Alphabetical (A - Z)"),
    ALPHABETICAL_DESC("Alphabetical (Z - A)"),
    RECENTLY_ADDED("Recently Added")
}

data class TimedLibraryItem(
    val item: MediaItem,
    val sortDate: String? = null,
    val createdAt: String? = null,
    val isDownloaded: Boolean = false,
    val isSavedInLibrary: Boolean = true
)

private data class FilterState(
    val availability: AvailabilityFilter,
    val category: LibraryFilter,
    val query: String
)

class LibraryViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = getApplication<Application>().applicationContext

    private val _availabilityFilter = MutableStateFlow(
        if (NetworkMonitor.isCurrentlyOnline()) AvailabilityFilter.ALL else AvailabilityFilter.DOWNLOADS
    )
    val availabilityFilter: StateFlow<AvailabilityFilter> = _availabilityFilter

    private val _selectedFilter = MutableStateFlow(LibraryFilter.ALL)
    val selectedFilter: StateFlow<LibraryFilter> = _selectedFilter

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery

    private val _sortOption = MutableStateFlow(
        try {
            val saved = appContext.getSharedPreferences("musebuzz_network_prefs", Context.MODE_PRIVATE)
                .getString("library_sort_order", LibrarySortOption.RECENTLY_PLAYED.name)
            LibrarySortOption.valueOf(saved ?: LibrarySortOption.RECENTLY_PLAYED.name)
        } catch (_: Exception) {
            LibrarySortOption.RECENTLY_PLAYED
        }
    )
    val sortOption: StateFlow<LibrarySortOption> = _sortOption

    private val _isLoading = MutableStateFlow(true)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _libraryItems = MutableStateFlow<List<TimedLibraryItem>>(emptyList())

    private val _filterState = combine(_availabilityFilter, _selectedFilter, _searchQuery) { a, c, q ->
        FilterState(a, c, q)
    }

    val displayedItems: StateFlow<List<MediaItem>> = combine(
        _libraryItems,
        _filterState,
        _sortOption,
        LikeManager.likedSongIds,
        DownloadManager.downloadedParents
    ) { items, filters, sort, likedSongIds, downloadedParents ->
        val isLikedDownloaded = downloadedParents.contains("liked") || downloadedParents.contains("liked:liked") || downloadedParents.any { it.startsWith("liked:") }

        val itemsByAvailability = if (filters.availability == AvailabilityFilter.DOWNLOADS) {
            items.filter { item ->
                when (item.item.type) {
                    MediaType.PLAYLIST -> item.isDownloaded || downloadedParents.contains("playlist:${item.item.id}")
                    MediaType.ALBUM -> item.isDownloaded || downloadedParents.contains("album:${item.item.id}")
                    MediaType.MIX -> item.isDownloaded || downloadedParents.contains("mix:${item.item.id}")
                    MediaType.LIKED -> isLikedDownloaded
                    MediaType.ARTIST -> false // Artists cannot be downloaded
                }
            }
        } else {
            items.filter { it.isSavedInLibrary }
        }

        val filteredByType = when (filters.category) {
            LibraryFilter.ALL -> itemsByAvailability
            LibraryFilter.PLAYLISTS -> itemsByAvailability.filter { it.item.type == MediaType.PLAYLIST }
            LibraryFilter.ALBUMS -> itemsByAvailability.filter { it.item.type == MediaType.ALBUM }
            LibraryFilter.ARTISTS -> itemsByAvailability.filter { it.item.type == MediaType.ARTIST }
            LibraryFilter.MIXES -> itemsByAvailability.filter { it.item.type == MediaType.MIX }
        }

        val sortedItems = when (sort) {
            LibrarySortOption.RECENTLY_PLAYED -> filteredByType.sortedByDescending { it.sortDate ?: "" }
            LibrarySortOption.ALPHABETICAL_ASC -> filteredByType.sortedBy { it.item.title.lowercase() }
            LibrarySortOption.ALPHABETICAL_DESC -> filteredByType.sortedByDescending { it.item.title.lowercase() }
            LibrarySortOption.RECENTLY_ADDED -> filteredByType.sortedByDescending { it.createdAt ?: it.sortDate ?: "" }
        }.map { it.item }

        val showLiked = (filters.category == LibraryFilter.ALL || filters.category == LibraryFilter.PLAYLISTS) &&
                (filters.availability == AvailabilityFilter.ALL || isLikedDownloaded)

        val likedCount = likedSongIds.size
        val likedCard = MediaItem(
            id = "liked",
            title = "Liked Songs",
            subtitle = "$likedCount ${if (likedCount == 1) "song" else "songs"}",
            type = MediaType.LIKED
        )

        val baseList = if (showLiked) {
            listOf(likedCard) + sortedItems
        } else {
            sortedItems
        }

        if (filters.query.isBlank()) {
            baseList
        } else {
            val q = filters.query.trim().lowercase()
            baseList.filter {
                it.title.lowercase().contains(q) || it.subtitle.lowercase().contains(q)
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        loadLibraryData()
        LikeManager.fetchLikedSongs(appContext)

        // Automatically refresh when connectivity restores
        viewModelScope.launch {
            NetworkMonitor.isOnline.collect { online ->
                if (online) {
                    loadLibraryData()
                }
            }
        }

        // Automatically reload when authentication resolves or restores
        viewModelScope.launch {
            try {
                Supabase.client.auth.sessionStatus.collect { status ->
                    if (status is io.github.jan.supabase.auth.status.SessionStatus.Authenticated) {
                        loadLibraryData()
                        LikeManager.fetchLikedSongs(appContext)
                    }
                }
            } catch (e: Exception) {
                Log.w("LibraryViewModel", "Failed to observe auth sessionStatus: ${e.message}")
            }
        }
    }

    fun setSortOption(option: LibrarySortOption) {
        _sortOption.value = option
        appContext.getSharedPreferences("musebuzz_network_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("library_sort_order", option.name)
            .apply()
    }

    fun setAvailabilityFilter(filter: AvailabilityFilter) {
        _availabilityFilter.value = filter
    }

    fun setFilter(filter: LibraryFilter) {
        _selectedFilter.value = filter
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun loadLibraryData() {
        viewModelScope.launch {
            _isLoading.value = true
            val db = MuseBuzzDatabase.getInstance(appContext)
            val user = Supabase.client.auth.currentUserOrNull()
            val userId = user?.id ?: ""

            // 1. Immediately populate from local Room database (Offline-first & zero latency)
            loadFromRoom(db, userId)

            // 2. If online and authenticated, fetch authoritative remote library data & merge/cache in Room
            if (NetworkMonitor.isCurrentlyOnline() && user != null) {
                try {
                    fetchRemoteLibraryData(user, db)
                } catch (e: Exception) {
                    Log.w("LibraryViewModel", "Remote library fetch error: ${e.message}")
                } finally {
                    _isLoading.value = false
                }
            } else {
                _isLoading.value = false
            }
        }
    }

    private suspend fun loadFromRoom(db: MuseBuzzDatabase, userId: String) = withContext(Dispatchers.IO) {
        val fetched = mutableListOf<TimedLibraryItem>()

        // 1. Playlists (User created + downloaded)
        val playlists = db.playlistDao().getAllAvailablePlaylists()
        for (pl in playlists) {
            val url = LocalStorageManager.resolveImageUri(
                ImageBucket.PLAYLISTS,
                pl.image_path ?: pl.local_image_path
            )
            val isDl = pl.is_downloaded || DownloadManager.isParentDownloaded("playlist", pl.id)
            val isSaved = pl.sync_status != SyncStatus.PENDING_DELETE
            fetched.add(
                TimedLibraryItem(
                    item = MediaItem(
                        id = pl.id,
                        title = pl.title ?: "Playlist",
                        subtitle = pl.description ?: "Playlist • You",
                        type = MediaType.PLAYLIST,
                        imageUrl = url
                    ),
                    sortDate = pl.last_accessed_at ?: pl.created_at,
                    createdAt = pl.created_at,
                    isDownloaded = isDl,
                    isSavedInLibrary = isSaved
                )
            )
        }

        // 2. Saved & Downloaded Albums
        val albums = db.savedAlbumDao().getAllAvailableAlbumsWithAccess()
        val artistIds = albums.mapNotNull { it.artist_id }.distinct()
        val artistMap = db.artistDao().getArtistsByIds(artistIds).associateBy { it.id }

        for (alb in albums) {
            val artistName = alb.artist_id?.let { artistMap[it]?.name } ?: "Unknown Artist"
            val url = LocalStorageManager.resolveImageUri(
                ImageBucket.ALBUMS,
                alb.image_path ?: alb.local_image_path
            )
            val isDl = alb.is_downloaded || DownloadManager.isParentDownloaded("album", alb.id)
            val isSaved = alb.is_saved
            fetched.add(
                TimedLibraryItem(
                    item = MediaItem(
                        id = alb.id,
                        title = alb.title ?: "Album",
                        subtitle = "Album • $artistName",
                        type = MediaType.ALBUM,
                        imageUrl = url
                    ),
                    sortDate = alb.last_accessed_at ?: alb.created_at,
                    createdAt = alb.created_at,
                    isDownloaded = isDl,
                    isSavedInLibrary = isSaved
                )
            )
        }

        // 3. Saved Artists (Artists cannot be downloaded; following is purely a library bookmark)
        val artists = db.savedArtistDao().getAllAvailableArtistsWithAccess()
        for (art in artists) {
            val url = LocalStorageManager.resolveImageUri(
                ImageBucket.ARTISTS,
                art.image_path ?: art.local_image_path
            )
            fetched.add(
                TimedLibraryItem(
                    item = MediaItem(
                        id = art.id,
                        title = art.name ?: "Artist",
                        subtitle = "Artist",
                        type = MediaType.ARTIST,
                        imageUrl = url
                    ),
                    sortDate = art.last_accessed_at ?: art.created_at,
                    createdAt = art.created_at,
                    isDownloaded = false,
                    isSavedInLibrary = true
                )
            )
        }

        // 4. Saved & Downloaded Mixes
        val mixes = db.generatedPlaylistDao().getAllAvailableMixes()
        for (mix in mixes) {
            val setting = db.userContextSettingsDao().getContextSetting("saved_mix:${mix.id}")
            val accessTime = setting?.updated_at ?: mix.created_at
            val isDl = mix.is_downloaded || DownloadManager.isParentDownloaded("mix", mix.id)
            val isSaved = (setting != null)
            fetched.add(
                TimedLibraryItem(
                    item = MediaItem(
                        id = mix.id,
                        title = mix.title,
                        subtitle = mix.description ?: "Mix • Made for you",
                        type = MediaType.MIX,
                        imageUrl = LocalStorageManager.resolveImageUri(ImageBucket.ALBUMS, mix.image_url)
                    ),
                    sortDate = accessTime,
                    createdAt = mix.created_at,
                    isDownloaded = isDl,
                    isSavedInLibrary = isSaved
                )
            )
        }

        withContext(Dispatchers.Main) {
            _libraryItems.value = fetched
            if (_libraryItems.value.isNotEmpty()) {
                _isLoading.value = false
            }
        }
    }

    private suspend fun fetchRemoteLibraryData(user: UserInfo, db: MuseBuzzDatabase) = withContext(Dispatchers.IO) {
        val userId = user.id
        val metadata = user.userMetadata
        val userName = metadata?.get("full_name")?.jsonPrimitive?.contentOrNull
            ?: metadata?.get("name")?.jsonPrimitive?.contentOrNull
            ?: user.email?.substringBefore("@") ?: "You"

        val remoteFetched = mutableListOf<TimedLibraryItem>()

        // 1. Fetch User Created Playlists
        try {
            val playlists = Supabase.client.from("playlists")
                .select {
                    filter { eq("user_id", userId) }
                    order("last_accessed_at", Order.DESCENDING)
                }
                .decodeList<Playlist>()

            for (pl in playlists) {
                val url = LocalStorageManager.resolveImageUri(ImageBucket.PLAYLISTS, pl.imagePath)

                val existingPl = db.playlistDao().getPlaylistById(pl.id)
                val isDownloadedPl = existingPl?.is_downloaded == true || DownloadManager.isParentDownloaded("playlist", pl.id)
                val finalLastAccessedPl = if (existingPl != null && (existingPl.last_accessed_at > (pl.lastAccessedAt ?: ""))) {
                    existingPl.last_accessed_at
                } else {
                    pl.lastAccessedAt ?: pl.createdAt ?: java.time.Instant.now().toString()
                }

                // Cache in Room, strictly preserving is_downloaded & local_image_path
                db.playlistDao().insertPlaylist(
                    PlaylistEntity(
                        id = pl.id,
                        user_id = userId,
                        title = pl.title,
                        description = pl.description,
                        image_path = pl.imagePath,
                        type = pl.type ?: "personal",
                        created_at = pl.createdAt ?: java.time.Instant.now().toString(),
                        last_accessed_at = finalLastAccessedPl,
                        is_downloaded = isDownloadedPl,
                        local_image_path = existingPl?.local_image_path,
                        sync_status = if (existingPl != null && existingPl.last_accessed_at > (pl.lastAccessedAt ?: "")) SyncStatus.PENDING_UPDATE else SyncStatus.SYNCED
                    )
                )

                remoteFetched.add(
                    TimedLibraryItem(
                        item = MediaItem(
                            id = pl.id,
                            title = pl.title ?: "Playlist",
                            subtitle = "Playlist • $userName",
                            type = MediaType.PLAYLIST,
                            imageUrl = url
                        ),
                        sortDate = finalLastAccessedPl,
                        createdAt = pl.createdAt,
                        isDownloaded = isDownloadedPl,
                        isSavedInLibrary = true
                    )
                )
            }
        } catch (e: Exception) {
            Log.w("LibraryViewModel", "Fetch playlists failed: ${e.message}")
        }

        // 2. Fetch Saved Albums with Artist details
        try {
            val savedAlbums = Supabase.client.from("saved_albums")
                .select(
                    columns = Columns.raw("""
                        user_id,
                        album_id,
                        created_at,
                        last_accessed_at,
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
                    filter { eq("user_id", userId) }
                    order("last_accessed_at", Order.DESCENDING)
                }
                .decodeList<SavedAlbumLibraryRow>()

            for (sa in savedAlbums) {
                val alb = sa.albums ?: continue
                val artistName = alb.artists?.name ?: "Unknown Artist"
                val url = LocalStorageManager.resolveImageUri(ImageBucket.ALBUMS, alb.imagePath)

                // Cache Album & Artist & SavedAlbum in Room
                alb.artists?.let { art ->
                    val aId = art.id
                    if (!aId.isNullOrBlank()) {
                        val existingArt = db.artistDao().getArtistById(aId)
                        db.artistDao().insertArtist(
                            ArtistEntity(
                                id = aId,
                                created_at = existingArt?.created_at ?: java.time.Instant.now().toString(),
                                name = art.name,
                                image_path = art.imagePath ?: existingArt?.image_path,
                                local_image_path = existingArt?.local_image_path
                            )
                        )
                    }
                }
                val existingAlbObj = db.albumDao().getAlbumById(alb.id)
                db.albumDao().insertAlbum(
                    AlbumEntity(
                        id = alb.id,
                        created_at = existingAlbObj?.created_at ?: java.time.Instant.now().toString(),
                        title = alb.title,
                        image_path = alb.imagePath,
                        artist_id = alb.artists?.id,
                        genre = existingAlbObj?.genre,
                        release_type = existingAlbObj?.release_type,
                        local_image_path = existingAlbObj?.local_image_path
                    )
                )

                val existingAlb = db.savedAlbumDao().getSavedAlbum(alb.id)
                val isDownloadedAlb = existingAlb?.is_downloaded == true || DownloadManager.isParentDownloaded("album", alb.id)
                val finalLastAccessedAlb = if (existingAlb != null && (existingAlb.last_accessed_at > (sa.lastAccessedAt ?: ""))) {
                    existingAlb.last_accessed_at
                } else {
                    sa.lastAccessedAt ?: sa.createdAt ?: java.time.Instant.now().toString()
                }

                db.savedAlbumDao().insertSavedAlbum(
                    SavedAlbumEntity(
                        user_id = userId,
                        album_id = alb.id,
                        created_at = existingAlb?.created_at ?: sa.createdAt ?: java.time.Instant.now().toString(),
                        last_accessed_at = finalLastAccessedAlb,
                        is_downloaded = isDownloadedAlb,
                        sync_status = if (existingAlb != null && existingAlb.last_accessed_at > (sa.lastAccessedAt ?: "")) SyncStatus.PENDING_INSERT else SyncStatus.SYNCED
                    )
                )

                remoteFetched.add(
                    TimedLibraryItem(
                        item = MediaItem(
                            id = alb.id,
                            title = alb.title,
                            subtitle = "Album • $artistName",
                            type = MediaType.ALBUM,
                            imageUrl = url
                        ),
                        sortDate = finalLastAccessedAlb,
                        createdAt = existingAlb?.created_at ?: sa.createdAt,
                        isDownloaded = isDownloadedAlb,
                        isSavedInLibrary = true
                    )
                )
            }
        } catch (e: Exception) {
            Log.w("LibraryViewModel", "Fetch saved albums failed: ${e.message}")
        }

        // 3. Fetch Followed / Saved Artists
        try {
            val savedArtists = Supabase.client.from("saved_artists")
                .select(
                    columns = Columns.raw("""
                        user_id,
                        artist_id,
                        created_at,
                        last_accessed_at,
                        artists (
                            id,
                            name,
                            image_path
                        )
                    """.trimIndent())
                ) {
                    filter { eq("user_id", userId) }
                    order("last_accessed_at", Order.DESCENDING)
                }
                .decodeList<SavedArtistLibraryRow>()

            for (sar in savedArtists) {
                val artist = sar.artists ?: continue
                val url = LocalStorageManager.resolveImageUri(ImageBucket.ARTISTS, artist.imagePath)

                val existingArtObj = db.artistDao().getArtistById(artist.id)
                db.artistDao().insertArtist(
                    ArtistEntity(
                        id = artist.id,
                        created_at = existingArtObj?.created_at ?: java.time.Instant.now().toString(),
                        name = artist.name,
                        image_path = artist.imagePath,
                        local_image_path = existingArtObj?.local_image_path
                    )
                )

                val existingArt = db.savedArtistDao().getSavedArtist(artist.id)
                val finalLastAccessedArt = if (existingArt != null && (existingArt.last_accessed_at > (sar.lastAccessedAt ?: ""))) {
                    existingArt.last_accessed_at
                } else {
                    sar.lastAccessedAt ?: sar.createdAt ?: java.time.Instant.now().toString()
                }

                db.savedArtistDao().insertSavedArtist(
                    SavedArtistEntity(
                        user_id = userId,
                        artist_id = artist.id,
                        created_at = existingArt?.created_at ?: sar.createdAt ?: java.time.Instant.now().toString(),
                        last_accessed_at = finalLastAccessedArt,
                        sync_status = if (existingArt != null && existingArt.last_accessed_at > (sar.lastAccessedAt ?: "")) SyncStatus.PENDING_INSERT else SyncStatus.SYNCED
                    )
                )

                remoteFetched.add(
                    TimedLibraryItem(
                        item = MediaItem(
                            id = artist.id,
                            title = artist.name,
                            subtitle = "Artist",
                            type = MediaType.ARTIST,
                            imageUrl = url
                        ),
                        sortDate = finalLastAccessedArt
                    )
                )
            }
        } catch (e: Exception) {
            Log.w("LibraryViewModel", "Fetch saved artists failed: ${e.message}")
        }

        // 4. Fetch Saved Generated Mixes
        try {
            val savedMixSettings = try {
                Supabase.client.from("user_context_settings")
                    .select {
                        filter {
                            eq("user_id", userId)
                            like("context_id", "saved_mix:%")
                        }
                    }
                    .decodeList<UserContextSetting>()
            } catch (e: Exception) {
                emptyList()
            }

            val mixIds = savedMixSettings.map { it.contextId.removePrefix("saved_mix:") }.filter { it.isNotBlank() }
            val mixes = if (mixIds.isNotEmpty()) {
                Supabase.client.from("generated_playlists")
                    .select {
                        filter { isIn("id", mixIds) }
                    }
                    .decodeList<GeneratedPlaylist>()
            } else emptyList()

            for (mix in mixes) {
                val meta = savedMixSettings.find { it.contextId == "saved_mix:${mix.id}" }
                val existingMix = db.generatedPlaylistDao().getMixById(mix.id)
                val isDownloadedMix = existingMix?.is_downloaded == true || DownloadManager.isParentDownloaded("mix", mix.id)

                db.generatedPlaylistDao().insertMix(
                    GeneratedPlaylistEntity(
                        id = mix.id,
                        user_id = userId,
                        title = mix.title,
                        description = mix.description,
                        image_url = mix.imageUrl,
                        song_ids = mix.songIds,
                        type = mix.type ?: "mix",
                        created_at = mix.createdAt ?: java.time.Instant.now().toString(),
                        is_downloaded = isDownloadedMix
                    )
                )

                if (meta?.updatedAt != null) {
                    db.userContextSettingsDao().saveContextSetting(
                        UserContextSettingEntity(
                            user_id = userId,
                            context_id = "saved_mix:${mix.id}",
                            updated_at = meta.updatedAt,
                            sync_status = SyncStatus.SYNCED
                        )
                    )
                }

                remoteFetched.add(
                    TimedLibraryItem(
                        item = MediaItem(
                            id = mix.id,
                            title = mix.title,
                            subtitle = mix.description ?: "Mix • Made for you",
                            type = MediaType.MIX,
                            imageUrl = LocalStorageManager.resolveImageUri(ImageBucket.ALBUMS, mix.imageUrl)
                        ),
                        sortDate = meta?.updatedAt ?: mix.createdAt,
                        createdAt = mix.createdAt,
                        isDownloaded = isDownloadedMix,
                        isSavedInLibrary = true
                    )
                )
            }
        } catch (e: Exception) {
            Log.w("LibraryViewModel", "Fetch saved mixes failed: ${e.message}")
        }

        // Merge remote items with Room cache to maintain single source of truth
        loadFromRoom(db, userId)
    }

    fun removeAlbum(albumId: String, context: Context) {
        viewModelScope.launch {
            _libraryItems.value = _libraryItems.value.filterNot { it.item.id == albumId && it.item.type == MediaType.ALBUM }
            LibraryManager.removeAlbum(albumId, context)
        }
    }

    fun unfollowArtist(artistId: String, context: Context) {
        viewModelScope.launch {
            _libraryItems.value = _libraryItems.value.filterNot { it.item.id == artistId && it.item.type == MediaType.ARTIST }
            LibraryManager.unfollowArtist(artistId, context)
        }
    }

    fun removeMix(mixId: String, context: Context) {
        viewModelScope.launch {
            _libraryItems.value = _libraryItems.value.filterNot { it.item.id == mixId && it.item.type == MediaType.MIX }
            LibraryManager.removeMix(mixId, context)
        }
    }

    fun deletePlaylist(playlistId: String, context: Context) {
        viewModelScope.launch {
            _libraryItems.value = _libraryItems.value.filterNot { it.item.id == playlistId && it.item.type == MediaType.PLAYLIST }
            LibraryManager.deletePlaylist(playlistId, context)
        }
    }

    fun playItem(item: MediaItem, context: Context) {
        viewModelScope.launch {
            val tracks = LibraryManager.resolveTracksForMediaItem(item, context)
            if (tracks.isNotEmpty()) {
                val typeStr = when (item.type) {
                    MediaType.PLAYLIST, MediaType.MIX -> "playlist"
                    MediaType.LIKED -> "liked"
                    MediaType.ALBUM -> "album"
                    MediaType.ARTIST -> "artist"
                }
                AudioPlayerManager.playQueue(
                    tracks = tracks,
                    startIndex = 0,
                    context = context,
                    contextTitle = item.title,
                    contextId = item.id,
                    contextType = typeStr
                )
            } else {
                Toast.makeText(context, "No playable tracks found", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun addItemToQueue(item: MediaItem, context: Context) {
        viewModelScope.launch {
            val tracks = LibraryManager.resolveTracksForMediaItem(item, context)
            if (tracks.isNotEmpty()) {
                AudioPlayerManager.addToPriorityQueue(tracks)
                Toast.makeText(context, "Added to queue", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, "No playable tracks found", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
