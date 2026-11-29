package com.musebuzz.app.data.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
data class PriorityQueueItem(
    val id: String,
    val uid: String? = null
)

@Serializable
data class ContextInfo(
    val id: String? = null,
    val type: String? = null,
    val title: String? = null
)

@Serializable
data class QueueStateJson(
    val ids: List<String>? = emptyList(),
    val priority: List<PriorityQueueItem>? = emptyList(),
    val autoplay: List<String>? = emptyList(),
    val isShuffled: Boolean? = false,
    val shuffledOrder: List<String>? = emptyList(),
    val isPlayingPriority: Boolean? = false,
    val isPlayingAutoplay: Boolean? = false,
    val lastActiveId: String? = null,
    val context: ContextInfo? = null
)

@Serializable
data class PlaybackStateRow(
    @SerialName("user_id") val userId: String,
    @SerialName("active_song_id") val activeSongId: String? = null,
    @SerialName("is_playing") val isPlaying: Boolean? = null,
    @SerialName("progress_ms") val progressMs: Int? = null,
    @SerialName("queue_state") val queueState: JsonElement? = null,
    @SerialName("updated_at") val updatedAt: String? = null
)
