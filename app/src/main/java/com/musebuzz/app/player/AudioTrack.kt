package com.musebuzz.app.player

import com.musebuzz.app.data.models.Song
import kotlinx.serialization.Serializable

@Serializable
data class AudioTrack(
    val song: Song,
    val artistName: String? = "Unknown Artist",
    val imageUrl: String? = null,
    val artistId: String? = null,
    val albumTitle: String? = null
)
