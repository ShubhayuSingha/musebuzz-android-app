package com.musebuzz.app.data.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
data class ListeningHistoryRow(
    @SerialName("id") val id: String = UUID.randomUUID().toString(),
    @SerialName("user_id") val userId: String,
    @SerialName("song_id") val songId: String,
    @SerialName("context_type") val contextType: String? = null,
    @SerialName("played_at") val playedAt: String,
    @SerialName("duration_listened") val durationListened: Int? = null,
    @SerialName("skipped") val skipped: Boolean? = null,
    @SerialName("completed") val completed: Boolean? = null
)
