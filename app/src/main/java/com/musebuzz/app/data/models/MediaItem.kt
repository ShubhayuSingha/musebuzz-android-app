package com.musebuzz.app.data.models

data class MediaItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val type: MediaType,
    val imageUrl: String? = null
)

enum class MediaType { ALBUM, PLAYLIST, ARTIST, MIX, LIKED }

val dummyJumpBackIn = listOf(
    MediaItem("liked", "Liked Songs", "Playlist • 142 songs", MediaType.LIKED),
    MediaItem("2", "The Weeknd", "Artist", MediaType.ARTIST),
    MediaItem("3", "Starboy", "Album • The Weeknd", MediaType.ALBUM),
    MediaItem("4", "Chill Lo-Fi", "Mix • Made for you", MediaType.MIX),
)

val dummyPlaylists = listOf(
    MediaItem("p1", "Driving at Night", "Playlist • You", MediaType.PLAYLIST),
    MediaItem("p2", "Workout Hype", "Playlist • You", MediaType.PLAYLIST),
)

val dummyAlbums = listOf(
    MediaItem("a1", "Dawn FM", "Album • The Weeknd", MediaType.ALBUM),
    MediaItem("a2", "Currents", "Album • Tame Impala", MediaType.ALBUM),
    MediaItem("a3", "Random Access Memories", "Album • Daft Punk", MediaType.ALBUM),
)
