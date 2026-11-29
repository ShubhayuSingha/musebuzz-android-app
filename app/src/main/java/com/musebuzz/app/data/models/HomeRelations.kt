package com.musebuzz.app.data.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class SavedAlbumWithRelations(
    @SerialName("user_id") val userId: String,
    @SerialName("album_id") val albumId: String,
    @SerialName("last_accessed_at") val lastAccessedAt: String? = null,
    val albums: AlbumWithSongsAndArtist? = null
)

@Serializable
data class SavedArtistWithRelations(
    @SerialName("user_id") val userId: String,
    @SerialName("artist_id") val artistId: String,
    @SerialName("last_accessed_at") val lastAccessedAt: String? = null,
    val artists: Artist? = null
)

@Serializable
data class AlbumWithSongsAndArtist(
    val id: String,
    val title: String,
    @SerialName("image_path") val imagePath: String? = null,
    val genre: String? = null,
    @SerialName("release_type") val releaseType: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    val artists: ArtistNested? = null,
    val songs: List<Song>? = emptyList()
)
