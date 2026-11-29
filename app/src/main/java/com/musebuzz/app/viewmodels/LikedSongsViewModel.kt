package com.musebuzz.app.viewmodels

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.musebuzz.app.data.LikeManager
import com.musebuzz.app.data.Supabase
import com.musebuzz.app.data.local.DownloadManager
import com.musebuzz.app.data.local.ImageBucket
import com.musebuzz.app.data.local.LocalStorageManager
import com.musebuzz.app.data.local.MuseBuzzDatabase
import com.musebuzz.app.data.local.NetworkMonitor
import com.musebuzz.app.data.local.entities.AlbumEntity
import com.musebuzz.app.data.local.entities.ArtistEntity
import com.musebuzz.app.data.local.entities.SongEntity
import com.musebuzz.app.data.models.LikedSongWithRelations
import com.musebuzz.app.data.models.Song
import com.musebuzz.app.data.models.SongNested
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.storage.storage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class LikedSongItem(
    val song: Song,
    val artistName: String? = null,
    val imageUrl: String? = null,
    val artistId: String? = null,
    val albumTitle: String? = null
)

data class LikedSongsUiState(
    val songs: List<LikedSongItem> = emptyList(),
    val isLoading: Boolean = true,
    val error: String? = null
)

class LikedSongsViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(LikedSongsUiState())
    val uiState: StateFlow<LikedSongsUiState> = _uiState

    init {
        loadLikedSongs()
        observeLikes()
    }

    private fun observeLikes() {
        viewModelScope.launch {
            LikeManager.likedSongIds.collect { likedIds ->
                val currentList = _uiState.value.songs
                if (currentList.isEmpty() && _uiState.value.isLoading) return@collect

                val filteredList = currentList.filter { likedIds.contains(it.song.id) }
                val currentIds = filteredList.map { it.song.id }.toSet()
                val missingIds = likedIds.filter { !currentIds.contains(it) }

                if (missingIds.isNotEmpty()) {
                    fetchAndPrependSongs(missingIds, filteredList)
                } else if (filteredList.size != currentList.size) {
                    _uiState.value = _uiState.value.copy(songs = filteredList)
                }
            }
        }
    }

    private suspend fun fetchAndPrependSongs(songIds: List<String>, currentList: List<LikedSongItem>) {
        try {
            val newItems = if (NetworkMonitor.isCurrentlyOnline()) {
                val songRows = Supabase.client.from("songs")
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
                                    name
                                )
                            )
                        """.trimIndent())
                    ) {
                        filter {
                            isIn("id", songIds)
                        }
                    }
                    .decodeList<SongNested>()

                songRows.map { s ->
                    val song = Song(
                        id = s.id,
                        title = s.title,
                        durationSeconds = s.durationSeconds,
                        albumId = s.albumId,
                        songPath = s.songPath,
                        lyricsSnippet = s.lyricsSnippet
                    )
                    val artistName = s.albums?.artists?.name ?: "Unknown Artist"
                    val artistId = s.albums?.artists?.id
                    val albumTitle = s.albums?.title
                    val imageUrl = LocalStorageManager.resolveImageUri(ImageBucket.ALBUMS, s.albums?.imagePath)
                    LikedSongItem(
                        song = song,
                        artistName = artistName,
                        imageUrl = imageUrl,
                        artistId = artistId,
                        albumTitle = albumTitle
                    )
                }
            } else {
                withContext(Dispatchers.IO) {
                    val db = MuseBuzzDatabase.getInstance(getApplication())
                    songIds.mapNotNull { sid ->
                        val localSong = db.songDao().getSongById(sid) ?: return@mapNotNull null
                        val localAlbum = localSong.album_id?.let { db.albumDao().getAlbumById(it) }
                        val localArtist = localAlbum?.artist_id?.let { db.artistDao().getArtistById(it) }
                        val imgUrl = LocalStorageManager.resolveImageUri(
                            ImageBucket.ALBUMS,
                            localAlbum?.image_path ?: localAlbum?.local_image_path
                        )
                        LikedSongItem(
                            song = Song(
                                id = localSong.id,
                                title = localSong.title,
                                durationSeconds = localSong.duration_seconds,
                                albumId = localSong.album_id,
                                songPath = localSong.song_path,
                                lyricsSnippet = localSong.lyrics_snippet
                            ),
                            artistName = localArtist?.name ?: "Unknown Artist",
                            imageUrl = imgUrl,
                            artistId = localArtist?.id,
                            albumTitle = localAlbum?.title
                        )
                    }
                }
            }

            _uiState.value = _uiState.value.copy(songs = newItems + currentList)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun loadLikedSongs() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoading = true, error = null)
            val db = MuseBuzzDatabase.getInstance(getApplication())
            val user = Supabase.client.auth.currentUserOrNull()
            // 1. Try loading from Room DB first (offline-first & instant UI)
            withContext(Dispatchers.IO) {
                try {
                    val localSongs = db.likedSongDao().getLikedSongs().first()

                    if (localSongs.isNotEmpty()) {
                        val items = localSongs.map { s ->
                            val localAlbum = s.album_id?.let { db.albumDao().getAlbumById(it) }
                            val localArtist = localAlbum?.artist_id?.let { db.artistDao().getArtistById(it) }
                            val imgUrl = LocalStorageManager.resolveImageUri(
                                ImageBucket.ALBUMS,
                                localAlbum?.image_path ?: localAlbum?.local_image_path
                            )
                            LikedSongItem(
                                song = Song(
                                    id = s.id,
                                    title = s.title,
                                    durationSeconds = s.duration_seconds,
                                    albumId = s.album_id,
                                    songPath = s.song_path,
                                    language = s.language,
                                    lyricsSnippet = s.lyrics_snippet,
                                    createdAt = s.created_at
                                ),
                                artistName = localArtist?.name ?: "Unknown Artist",
                                imageUrl = imgUrl,
                                artistId = localArtist?.id,
                                albumTitle = localAlbum?.title
                            )
                        }
                        _uiState.value = LikedSongsUiState(
                            songs = items,
                            isLoading = false
                        )
                    }
                } catch (e: Exception) {
                    // ignore local read failure
                }
            }

            // 2. If online, fetch authoritative remote liked songs
            if (NetworkMonitor.isCurrentlyOnline() && user?.id != null) {
                val userId = user.id
                try {
                    val likedRelations = Supabase.client.from("liked_songs")
                        .select(
                            columns = Columns.raw("""
                                created_at,
                                songs (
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
                                            name
                                        )
                                    )
                                )
                            """.trimIndent())
                        ) {
                            filter {
                                eq("user_id", userId)
                            }
                            order("created_at", Order.DESCENDING)
                        }
                        .decodeList<LikedSongWithRelations>()

                    val items = likedRelations.mapNotNull { relation ->
                        val s = relation.songs ?: return@mapNotNull null
                        val song = Song(
                            id = s.id,
                            title = s.title,
                            durationSeconds = s.durationSeconds,
                            albumId = s.albumId,
                            songPath = s.songPath,
                            lyricsSnippet = s.lyricsSnippet
                        )
                        val artistName = s.albums?.artists?.name ?: "Unknown Artist"
                        val artistId = s.albums?.artists?.id
                        val albumTitle = s.albums?.title
                        val imageUrl = LocalStorageManager.resolveImageUri(ImageBucket.ALBUMS, s.albums?.imagePath)

                        LikedSongItem(
                            song = song,
                            artistName = artistName,
                            imageUrl = imageUrl,
                            artistId = artistId,
                            albumTitle = albumTitle
                        )
                    }

                    _uiState.value = LikedSongsUiState(
                        songs = items,
                        isLoading = false
                    )

                    // Cache in Room for offline access
                    withContext(Dispatchers.IO) {
                        try {

                            likedRelations.forEach { relation ->
                                val s = relation.songs ?: return@forEach
                                val albumNested = s.albums
                                val artistNested = albumNested?.artists

                                if (artistNested != null && !artistNested.id.isNullOrBlank()) {
                                    val existingArtist = db.artistDao().getArtistById(artistNested.id)
                                    db.artistDao().insertArtist(
                                        ArtistEntity(
                                            id = artistNested.id,
                                            created_at = existingArtist?.created_at ?: java.time.Instant.now().toString(),
                                            name = artistNested.name,
                                            image_path = existingArtist?.image_path,
                                            local_image_path = existingArtist?.local_image_path
                                        )
                                    )
                                }

                                if (albumNested != null && !albumNested.id.isNullOrBlank()) {
                                    val existingAlbum = db.albumDao().getAlbumById(albumNested.id)
                                    db.albumDao().insertAlbum(
                                        AlbumEntity(
                                            id = albumNested.id,
                                            created_at = existingAlbum?.created_at ?: java.time.Instant.now().toString(),
                                            title = albumNested.title,
                                            image_path = albumNested.imagePath,
                                            artist_id = artistNested?.id,
                                            genre = existingAlbum?.genre,
                                            release_type = existingAlbum?.release_type,
                                            local_image_path = existingAlbum?.local_image_path
                                        )
                                    )
                                }

                                val existing = db.songDao().getSongById(s.id)

                                // Check if song_path changed on server for an existing download
                                if (existing != null && existing.is_downloaded && !existing.song_path.isNullOrBlank() &&
                                    !s.songPath.isNullOrBlank() && existing.song_path != s.songPath) {
                                    Log.i("LikedSongsViewModel", "Song audio file was updated in Supabase for ${s.title}: ${existing.song_path} -> ${s.songPath}")
                                    LocalStorageManager.deleteAudioFile(s.id)
                                    if (NetworkMonitor.canDownloadNow(getApplication())) {
                                        DownloadManager.downloadSongById(s.id, "liked", userId)
                                    }
                                }

                                db.songDao().insertSong(
                                    SongEntity(
                                        id = s.id,
                                        created_at = relation.createdAt ?: java.time.Instant.now().toString(),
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

                                // Insert junction row so getLikedSongs(userId) returns all songs when offline!
                                val likedAt = relation.createdAt ?: java.time.Instant.now().toString()
                                db.likedSongDao().insertLikedSong(
                                    com.musebuzz.app.data.local.entities.LikedSongEntity(
                                        user_id = userId,
                                        song_id = s.id,
                                        created_at = likedAt,
                                        sync_status = com.musebuzz.app.data.local.SyncStatus.SYNCED
                                    )
                                )
                            }
                        } catch (e: Exception) {
                            // ignore cache failure
                        }
                    }
                } catch (e: Exception) {
                    if (_uiState.value.songs.isEmpty()) {
                        _uiState.value = LikedSongsUiState(
                            isLoading = false,
                            error = e.localizedMessage ?: "Failed to load liked songs"
                        )
                    } else {
                        _uiState.value = _uiState.value.copy(isLoading = false)
                    }
                }
            } else {
                _uiState.value = _uiState.value.copy(isLoading = false)
            }
        }
    }
}
