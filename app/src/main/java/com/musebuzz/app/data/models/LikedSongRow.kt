package com.musebuzz.app.data.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class LikedSongRow(
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("user_id") val userId: String,
    @SerialName("song_id") val songId: String
)
