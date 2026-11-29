package com.musebuzz.app.data.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class UserContextSetting(
    @SerialName("user_id") val userId: String,
    @SerialName("context_id") val contextId: String,
    @SerialName("shuffle_mode") val shuffleMode: Boolean? = null,
    @SerialName("repeat_mode") val repeatMode: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null
)
