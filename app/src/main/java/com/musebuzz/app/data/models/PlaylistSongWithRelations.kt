package com.musebuzz.app.data.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class PlaylistSongWithRelations(
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("song_order") val songOrder: Double? = null,
    val songs: SongNested? = null
)
