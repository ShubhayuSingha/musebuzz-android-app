package com.musebuzz.app.viewmodels

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.musebuzz.app.data.Supabase
import com.musebuzz.app.data.local.DownloadManager
import com.musebuzz.app.data.local.ImageBucket
import com.musebuzz.app.data.local.LocalStorageManager
import com.musebuzz.app.data.local.MuseBuzzDatabase
import com.musebuzz.app.data.local.NetworkMonitor
import com.musebuzz.app.data.local.entities.AlbumEntity
import com.musebuzz.app.data.local.entities.ArtistEntity
import com.musebuzz.app.data.local.entities.SongEntity
import com.musebuzz.app.data.models.Album
import com.musebuzz.app.data.models.AlbumWithSongsAndArtist
import com.musebuzz.app.data.models.Artist
import com.musebuzz.app.data.models.Song
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.storage.storage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AlbumUiState(
    val album: Album? = null,
    val artistName: String? = null,
    val artistId: String? = null,
    val imageUrl: String? = null,
    val songs: List<Song> = emptyList(),
    val isLoading: Boolean = true,
    val error: String? = null
)

class AlbumViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(AlbumUiState())
    val uiState: StateFlow<AlbumUiState> = _uiState

    fun loadAlbum(albumId: String) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoading = true, error = null)
            val db = MuseBuzzDatabase.getInstance(getApplication())

            // 1. Try loading from Room DB first (offline-first & instant UI)
            withContext(Dispatchers.IO) {
                try {
                    val localAlbum = db.albumDao().getAlbumById(albumId)
                    if (localAlbum != null) {
                        val localSongs = db.songDao().getSongsByAlbumId(albumId)
                        val localArtist = localAlbum.artist_id?.let { db.artistDao().getArtistById(it) }
                        val albumObj = Album(
                            id = localAlbum.id,
                            title = localAlbum.title ?: "Album",
                            imagePath = localAlbum.image_path,
                            genre = localAlbum.genre,
                            releaseType = localAlbum.release_type
                        )
                        val mappedSongs = localSongs.map { s ->
                            Song(
                                id = s.id,
                                title = s.title,
                                durationSeconds = s.duration_seconds,
                                albumId = s.album_id,
                                songPath = s.song_path,
                                language = s.language,
                                lyricsSnippet = s.lyrics_snippet,
                                createdAt = s.created_at
                            )
                        }
                        val imageUrl = LocalStorageManager.resolveImageUri(
                            ImageBucket.ALBUMS,
                            localAlbum.image_path ?: localAlbum.local_image_path
                        )
                        val isOnline = NetworkMonitor.isCurrentlyOnline()
                        val isStillLoading = isOnline && localSongs.isEmpty()
                        _uiState.value = AlbumUiState(
                            album = albumObj,
                            artistName = localArtist?.name ?: "Unknown Artist",
                            artistId = localArtist?.id,
                            imageUrl = imageUrl,
                            songs = mappedSongs,
                            isLoading = isStillLoading
                        )
                    }
                } catch (e: Exception) {
                    // ignore local read failure
                }
            }

            // 2. If online, fetch authoritative remote album data
            if (NetworkMonitor.isCurrentlyOnline()) {
                try {
                    val albumData = Supabase.client.from("albums")
                        .select(
                            columns = Columns.raw("""
                                id,
                                title,
                                image_path,
                                genre,
                                release_type,
                                artists (
                                    id,
                                    name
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
                            filter {
                                eq("id", albumId)
                            }
                        }
                        .decodeSingle<AlbumWithSongsAndArtist>()

                    val album = Album(
                        id = albumData.id,
                        title = albumData.title,
                        imagePath = albumData.imagePath,
                        genre = albumData.genre,
                        releaseType = albumData.releaseType
                    )

                    val imageUrl = LocalStorageManager.resolveImageUri(ImageBucket.ALBUMS, albumData.imagePath)

                    _uiState.value = AlbumUiState(
                        album = album,
                        artistName = albumData.artists?.name ?: "Unknown Artist",
                        artistId = albumData.artists?.id,
                        imageUrl = imageUrl,
                        songs = albumData.songs ?: emptyList(),
                        isLoading = false
                    )

                    // Cache in Room for offline access
                    withContext(Dispatchers.IO) {
                        try {
                            val existingAlbum = db.albumDao().getAlbumById(album.id)
                            db.albumDao().insertAlbum(
                                AlbumEntity(
                                    id = album.id,
                                    created_at = existingAlbum?.created_at ?: java.time.Instant.now().toString(),
                                    title = album.title,
                                    image_path = album.imagePath,
                                    artist_id = albumData.artists?.id,
                                    genre = album.genre,
                                    release_type = album.releaseType,
                                    local_image_path = existingAlbum?.local_image_path
                                )
                            )
                            albumData.artists?.let { a ->
                                a.id?.let { aid ->
                                    val existingArtist = db.artistDao().getArtistById(aid)
                                    db.artistDao().insertArtist(
                                        ArtistEntity(
                                            id = aid,
                                            created_at = existingArtist?.created_at ?: java.time.Instant.now().toString(),
                                            name = a.name,
                                            image_path = existingArtist?.image_path,
                                            local_image_path = existingArtist?.local_image_path
                                        )
                                    )
                                }
                            }

                            albumData.songs?.let { sList ->
                                val songEntities = sList.map { s ->
                                    val existing = db.songDao().getSongById(s.id)

                                    // Detect audio file replacement in Supabase
                                    if (existing != null && existing.is_downloaded && !existing.song_path.isNullOrBlank() &&
                                        !s.songPath.isNullOrBlank() && existing.song_path != s.songPath) {
                                        android.util.Log.i("AlbumViewModel", "Audio file changed for song ${s.title}: ${existing.song_path} -> ${s.songPath}")
                                        LocalStorageManager.deleteAudioFile(s.id)
                                    }

                                    SongEntity(
                                        id = s.id,
                                        created_at = s.createdAt ?: java.time.Instant.now().toString(),
                                        title = s.title,
                                        duration_seconds = s.durationSeconds,
                                        album_id = albumId,
                                        song_path = s.songPath,
                                        language = existing?.language,
                                        tags = existing?.tags,
                                        lyrics_snippet = s.lyricsSnippet ?: existing?.lyrics_snippet,
                                        narration_text = existing?.narration_text,
                                        local_audio_path = existing?.local_audio_path,
                                        is_downloaded = existing?.is_downloaded ?: false,
                                        downloaded_at = existing?.downloaded_at
                                    )
                                }
                                db.songDao().insertSongs(songEntities)
                            }
                        } catch (e: Exception) {
                            // ignore cache failure
                        }
                    }
                } catch (e: Exception) {
                    if (_uiState.value.album == null) {
                        _uiState.value = _uiState.value.copy(
                            isLoading = false,
                            error = e.localizedMessage ?: "Failed to load album"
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
