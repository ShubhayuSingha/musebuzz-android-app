package com.musebuzz.app.data

import android.util.Log
import com.musebuzz.app.data.local.ImageBucket
import com.musebuzz.app.data.local.LocalStorageManager
import com.musebuzz.app.data.local.NetworkMonitor
import com.musebuzz.app.data.models.Song
import com.musebuzz.app.data.models.SongSearchDto
import com.musebuzz.app.player.AudioTrack
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Columns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.random.Random

@Serializable
private data class SongEmbeddingRow(
    val id: String,
    val embedding: JsonElement? = null
)

/**
 * Generates AI Autoplay recommendations (Bucket C) by averaging/weighting the embeddings
 * of the last up to 5 tracks in the queue, adding controlled vector jitter, and querying
 * Supabase `match_songs` pgvector RPC — mirroring nextjs-reference's `useAutoplay`.
 */
object AutoplayManager {
    private const val TAG = "AutoplayManager"
    private const val NOISE_LEVEL = 0.15
    private const val MATCH_THRESHOLD = 0.6
    private const val MATCH_COUNT = 10

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private fun parseEmbedding(element: JsonElement?): DoubleArray? {
        if (element == null) return null
        return try {
            when (element) {
                is JsonArray -> {
                    val values = element.mapNotNull { it.jsonPrimitive.doubleOrNull }
                    if (values.isNotEmpty()) values.toDoubleArray() else null
                }
                is JsonPrimitive -> {
                    val raw = element.content.trim()
                    if (raw.isBlank() || raw == "null") return null
                    val parsed = json.parseToJsonElement(raw)
                    if (parsed is JsonArray) {
                        val values = parsed.mapNotNull { it.jsonPrimitive.doubleOrNull }
                        if (values.isNotEmpty()) values.toDoubleArray() else null
                    } else {
                        null
                    }
                }
                else -> null
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse song embedding: ${e.message}")
            null
        }
    }

    private fun getAverageEmbedding(embeddings: List<DoubleArray>): DoubleArray? {
        if (embeddings.isEmpty()) return null
        val length = embeddings.first().size
        if (length == 0) return null

        val result = DoubleArray(length)
        var validCount = 0
        for (vector in embeddings) {
            if (vector.size != length) continue
            for (i in 0 until length) {
                val v = vector[i]
                if (!v.isNaN()) {
                    result[i] += v
                }
            }
            validCount++
        }
        if (validCount == 0) return null
        for (i in 0 until length) {
            result[i] /= validCount.toDouble()
        }
        return result
    }

    private fun getWeightedVector(
        vectorA: DoubleArray,
        vectorB: DoubleArray?,
        weightA: Double
    ): DoubleArray {
        if (vectorB == null || vectorB.size != vectorA.size) return vectorA
        val weightB = 1.0 - weightA
        return DoubleArray(vectorA.size) { i ->
            (vectorA[i] * weightA) + (vectorB[i] * weightB)
        }
    }

    private fun addNoiseToVector(vector: DoubleArray, noiseLevel: Double = NOISE_LEVEL): DoubleArray {
        return DoubleArray(vector.size) { i ->
            val noise = (Random.nextDouble() * 2.0 - 1.0) * noiseLevel
            vector[i] + (vector[i] * noise)
        }
    }

    suspend fun generateRecommendations(
        bucketA: List<AudioTrack>,
        autoplay: List<AudioTrack>
    ): List<AudioTrack> = withContext(Dispatchers.IO) {
        if (!NetworkMonitor.isCurrentlyOnline()) return@withContext emptyList()

        val effectiveQueue = bucketA + autoplay
        if (effectiveQueue.isEmpty()) return@withContext emptyList()

        val seedIds = effectiveQueue.takeLast(5).map { it.song.id }.filter { it.isNotBlank() }
        if (seedIds.isEmpty()) return@withContext emptyList()

        try {
            // 1. Fetch embeddings for the up to 5 seed tracks
            val seedRows = Supabase.client.from("songs")
                .select(columns = Columns.raw("id, embedding")) {
                    filter {
                        isIn("id", seedIds.distinct())
                    }
                }
                .decodeList<SongEmbeddingRow>()

            if (seedRows.isEmpty()) return@withContext emptyList()

            val vectorMap = seedRows.mapNotNull { row ->
                val vec = parseEmbedding(row.embedding)
                if (vec != null && vec.isNotEmpty()) row.id to vec else null
            }.toMap()

            val orderedVectors = seedIds.mapNotNull { vectorMap[it] }
            if (orderedVectors.isEmpty()) return@withContext emptyList()

            // 2. Compute weighted target vector (70% last song / 30% earlier seeds)
            val baseVector = if (orderedVectors.size == 1) {
                orderedVectors.first()
            } else {
                val lastSongVector = orderedVectors.last()
                val historyVectors = orderedVectors.dropLast(1)
                val historyAverage = getAverageEmbedding(historyVectors)
                getWeightedVector(lastSongVector, historyAverage, 0.7)
            }

            // 3. Add 15% random jitter so recommendations escape the current album while staying in vibe
            val searchVector = addNoiseToVector(baseVector, NOISE_LEVEL)
            if (searchVector.isEmpty()) return@withContext emptyList()

            val excludeIds = effectiveQueue.map { it.song.id }.filter { it.isNotBlank() }.distinct()
            val excludeSet = excludeIds.toSet()

            // 4. Query Supabase match_songs pgvector RPC
            val rpcParams = buildJsonObject {
                putJsonArray("query_embedding") {
                    searchVector.forEach { add(JsonPrimitive(it)) }
                }
                put("match_threshold", MATCH_THRESHOLD)
                put("match_count", MATCH_COUNT)
                putJsonArray("exclude_ids") {
                    excludeIds.forEach { add(JsonPrimitive(it)) }
                }
            }

            val rawMatches = Supabase.client.postgrest.rpc(
                function = "match_songs",
                parameters = rpcParams
            ).decodeList<MatchSongResultDto>()

            val matchedIds = rawMatches.map { it.id }
                .filter { it.isNotBlank() && !excludeSet.contains(it) }
                .distinct()

            if (matchedIds.isEmpty() || !NetworkMonitor.isCurrentlyOnline()) {
                return@withContext emptyList()
            }

            // 5. Hydrate full song + album + artist metadata
            val enrichedSongs = Supabase.client.from("songs")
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
                        isIn("id", matchedIds)
                    }
                }
                .decodeList<SongSearchDto>()

            if (!NetworkMonitor.isCurrentlyOnline()) return@withContext emptyList()

            val enrichedMap = enrichedSongs.associateBy { it.id }
            matchedIds.mapNotNull { id ->
                val dto = enrichedMap[id] ?: return@mapNotNull null
                val album = dto.albums
                val artist = album?.artists
                val imageUrl = LocalStorageManager.resolveImageUri(ImageBucket.ALBUMS, album?.imagePath)
                AudioTrack(
                    song = Song(
                        id = dto.id,
                        title = dto.title,
                        durationSeconds = dto.durationSeconds,
                        albumId = dto.albumId,
                        songPath = dto.songPath,
                        language = dto.language,
                        lyricsSnippet = dto.lyricsSnippet
                    ),
                    artistName = artist?.name ?: "Unknown Artist",
                    imageUrl = imageUrl,
                    artistId = artist?.id,
                    albumTitle = album?.title
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Autoplay recommendation generation failed: ${e.message}")
            emptyList()
        }
    }
}
