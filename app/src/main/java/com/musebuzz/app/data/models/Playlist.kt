package com.musebuzz.app.data.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class Playlist(
    val id: String,
    val title: String? = null,
    @SerialName("image_path")
    val imagePath: String? = null,
    @SerialName("user_id")
    val userId: String? = null,
    val description: String? = null,
    @SerialName("last_accessed_at")
    val lastAccessedAt: String? = null,
    @SerialName("created_at")
    val createdAt: String? = null,
    val type: String
)
