package com.musebuzz.app.data.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class AlbumWithSongsNested(
    val id: String,
    val title: String,
    @SerialName("image_path") val imagePath: String? = null,
    val genre: String? = null,
    @SerialName("release_type") val releaseType: String? = null,
    val songs: List<Song>? = emptyList()
)

@Serializable
data class ArtistWithAlbumsAndSongs(
    val id: String,
    val name: String,
    @SerialName("image_path") val imagePath: String? = null,
    val albums: List<AlbumWithSongsNested>? = emptyList()
)
