package com.musebuzz.app.data.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class Artist(
    val id: String,
    val name: String,
    @SerialName("image_path")
    val imagePath: String? = null,
    @SerialName("created_at")
    val createdAt: String? = null
)
