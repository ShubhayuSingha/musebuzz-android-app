package com.musebuzz.app.data.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class AlbumWithArtistNested(
    val id: String,
    val title: String,
    @SerialName("image_path") val imagePath: String? = null,
    val artists: ArtistNested? = null
)

@Serializable
data class SavedAlbumLibraryRow(
    @SerialName("user_id") val userId: String,
    @SerialName("album_id") val albumId: String,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("last_accessed_at") val lastAccessedAt: String? = null,
    val albums: AlbumWithArtistNested? = null
)

@Serializable
data class SavedArtistLibraryRow(
    @SerialName("user_id") val userId: String,
    @SerialName("artist_id") val artistId: String,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("last_accessed_at") val lastAccessedAt: String? = null,
    val artists: Artist? = null
)
