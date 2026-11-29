package com.musebuzz.app.data

import android.content.Context
import android.os.Build
import android.util.Log
import com.musebuzz.app.data.local.ImageBucket
import com.musebuzz.app.data.local.LocalStorageManager
import com.musebuzz.app.data.local.NetworkMonitor
import com.musebuzz.app.data.models.*
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.rpc
import io.github.jan.supabase.storage.storage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.math.roundToInt

@Serializable
data class MatchSongResultDto(
    val id: String,
    val title: String? = null,
    @SerialName("song_path") val songPath: String? = null,
    @SerialName("duration_seconds") val durationSeconds: Long? = null,
    @SerialName("album_id") val albumId: String? = null,
    val language: String? = null,
    @SerialName("lyrics_snippet") val lyricsSnippet: String? = null,
    val similarity: Double? = null
)

private data class CandidateSongData(
    val dto: SongSearchDto,
    val vectorSimilarity: Double? = null
)

object SemanticSearchManager {
    private const val TAG = "SemanticSearchManager"
    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
        GeminiEmbeddingClient.init(context)
    }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val STOP_WORDS = setOf(
        "a", "an", "and", "are", "as", "at", "be", "by", "for", "from",
        "has", "he", "in", "is", "it", "its", "of", "on", "that", "the",
        "to", "was", "were", "will", "with"
    )

    /**
     * Converts any foreign script (Japanese Kanji/Kana, Devanagari Hindi, Korean Hangul, etc.)
     * into standard Latin/ASCII characters using Android's built-in ICU Transliterator.
     */
    fun transliterateToLatin(text: String?): String {
        if (text.isNullOrBlank()) return ""
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return try {
                val transliterator = android.icu.text.Transliterator.getInstance("Any-Latin; Latin-ASCII")
                transliterator.transliterate(text)
            } catch (_: Throwable) {
                text
            }
        }
        return text
    }

    private fun isTokenMatched(token: String, text: String, transliteratedText: String): Boolean {
        if (token.isBlank()) return false
        if (text.contains(token) || transliteratedText.contains(token)) return true
        if (SearchManager.isFuzzyMatch(token, text) || SearchManager.isFuzzyMatch(token, transliteratedText)) return true
        return false
    }

    /**
     * Performs a resilient hybrid search:
     * 1. Multi-Token Bag-of-Words with Cross-Field Intent matching (Title + Artist + Album).
     * 2. Android ICU transliteration (cross-script matching: Romaji -> Kanji, Hinglish -> Devanagari, etc.).
     * 3. 768-d Gemini Vector embeddings via Supabase pgvector RPC "match_songs".
     * 4. Offline Room DB fallback & error resilience.
     */
    suspend fun performSemanticSearch(query: String): Pair<List<SearchResultItem>, Boolean> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@withContext Pair(emptyList(), false)

        val normQuery = SearchManager.normalizeText(trimmed)
        val queryTokens = normQuery.split(" ").filter { it.isNotBlank() }
        if (queryTokens.isEmpty()) return@withContext Pair(emptyList(), false)

        val nonStopTokens = queryTokens.filter { !STOP_WORDS.contains(it) }.ifEmpty { queryTokens }

        // If offline -> fast local search
        if (!NetworkMonitor.isCurrentlyOnline()) {
            Log.i(TAG, "Offline mode detected: routing to local database search")
            val localResults = SearchManager.performSearch(trimmed)
            return@withContext Pair(localResults, false)
        }

        coroutineScope {
            var isSemanticSuccess = false

            // 1. Vector Search Arm (Gemini 768-d -> Supabase match_songs RPC)
            val semanticDeferred = async {
                try {
                    val queryVector = GeminiEmbeddingClient.getEmbedding(trimmed)
                    if (queryVector != null && queryVector.size == 768) {
                        val rpcParams = buildJsonObject {
                            putJsonArray("query_embedding") {
                                queryVector.forEach { add(JsonPrimitive(it)) }
                            }
                            put("match_threshold", 0.20)
                            put("match_count", 35)
                            putJsonArray("exclude_ids") { }
                        }
                        val res = Supabase.client.postgrest.rpc(
                            function = "match_songs",
                            parameters = rpcParams
                        ).decodeList<MatchSongResultDto>()
                        if (res.isNotEmpty()) {
                            isSemanticSuccess = true
                        }
                        res
                    } else emptyList()
                } catch (e: Exception) {
                    Log.w(TAG, "match_songs RPC failed: ${e.message}")
                    emptyList()
                }
            }

            // 2. Direct Targeted Multi-Token Songs Query in Supabase
            val directSongsDeferred = async {
                try {
                    val safeTokens = nonStopTokens.take(6).map { it.replace(Regex("[%_\\\\(),]"), "").trim() }.filter { it.length >= 2 }
                    val safeFull = trimmed.replace(Regex("[%_\\\\(),]"), " ").trim()
                    Supabase.client.from("songs")
                        .select(
                            columns = Columns.raw("""
                                id,
                                title,
                                song_path,
                                duration_seconds,
                                album_id,
                                language,
                                lyrics_snippet,
                                albums (
                                    id,
                                    title,
                                    image_path,
                                    genre,
                                    release_type,
                                    artists (
                                        id,
                                        name
                                    )
                                )
                            """.trimIndent())
                        ) {
                            filter {
                                or {
                                    ilike("title", "%$safeFull%")
                                    ilike("language", "%$safeFull%")
                                    for (tok in safeTokens) {
                                        ilike("title", "%$tok%")
                                        ilike("language", "%$tok%")
                                    }
                                }
                            }
                            limit(40)
                        }
                        .decodeList<SongSearchDto>()
                } catch (e: Exception) {
                    Log.w(TAG, "Direct token songs query failed: ${e.message}")
                    emptyList()
                }
            }

            // 3. Keyword Search Arm (gets candidate artists, albums, mixes)
            val keywordDeferred = async {
                try {
                    SearchManager.performSearch(trimmed)
                } catch (e: Exception) {
                    Log.w(TAG, "Keyword search arm failed: ${e.message}")
                    emptyList()
                }
            }

            val rawSemanticMatches = semanticDeferred.await()
            val rawDirectSongs = directSongsDeferred.await()
            val keywordResults = keywordDeferred.await()

            // If semantic returned matches, enrich their album/artist metadata
            val enrichedSemanticSongs = if (rawSemanticMatches.isNotEmpty()) {
                enrichSemanticSongs(rawSemanticMatches)
            } else {
                emptyList()
            }

            // Pool all candidate songs together
            val allCandidateSongs = mutableMapOf<String, CandidateSongData>()

            for ((dto, rawSim) in enrichedSemanticSongs) {
                allCandidateSongs[dto.id] = CandidateSongData(dto = dto, vectorSimilarity = rawSim)
            }

            for (dto in rawDirectSongs) {
                if (!allCandidateSongs.containsKey(dto.id)) {
                    allCandidateSongs[dto.id] = CandidateSongData(dto = dto, vectorSimilarity = null)
                }
            }

            for (item in keywordResults) {
                if (item is SearchResultItem.SongItem && !allCandidateSongs.containsKey(item.id)) {
                    val dto = SongSearchDto(
                        id = item.id,
                        title = item.title,
                        songPath = item.song?.songPath,
                        durationSeconds = item.song?.durationSeconds,
                        albumId = item.albumId,
                        language = item.song?.language,
                        lyricsSnippet = item.song?.lyricsSnippet,
                        albums = AlbumWithArtistNestedDto(
                            id = item.albumId ?: "",
                            title = item.albumTitle,
                            imagePath = item.imagePath,
                            genre = null,
                            releaseType = null,
                            artists = ArtistNestedDto(
                                id = item.artistId ?: "",
                                name = item.artistName
                            )
                        )
                    )
                    allCandidateSongs[item.id] = CandidateSongData(dto = dto, vectorSimilarity = null)
                }
            }

            // Score and rank all candidate tracks
            val scoredSongs = allCandidateSongs.values.map { candidate ->
                scoreAndFormatSong(candidate.dto, candidate.vectorSimilarity, nonStopTokens, normQuery)
            }.sortedByDescending { it.score }

            val finalMerged = mergeHybridResults(scoredSongs, keywordResults)
            Pair(finalMerged, isSemanticSuccess || scoredSongs.isNotEmpty())
        }
    }

    private suspend fun enrichSemanticSongs(
        rawMatches: List<MatchSongResultDto>
    ): List<Pair<SongSearchDto, Double>> = withContext(Dispatchers.IO) {
        val songIds = rawMatches.map { it.id }.filter { it.isNotBlank() }
        if (songIds.isEmpty()) return@withContext emptyList()

        val fullSongs = try {
            Supabase.client.from("songs")
                .select(
                    columns = Columns.raw("""
                        id,
                        title,
                        song_path,
                        duration_seconds,
                        album_id,
                        language,
                        lyrics_snippet,
                        albums (
                            id,
                            title,
                            image_path,
                            genre,
                            release_type,
                            artists (
                                id,
                                name
                            )
                        )
                    """.trimIndent())
                ) {
                    filter {
                        isIn("id", songIds)
                    }
                }
                .decodeList<SongSearchDto>()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to enrich semantic songs with albums/artists: ${e.message}")
            emptyList()
        }

        val enrichedMap = fullSongs.associateBy { it.id }

        rawMatches.mapIndexedNotNull { index, match ->
            val enriched = enrichedMap[match.id]
            if (enriched != null) {
                val rawSim = match.similarity ?: (0.94 - (index * 0.025)).coerceIn(0.55, 0.98)
                Pair(enriched, rawSim)
            } else null
        }
    }

    private fun scoreAndFormatSong(
        dto: SongSearchDto,
        vectorSimilarity: Double?,
        queryTokens: List<String>,
        normQuery: String
    ): SearchResultItem.SongItem {
        val songTitle = dto.title.orEmpty().ifBlank { "Untitled Track" }
        val albumObj = dto.albums
        val artistObj = albumObj?.artists
        val artistName = artistObj?.name.orEmpty().ifBlank { "Unknown Artist" }
        val albumTitle = albumObj?.title.orEmpty()
        val songLang = dto.language.orEmpty()

        // Normalize native and Latin-transliterated text
        val normTitle = SearchManager.normalizeText(songTitle)
        val latinTitle = SearchManager.normalizeText(transliterateToLatin(songTitle))

        val normArtist = SearchManager.normalizeText(artistName)
        val latinArtist = SearchManager.normalizeText(transliterateToLatin(artistName))

        val normAlbum = SearchManager.normalizeText(albumTitle)
        val latinAlbum = SearchManager.normalizeText(transliterateToLatin(albumTitle))

        val normLang = SearchManager.normalizeText(songLang)

        // Count matched tokens
        var matchedTitleCount = 0
        var matchedArtistCount = 0
        var matchedAlbumCount = 0
        var totalMatchedTokens = 0

        for (tok in queryTokens) {
            val titleMatch = isTokenMatched(tok, normTitle, latinTitle)
            val artistMatch = isTokenMatched(tok, normArtist, latinArtist)
            val albumMatch = isTokenMatched(tok, normAlbum, latinAlbum)
            val langMatch = normLang.contains(tok)

            if (titleMatch) matchedTitleCount++
            if (artistMatch) matchedArtistCount++
            if (albumMatch) matchedAlbumCount++

            if (titleMatch || artistMatch || albumMatch || langMatch) {
                totalMatchedTokens++
            }
        }

        val tokenCoverage = if (queryTokens.isNotEmpty()) {
            totalMatchedTokens.toDouble() / queryTokens.size.toDouble()
        } else 0.0

        val fullPhraseMatch = (normTitle == normQuery || latinTitle == normQuery || normArtist == normQuery || latinArtist == normQuery)

        var hybridScore = 0.0

        if (fullPhraseMatch) {
            hybridScore = 150.0
        } else if (tokenCoverage >= 0.99) {
            // 100% of tokens matched across metadata! (e.g. "22 swift", "we never getting together back taylor swift")
            hybridScore = 110.0
            if (matchedTitleCount > 0 && matchedArtistCount > 0) {
                hybridScore += 40.0 // Synergy: song + artist in same query!
            }
        } else if (tokenCoverage >= 0.65) {
            hybridScore = 70.0 + (tokenCoverage * 30.0)
            if (matchedTitleCount > 0 && matchedArtistCount > 0) {
                hybridScore += 25.0
            }
        } else {
            // Vague or vibe query (e.g. "korean shining", "late night drive")
            hybridScore = (tokenCoverage * 40.0)
        }

        // Add Vector Cosine Similarity contribution
        if (vectorSimilarity != null) {
            hybridScore += (vectorSimilarity * 35.0)
        }

        // Standard display subtitle matching regular SearchScreen
        val displaySubtitle = if (artistName.isNotBlank() && albumTitle.isNotBlank()) {
            "Song • $artistName • $albumTitle"
        } else if (artistName.isNotBlank()) {
            "Song • $artistName"
        } else {
            "Song"
        }

        val localImgUrl = LocalStorageManager.resolveImageUri(ImageBucket.ALBUMS, albumObj?.imagePath)

        val song = Song(
            id = dto.id,
            title = songTitle,
            durationSeconds = dto.durationSeconds,
            albumId = dto.albumId,
            songPath = dto.songPath,
            language = dto.language,
            lyricsSnippet = dto.lyricsSnippet
        )

        return SearchResultItem.SongItem(
            id = dto.id,
            score = hybridScore,
            title = songTitle,
            subtitle = displaySubtitle,
            imagePath = albumObj?.imagePath,
            imageUrl = localImgUrl,
            song = song,
            albumId = albumObj?.id,
            albumTitle = albumTitle,
            artistId = artistObj?.id,
            artistName = artistName,
            matchedLyricsSnippet = null,
            semanticMatchPercentage = null
        )
    }

    private fun mergeHybridResults(
        scoredSongs: List<SearchResultItem.SongItem>,
        keywordResults: List<SearchResultItem>
    ): List<SearchResultItem> {
        val merged = mutableListOf<SearchResultItem>()
        val seenIds = mutableSetOf<String>()

        // 1. Identify top exact / strong entity matches (Artist, Album, Playlist, Mix)
        val topExactArtist = keywordResults.firstOrNull { it is SearchResultItem.ArtistItem && it.score >= 70.0 }
        val topExactAlbum = keywordResults.firstOrNull { it is SearchResultItem.AlbumItem && it.score >= 70.0 }
        val topExactPlaylist = keywordResults.firstOrNull { it is SearchResultItem.PlaylistItem && it.score >= 60.0 }

        val topEntities = listOfNotNull(topExactArtist, topExactAlbum, topExactPlaylist)
            .sortedByDescending { it.score }

        for (entity in topEntities) {
            if (seenIds.add(entity.id)) {
                merged.add(entity)
            }
        }

        // 2. Add top smart songs (up to 6 top songs with high relevance)
        val topSongs = scoredSongs.take(6)
        for (song in topSongs) {
            if (seenIds.add(song.id)) {
                merged.add(song)
            }
        }

        // 3. Add other matching playlists, mixes, albums, and artists
        val otherEntities = keywordResults.filter { it !is SearchResultItem.SongItem }
        for (item in otherEntities) {
            if (seenIds.add(item.id)) {
                merged.add(item)
            }
        }

        // 4. Append remaining songs
        for (song in scoredSongs.drop(6)) {
            if (seenIds.add(song.id)) {
                merged.add(song)
            }
        }

        return merged
    }
}
