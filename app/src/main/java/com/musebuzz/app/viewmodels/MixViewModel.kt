package com.musebuzz.app.viewmodels

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.musebuzz.app.data.Supabase
import com.musebuzz.app.data.local.ImageBucket
import com.musebuzz.app.data.local.LocalStorageManager
import com.musebuzz.app.data.local.MuseBuzzDatabase
import com.musebuzz.app.data.local.NetworkMonitor
import com.musebuzz.app.data.local.entities.AlbumEntity
import com.musebuzz.app.data.local.entities.ArtistEntity
import com.musebuzz.app.data.local.entities.GeneratedPlaylistEntity
import com.musebuzz.app.data.local.entities.SongEntity
import com.musebuzz.app.data.models.GeneratedPlaylist
import com.musebuzz.app.data.models.Song
import com.musebuzz.app.data.models.SongNested
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class MixTrackItem(
    val song: Song,
    val artistName: String? = null,
    val imageUrl: String? = null,
    val artistId: String? = null,
    val albumTitle: String? = null
)

data class MixUiState(
    val mix: GeneratedPlaylist? = null,
    val imageUrl: String? = null,
    val authorName: String = "MuseBuzz",
    val songs: List<MixTrackItem> = emptyList(),
    val isLoading: Boolean = true,
    val error: String? = null
)

class MixViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(MixUiState())
    val uiState: StateFlow<MixUiState> = _uiState

    fun loadMix(mixId: String) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoading = true, error = null)
            val db = MuseBuzzDatabase.getInstance(getApplication())

            // 1. Try loading from Room DB first (offline-first & instant UI)
            withContext(Dispatchers.IO) {
                try {
                    val localMix = db.generatedPlaylistDao().getMixById(mixId)
                    if (localMix != null) {
                        val songIds = localMix.song_ids ?: emptyList()
                        val localSongs = if (songIds.isNotEmpty()) db.songDao().getSongsByIds(songIds) else emptyList()
                        val songMap = localSongs.associateBy { it.id }
                        val orderedSongs = songIds.mapNotNull { songMap[it] }
                        val mappedItems = orderedSongs.map { s ->
                            val localAlbum = s.album_id?.let { db.albumDao().getAlbumById(it) }
                            val localArtist = localAlbum?.artist_id?.let { db.artistDao().getArtistById(it) }
                            val imgUrl = LocalStorageManager.resolveImageUri(
                                ImageBucket.ALBUMS,
                                localAlbum?.image_path ?: localAlbum?.local_image_path
                            )
                            MixTrackItem(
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
                        val mixObj = GeneratedPlaylist(
                            id = localMix.id,
                            userId = localMix.user_id,
                            title = localMix.title,
                            description = localMix.description,
                            imageUrl = localMix.image_url,
                            songIds = localMix.song_ids,
                            type = localMix.type,
                            createdAt = localMix.created_at
                        )
                        val isOnline = NetworkMonitor.isCurrentlyOnline()
                        val hasAllSongs = mappedItems.size == songIds.size
                        _uiState.value = MixUiState(
                            mix = mixObj,
                            imageUrl = LocalStorageManager.resolveImageUri(ImageBucket.ALBUMS, localMix.image_url),
                            authorName = "MuseBuzz",
                            songs = mappedItems,
                            isLoading = if (isOnline) !hasAllSongs else false
                        )
                    }
                } catch (e: Exception) {
                    // ignore local read failure
                }
            }

            // 2. If online, fetch authoritative remote mix data
            if (NetworkMonitor.isCurrentlyOnline()) {
                try {
                    val mix = Supabase.client.from("generated_playlists")
                        .select {
                            filter {
                                eq("id", mixId)
                            }
                        }
                        .decodeSingle<GeneratedPlaylist>()

                    val imageUrl = LocalStorageManager.resolveImageUri(ImageBucket.ALBUMS, mix.imageUrl)

                    val songIds = mix.songIds ?: emptyList()
                    val songRows = if (songIds.isNotEmpty()) {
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
                    } else {
                        emptyList()
                    }

                    val songRowMap = songRows.associateBy { it.id }
                    val orderedSongRows = songIds.mapNotNull { songRowMap[it] }
                    val items = orderedSongRows.map { s ->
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
                        MixTrackItem(
                            song = song,
                            artistName = artistName,
                            imageUrl = albumImageUrl,
                            artistId = artistId,
                            albumTitle = albumTitle
                        )
                    }

                    _uiState.value = MixUiState(
                        mix = mix,
                        imageUrl = imageUrl,
                        authorName = "MuseBuzz",
                        songs = items,
                        isLoading = false
                    )

                    // Cache in Room for offline access
                    withContext(Dispatchers.IO) {
                        try {
                            val existingMix = db.generatedPlaylistDao().getMixById(mix.id)
                            db.generatedPlaylistDao().insertMix(
                                GeneratedPlaylistEntity(
                                    id = mix.id,
                                    user_id = mix.userId,
                                    title = mix.title,
                                    description = mix.description,
                                    image_url = mix.imageUrl,
                                    song_ids = mix.songIds,
                                    type = mix.type,
                                    created_at = mix.createdAt ?: java.time.Instant.now().toString(),
                                    is_downloaded = existingMix?.is_downloaded ?: false
                                )
                            )

                            songRows.forEach { s ->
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
                                    android.util.Log.i("MixViewModel", "Audio file changed for mix song ${s.title}: ${existing.song_path} -> ${s.songPath}")
                                    LocalStorageManager.deleteAudioFile(s.id)
                                }

                                db.songDao().insertSong(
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
                        } catch (e: Exception) {
                            // ignore cache failure
                        }
                    }
                } catch (e: Exception) {
                    if (_uiState.value.mix == null) {
                        _uiState.value = MixUiState(
                            isLoading = false,
                            error = e.localizedMessage ?: "Failed to load mix"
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
