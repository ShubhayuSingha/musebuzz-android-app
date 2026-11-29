package com.musebuzz.app.data.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class PlaylistInsertRow(
    @SerialName("user_id") val userId: String,
    val title: String,
    val type: String = "personal",
    val description: String? = null,
    @SerialName("image_path") val imagePath: String? = null,
    @SerialName("last_accessed_at") val lastAccessedAt: String? = null,
    @SerialName("created_at") val createdAt: String? = null
)

@Serializable
data class PlaylistUpdateRow(
    val title: String,
    val description: String? = null
)

@Serializable
data class PlaylistSongInsertRow(
    @SerialName("playlist_id") val playlistId: String,
    @SerialName("song_id") val songId: String,
    @SerialName("song_order") val songOrder: Double
)

@Serializable
data class PlaylistSongCheckRow(
    @SerialName("playlist_id") val playlistId: String,
    @SerialName("song_id") val songId: String
)
