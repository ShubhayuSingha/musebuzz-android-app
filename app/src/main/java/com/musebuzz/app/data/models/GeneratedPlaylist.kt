package com.musebuzz.app.data.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class GeneratedPlaylist(
    val id: String,
    @SerialName("user_id") val userId: String,
    val title: String,
    val description: String? = null,
    @SerialName("image_url") val imageUrl: String? = null,
    @SerialName("song_ids") val songIds: List<String>? = emptyList(),
    val type: String,
    @SerialName("created_at") val createdAt: String? = null
)
