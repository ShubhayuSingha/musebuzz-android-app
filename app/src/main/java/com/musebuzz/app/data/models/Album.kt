package com.musebuzz.app.data.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class Album(
    val id: String,
    val title: String,
    @SerialName("image_path")
    val imagePath: String? = null,
    @SerialName("artist_id")
    val artistId: String? = null,
    val genre: String? = null,
    @SerialName("release_type")
    val releaseType: String? = null,
    @SerialName("created_at")
    val createdAt: String? = null
)
