package com.musebuzz.app.data.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class Song(
    val id: String,
    val title: String? = null,
    @SerialName("duration_seconds")
    val durationSeconds: Long? = null,
    @SerialName("album_id")
    val albumId: String? = null,
    @SerialName("song_path")
    val songPath: String? = null,
    val language: String? = null,
    @SerialName("lyrics_snippet")
    val lyricsSnippet: String? = null,
    @SerialName("created_at")
    val createdAt: String? = null
)
