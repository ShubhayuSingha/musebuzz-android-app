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
import com.musebuzz.app.data.local.entities.PlaylistEntity
import com.musebuzz.app.data.local.entities.PlaylistSongEntity
import com.musebuzz.app.data.local.entities.SongEntity
import com.musebuzz.app.data.models.Playlist
import com.musebuzz.app.data.models.PlaylistSongWithRelations
import com.musebuzz.app.data.models.Song
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.query.Order
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PlaylistTrackItem(
    val song: Song,
    val artistName: String? = null,
    val imageUrl: String? = null,
    val artistId: String? = null,
    val albumTitle: String? = null
)

data class PlaylistUiState(
    val playlist: Playlist? = null,
    val imageUrl: String? = null,
    val authorName: String = "You",
    val songs: List<PlaylistTrackItem> = emptyList(),
    val isLoading: Boolean = true,
    val error: String? = null
)

class PlaylistViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(PlaylistUiState())
    val uiState: StateFlow<PlaylistUiState> = _uiState

    fun loadPlaylist(playlistId: String) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoading = true, error = null)
            val db = MuseBuzzDatabase.getInstance(getApplication())

            // 1. Try loading from Room DB first (offline-first & instant UI)
            withContext(Dispatchers.IO) {
                try {
                    val localPlaylist = db.playlistDao().getPlaylistById(playlistId)
                    if (localPlaylist != null) {
                        val localSongs = db.playlistDao().getSongsForPlaylistOnce(playlistId)
                        val playlistObj = Playlist(
                            id = localPlaylist.id,
                            title = localPlaylist.title,
                            description = localPlaylist.description,
                            imagePath = localPlaylist.image_path,
                            userId = localPlaylist.user_id,
                            createdAt = localPlaylist.created_at,
                            lastAccessedAt = localPlaylist.last_accessed_at,
                            type = localPlaylist.type
                        )
                        val mappedItems = localSongs.map { s ->
                            val localAlbum = s.album_id?.let { db.albumDao().getAlbumById(it) }
                            val localArtist = localAlbum?.artist_id?.let { db.artistDao().getArtistById(it) }
                            val imgUrl = LocalStorageManager.resolveImageUri(
                                ImageBucket.ALBUMS,
                                localAlbum?.image_path ?: localAlbum?.local_image_path
                            )
                            PlaylistTrackItem(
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
                        val imageUrl = LocalStorageManager.resolveImageUri(
                            ImageBucket.PLAYLISTS,
                            localPlaylist.image_path ?: localPlaylist.local_image_path
                        )
                        val currentUserId = Supabase.client.auth.currentUserOrNull()?.id
                            ?: LocalStorageManager.getActiveLocalUserId(getApplication())
                        val localAuthor = if (localPlaylist.user_id.isNullOrBlank() || localPlaylist.user_id == currentUserId) "You" else "User"
                        val isOnline = NetworkMonitor.isCurrentlyOnline()
                        val isStillLoading = isOnline && localSongs.isEmpty()
                        _uiState.value = PlaylistUiState(
                            playlist = playlistObj,
                            imageUrl = imageUrl,
                            authorName = localAuthor,
                            songs = mappedItems,
                            isLoading = isStillLoading
                        )
                    }
                } catch (e: Exception) {
                    // ignore local read failure
                }
            }

            // 2. If online, fetch authoritative remote playlist data
            if (NetworkMonitor.isCurrentlyOnline()) {
                try {
                    // 1. Fetch Playlist details
                    val playlist = Supabase.client.from("playlists")
                        .select {
                            filter {
                                eq("id", playlistId)
                            }
                        }
                        .decodeSingle<Playlist>()

                    val imageUrl = LocalStorageManager.resolveImageUri(ImageBucket.PLAYLISTS, playlist.imagePath)

                    // 2. Single relational JOIN query for playlist_songs -> songs -> albums -> artists
                    val playlistSongRows = Supabase.client.from("playlist_songs")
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
                                eq("playlist_id", playlistId)
                            }
                            order("song_order", Order.ASCENDING)
                        }
                        .decodeList<PlaylistSongWithRelations>()

                    val items = playlistSongRows.mapNotNull { row ->
                        val s = row.songs ?: return@mapNotNull null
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
                        val albumImageUrl = LocalStorageManager.resolveImageUri(ImageBucket.ALBUMS, s.albums?.imagePath)
                        PlaylistTrackItem(
                            song = song,
                            artistName = artistName,
                            imageUrl = albumImageUrl,
                            artistId = artistId,
                            albumTitle = albumTitle
                        )
                    }

                    val currentUser = Supabase.client.auth.currentUserOrNull()
                    val author = if (playlist.userId == currentUser?.id) "You" else "User"

                    _uiState.value = PlaylistUiState(
                        playlist = playlist,
                        imageUrl = imageUrl,
                        authorName = author,
                        songs = items,
                        isLoading = false
                    )

                    // Cache in Room for offline access, strictly preserving download status
                    withContext(Dispatchers.IO) {
                        try {
                            val existingPl = db.playlistDao().getPlaylistById(playlist.id)
                            val isDl = existingPl?.is_downloaded == true || DownloadManager.isParentDownloaded("playlist", playlist.id)
                            db.playlistDao().insertPlaylist(
                                PlaylistEntity(
                                    id = playlist.id,
                                    user_id = playlist.userId ?: currentUser?.id ?: "",
                                    title = playlist.title,
                                    description = playlist.description,
                                    image_path = playlist.imagePath,
                                    created_at = playlist.createdAt ?: java.time.Instant.now().toString(),
                                    last_accessed_at = playlist.lastAccessedAt ?: java.time.Instant.now().toString(),
                                    type = playlist.type,
                                    is_downloaded = isDl,
                                    local_image_path = existingPl?.local_image_path
                                )
                            )
                            val plSongs = playlistSongRows.mapIndexed { idx, r ->
                                PlaylistSongEntity(
                                    playlist_id = playlistId,
                                    song_id = r.songs?.id ?: "",
                                    song_order = r.songOrder ?: idx.toDouble(),
                                    created_at = r.createdAt ?: java.time.Instant.now().toString()
                                )
                            }.filter { it.song_id.isNotBlank() }
                            db.playlistDao().insertPlaylistSongs(plSongs)

                            playlistSongRows.forEach { row ->
                                val s = row.songs ?: return@forEach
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

                                // Detect audio file replacement in Supabase
                                if (existing != null && existing.is_downloaded && !existing.song_path.isNullOrBlank() &&
                                    !s.songPath.isNullOrBlank() && existing.song_path != s.songPath) {
                                    android.util.Log.i("PlaylistViewModel", "Audio file changed for playlist song ${s.title}: ${existing.song_path} -> ${s.songPath}")
                                    LocalStorageManager.deleteAudioFile(s.id)
                                }

                                db.songDao().insertSong(
                                    SongEntity(
                                        id = s.id,
                                        created_at = row.createdAt ?: java.time.Instant.now().toString(),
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
                        } catch (e: Exception) {
                            // ignore cache failure
                        }
                    }
                } catch (e: Exception) {
                    if (_uiState.value.playlist == null) {
                        _uiState.value = _uiState.value.copy(
                            isLoading = false,
                            error = e.localizedMessage ?: "Failed to load playlist"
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

    fun updateLocalPlaylistDetails(newTitle: String, newDesc: String) {
        val currentPlaylist = _uiState.value.playlist ?: return
        val updated = currentPlaylist.copy(title = newTitle, description = newDesc)
        _uiState.value = _uiState.value.copy(playlist = updated)

        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    val db = MuseBuzzDatabase.getInstance(getApplication())
                    val local = db.playlistDao().getPlaylistById(currentPlaylist.id)
                    if (local != null) {
                        db.playlistDao().insertPlaylist(
                            local.copy(title = newTitle, description = newDesc)
                        )
                    }
                } catch (e: Exception) {
                    // ignore
                }
            }
        }
    }
}
