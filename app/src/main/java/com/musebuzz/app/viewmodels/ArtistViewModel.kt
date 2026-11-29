package com.musebuzz.app.viewmodels

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.musebuzz.app.data.LibraryManager
import com.musebuzz.app.data.Supabase
import com.musebuzz.app.data.local.ImageBucket
import com.musebuzz.app.data.local.LocalStorageManager
import com.musebuzz.app.data.local.MuseBuzzDatabase
import com.musebuzz.app.data.local.NetworkMonitor
import com.musebuzz.app.data.local.SyncStatus
import com.musebuzz.app.data.local.entities.AlbumEntity
import com.musebuzz.app.data.local.entities.ArtistEntity
import com.musebuzz.app.data.local.entities.SongEntity
import com.musebuzz.app.data.models.ArtistWithAlbumsAndSongs
import com.musebuzz.app.data.models.MediaItem
import com.musebuzz.app.data.models.MediaType
import com.musebuzz.app.data.models.SavedArtist
import com.musebuzz.app.data.models.Song
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ArtistSongItem(
    val song: Song,
    val albumTitle: String? = null,
    val imageUrl: String? = null
)

data class ArtistUiState(
    val artistId: String = "",
    val name: String = "",
    val imageUrl: String? = null,
    val isFollowing: Boolean = false,
    val albumCards: List<MediaItem> = emptyList(),
    val songs: List<ArtistSongItem> = emptyList(),
    val isLoading: Boolean = true,
    val error: String? = null
)

class ArtistViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(ArtistUiState())
    val uiState: StateFlow<ArtistUiState> = _uiState

    fun loadArtist(artistId: String) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoading = true, error = null)
            val db = MuseBuzzDatabase.getInstance(getApplication())

            // 1. Try loading from Room DB first (offline-first & instant UI)
            withContext(Dispatchers.IO) {
                try {
                    val localArtist = db.artistDao().getArtistById(artistId)
                    if (localArtist != null) {
                        val localAlbums = db.albumDao().getAlbumsByArtistId(artistId)
                        val allLocalSongs = mutableListOf<ArtistSongItem>()
                        val albumCards = localAlbums.map { album ->
                            val url = LocalStorageManager.resolveImageUri(
                                ImageBucket.ALBUMS,
                                album.image_path ?: album.local_image_path
                            )
                            val albumSongs = db.songDao().getSongsByAlbumId(album.id)
                            for (s in albumSongs) {
                                allLocalSongs.add(
                                    ArtistSongItem(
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
                                        albumTitle = album.title,
                                        imageUrl = url
                                    )
                                )
                            }
                            MediaItem(
                                id = album.id,
                                title = album.title ?: "Album",
                                subtitle = "Album",
                                type = MediaType.ALBUM,
                                imageUrl = url
                            )
                        }
                        val artistImageUrl = LocalStorageManager.resolveImageUri(
                            ImageBucket.ARTISTS,
                            localArtist.image_path ?: localArtist.local_image_path
                        )
                        val localSaved = db.savedArtistDao().getSavedArtist(artistId)
                        val isFollowing = localSaved != null && localSaved.sync_status != SyncStatus.PENDING_DELETE
                        _uiState.value = ArtistUiState(
                            artistId = localArtist.id,
                            name = localArtist.name ?: "Unknown Artist",
                            imageUrl = artistImageUrl,
                            isFollowing = isFollowing,
                            albumCards = albumCards,
                            songs = allLocalSongs,
                            isLoading = false
                        )
                    }
                } catch (e: Exception) {
                    // ignore local read failure
                }
            }

            // 2. If online, fetch authoritative remote artist data
            if (NetworkMonitor.isCurrentlyOnline()) {
                try {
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
                                        song_path,
                                        lyrics_snippet,
                                        created_at
                                    )
                                )
                            """.trimIndent())
                        ) {
                            filter {
                                eq("id", artistId)
                            }
                        }
                        .decodeSingle<ArtistWithAlbumsAndSongs>()

                    val imageUrl = LocalStorageManager.resolveImageUri(ImageBucket.ARTISTS, artistData.imagePath)

                    val albumsList = artistData.albums ?: emptyList()
                    val albumCards = albumsList.map { album ->
                        val url = LocalStorageManager.resolveImageUri(ImageBucket.ALBUMS, album.imagePath)
                        MediaItem(
                            id = album.id,
                            title = album.title,
                            subtitle = "Album",
                            type = MediaType.ALBUM,
                            imageUrl = url
                        )
                    }

                    val allSongs = mutableListOf<ArtistSongItem>()
                    for (album in albumsList) {
                        val albumImageUrl = LocalStorageManager.resolveImageUri(ImageBucket.ALBUMS, album.imagePath)
                        val albumSongs = album.songs ?: emptyList()
                        for (s in albumSongs) {
                            allSongs.add(ArtistSongItem(song = s, albumTitle = album.title, imageUrl = albumImageUrl))
                        }
                    }

                    val currentUser = Supabase.client.auth.currentUserOrNull()
                    val localExisting = db.savedArtistDao().getSavedArtist(artistId)

                    val isFollowing = if (localExisting?.sync_status == SyncStatus.PENDING_DELETE) {
                        false
                    } else if (currentUser != null) {
                        try {
                            val saved = Supabase.client.from("saved_artists")
                                .select {
                                    filter {
                                        eq("user_id", currentUser.id)
                                        eq("artist_id", artistId)
                                    }
                                }
                                .decodeList<SavedArtist>()
                            saved.isNotEmpty()
                        } catch (e: Exception) {
                            db.savedArtistDao().isArtistSaved(artistId)
                        }
                    } else {
                        db.savedArtistDao().isArtistSaved(artistId)
                    }

                    _uiState.value = ArtistUiState(
                        artistId = artistData.id,
                        name = artistData.name,
                        imageUrl = imageUrl,
                        isFollowing = isFollowing,
                        albumCards = albumCards,
                        songs = allSongs,
                        isLoading = false
                    )

                    // Cache in Room for offline access
                    withContext(Dispatchers.IO) {
                        try {
                            val existingArtist = db.artistDao().getArtistById(artistData.id)
                            db.artistDao().insertArtist(
                                ArtistEntity(
                                    id = artistData.id,
                                    created_at = existingArtist?.created_at ?: java.time.Instant.now().toString(),
                                    name = artistData.name,
                                    image_path = artistData.imagePath,
                                    local_image_path = existingArtist?.local_image_path
                                )
                            )
                            for (album in albumsList) {
                                val existingAlbum = db.albumDao().getAlbumById(album.id)
                                db.albumDao().insertAlbum(
                                    AlbumEntity(
                                        id = album.id,
                                        created_at = existingAlbum?.created_at ?: java.time.Instant.now().toString(),
                                        title = album.title,
                                        image_path = album.imagePath,
                                        artist_id = artistData.id,
                                        genre = album.genre,
                                        release_type = album.releaseType,
                                        local_image_path = existingAlbum?.local_image_path
                                    )
                                )
                                val songs = album.songs ?: emptyList()
                                for (s in songs) {
                                    val existing = db.songDao().getSongById(s.id)
                                    db.songDao().insertSong(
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
                        } catch (e: Exception) {
                            // ignore cache failure
                        }
                    }
                } catch (e: Exception) {
                    if (_uiState.value.name.isBlank()) {
                        _uiState.value = _uiState.value.copy(
                            isLoading = false,
                            error = e.localizedMessage ?: "Failed to load artist"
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

    // Optimistic toggle follow with real database sync to saved_artists
    fun toggleFollow(context: Context? = null) {
        val artistId = _uiState.value.artistId.takeIf { it.isNotBlank() } ?: return
        val current = _uiState.value.isFollowing
        _uiState.value = _uiState.value.copy(isFollowing = !current)

        viewModelScope.launch {
            val success = if (!current) {
                LibraryManager.followArtist(artistId, context)
            } else {
                LibraryManager.unfollowArtist(artistId, context)
            }
            if (!success) {
                // Revert optimistic update on failure
                _uiState.value = _uiState.value.copy(isFollowing = current)
            }
        }
    }
}
