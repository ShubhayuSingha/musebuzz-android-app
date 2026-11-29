package com.musebuzz.app.data.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ArtistNested(
    val id: String? = null,
    val name: String? = null,
    @SerialName("image_path") val imagePath: String? = null
)

@Serializable
data class AlbumNested(
    val id: String? = null,
    val title: String? = null,
    @SerialName("image_path") val imagePath: String? = null,
    val artists: ArtistNested? = null
)

@Serializable
data class SongNested(
    val id: String,
    val title: String? = null,
    @SerialName("duration_seconds") val durationSeconds: Long? = null,
    @SerialName("album_id") val albumId: String? = null,
    @SerialName("song_path") val songPath: String? = null,
    @SerialName("lyrics_snippet") val lyricsSnippet: String? = null,
    val albums: AlbumNested? = null
)

@Serializable
data class LikedSongWithRelations(
    @SerialName("created_at") val createdAt: String? = null,
    val songs: SongNested? = null
)
