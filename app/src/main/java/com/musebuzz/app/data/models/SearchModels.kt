package com.musebuzz.app.data.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class LyricsSnippetLine(
    @SerialName("text_romanized") val textRomanized: String? = null,
    @SerialName("text_native") val textNative: String? = null,
    @SerialName("text_translation") val textTranslation: String? = null,
    val text: String? = null,
    val start: Double? = null,
    val end: Double? = null
)

@Serializable
data class SearchHistoryRow(
    val id: String? = null,
    @SerialName("user_id") val userId: String,
    @SerialName("item_id") val itemId: String,
    @SerialName("item_type") val itemType: String,
    val title: String,
    val subtitle: String? = null,
    @SerialName("image_path") val imagePath: String? = null,
    @SerialName("updated_at") val updatedAt: String
)

@Serializable
data class SongSearchDto(
    val id: String,
    val title: String? = null,
    @SerialName("song_path") val songPath: String? = null,
    @SerialName("duration_seconds") val durationSeconds: Long? = null,
    @SerialName("album_id") val albumId: String? = null,
    val language: String? = null,
    @SerialName("lyrics_snippet") val lyricsSnippet: String? = null,
    val albums: AlbumWithArtistNestedDto? = null
)

@Serializable
data class AlbumWithArtistNestedDto(
    val id: String? = null,
    val title: String? = null,
    @SerialName("image_path") val imagePath: String? = null,
    val genre: String? = null,
    @SerialName("release_type") val releaseType: String? = null,
    val artists: ArtistNestedDto? = null
)

@Serializable
data class ArtistNestedDto(
    val id: String? = null,
    val name: String? = null
)

@Serializable
data class AlbumSearchDto(
    val id: String,
    val title: String,
    @SerialName("image_path") val imagePath: String? = null,
    val genre: String? = null,
    @SerialName("release_type") val releaseType: String? = null,
    val artists: ArtistNestedDto? = null
)

@Serializable
data class ArtistSearchDto(
    val id: String,
    val name: String,
    @SerialName("image_path") val imagePath: String? = null
)

@Serializable
data class PlaylistSearchDto(
    val id: String,
    val title: String,
    val description: String? = null,
    @SerialName("image_path") val imagePath: String? = null,
    @SerialName("user_id") val userId: String? = null
)

@Serializable
data class GeneratedPlaylistSearchDto(
    val id: String,
    val title: String,
    val description: String? = null,
    @SerialName("image_url") val imageUrl: String? = null,
    @SerialName("user_id") val userId: String? = null,
    @SerialName("song_ids") val songIds: List<String>? = emptyList(),
    val type: String? = null
)

enum class SearchResultType {
    SONG,
    ALBUM,
    ARTIST,
    PLAYLIST,
    MIX
}

sealed class SearchResultItem(
    open val id: String,
    open val score: Double,
    open val title: String,
    open val subtitle: String,
    open val imagePath: String?,
    open val imageUrl: String?,
    open val type: SearchResultType
) {
    data class SongItem(
        override val id: String,
        override val score: Double,
        override val title: String,
        override val subtitle: String,
        override val imagePath: String?,
        override val imageUrl: String?,
        val song: Song,
        val albumId: String?,
        val albumTitle: String?,
        val artistId: String?,
        val artistName: String?,
        val matchedLyricsSnippet: String? = null,
        val semanticMatchPercentage: Int? = null
    ) : SearchResultItem(id, score, title, subtitle, imagePath, imageUrl, SearchResultType.SONG)

    data class AlbumItem(
        override val id: String,
        override val score: Double,
        override val title: String,
        override val subtitle: String,
        override val imagePath: String?,
        override val imageUrl: String?,
        val album: Album,
        val artistId: String?,
        val artistName: String?
    ) : SearchResultItem(id, score, title, subtitle, imagePath, imageUrl, SearchResultType.ALBUM)

    data class ArtistItem(
        override val id: String,
        override val score: Double,
        override val title: String,
        override val subtitle: String,
        override val imagePath: String?,
        override val imageUrl: String?,
        val artist: Artist
    ) : SearchResultItem(id, score, title, subtitle, imagePath, imageUrl, SearchResultType.ARTIST)

    data class PlaylistItem(
        override val id: String,
        override val score: Double,
        override val title: String,
        override val subtitle: String,
        override val imagePath: String?,
        override val imageUrl: String?,
        val playlist: Playlist,
        val isGeneratedMix: Boolean = false
    ) : SearchResultItem(id, score, title, subtitle, imagePath, imageUrl, if (isGeneratedMix) SearchResultType.MIX else SearchResultType.PLAYLIST)
}
