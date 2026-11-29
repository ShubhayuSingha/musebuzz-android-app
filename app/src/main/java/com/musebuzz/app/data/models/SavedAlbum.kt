package com.musebuzz.app.data.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class SavedAlbum(
    @SerialName("user_id") val userId: String,
    @SerialName("album_id") val albumId: String,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("last_accessed_at") val lastAccessedAt: String? = null
)
