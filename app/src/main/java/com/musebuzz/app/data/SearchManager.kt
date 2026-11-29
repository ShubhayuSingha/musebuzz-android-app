package com.musebuzz.app.data

import android.content.Context
import android.util.Log
import com.musebuzz.app.data.local.ImageBucket
import com.musebuzz.app.data.local.LocalStorageManager
import com.musebuzz.app.data.local.MuseBuzzDatabase
import com.musebuzz.app.data.local.NetworkMonitor
import com.musebuzz.app.data.local.entities.AlbumEntity
import com.musebuzz.app.data.local.entities.ArtistEntity
import com.musebuzz.app.data.local.entities.SongEntity
import com.musebuzz.app.data.models.*
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.query.Order
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.time.Instant
import kotlin.math.min

object SearchManager {
    private const val TAG = "SearchManager"
    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val STOP_WORDS = setOf(
        "a", "an", "and", "are", "as", "at", "be", "by", "for", "from",
        "has", "he", "in", "is", "it", "its", "of", "on", "that", "the",
        "to", "was", "were", "will", "with"
    )

    private val _searchHistory = MutableStateFlow<List<SearchHistoryRow>>(emptyList())
    val searchHistory: StateFlow<List<SearchHistoryRow>> = _searchHistory.asStateFlow()

    // In-memory cached artists for instant typo-tolerant fuzzy discovery
    @Volatile
    private var cachedArtists: List<ArtistSearchDto>? = null

    suspend fun preloadArtists() = withContext(Dispatchers.IO) {
        if (cachedArtists == null) {
            try {
                val list = Supabase.client.from("artists")
                    .select(Columns.raw("id, name, image_path"))
                    .decodeList<ArtistSearchDto>()
                cachedArtists = list
                Log.i(TAG, "Cached ${list.size} artists for instant typo search")
            } catch (e: Exception) {
                Log.w(TAG, "Failed to preload artists: ${e.message}")
            }
        }
    }

    fun normalizeText(text: String?): String {
        if (text.isNullOrBlank()) return ""
        return text.lowercase()
            .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun levenshteinDistance(s1: String, s2: String): Int {
        if (s1 == s2) return 0
        if (s1.isEmpty()) return s2.length
        if (s2.isEmpty()) return s1.length

        val dp = IntArray(s2.length + 1) { it }
        for (i in 1..s1.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..s2.length) {
                val temp = dp[j]
                val cost = if (s1[i - 1] == s2[j - 1]) 0 else 1
                dp[j] = min(min(dp[j] + 1, dp[j - 1] + 1), prev + cost)
                prev = temp
            }
        }
        return dp[s2.length]
    }

    fun isFuzzyMatch(token: String, target: String): Boolean {
        if (token.length < 3) return false
        val maxDist = if (token.length <= 5) 1 else 2

        val normTarget = normalizeText(target)
        if (kotlin.math.abs(token.length - normTarget.length) <= maxDist) {
            if (levenshteinDistance(token, normTarget) <= maxDist) return true
        }
        val words = normTarget.split(" ").filter { it.isNotBlank() }
        for (w in words) {
            if (kotlin.math.abs(token.length - w.length) <= maxDist) {
                if (levenshteinDistance(token, w) <= maxDist) return true
            }
        }
        return false
    }

    fun extractCleanLyricsLines(lyricsSnippet: String?): List<LyricsSnippetLine> {
        if (lyricsSnippet.isNullOrBlank()) return emptyList()
        return try {
            json.decodeFromString<List<LyricsSnippetLine>>(lyricsSnippet)
        } catch (_: Exception) {
            emptyList()
        }
    }

    data class LyricsMatchResult(
        val matched: Boolean,
        val matchedSnippet: String? = null,
        val score: Double = 0.0
    )

    fun matchLyricsSnippet(lyricsSnippet: String?, rawQuery: String): LyricsMatchResult {
        if (lyricsSnippet.isNullOrBlank() || rawQuery.isBlank()) {
            return LyricsMatchResult(matched = false)
        }
        val lines = extractCleanLyricsLines(lyricsSnippet)
        if (lines.isEmpty()) return LyricsMatchResult(matched = false)

        val normQuery = normalizeText(rawQuery)
        if (normQuery.isBlank()) return LyricsMatchResult(matched = false)

        // 1. Single line check (both romanized and native)
        for (l in lines) {
            val normRom = normalizeText(l.textRomanized)
            val normNat = normalizeText(l.textNative)
            val normTrans = normalizeText(l.textTranslation)
            val normTxt = normalizeText(l.text)

            if (normRom.contains(normQuery)) {
                return LyricsMatchResult(true, l.textRomanized?.trim(), if (normRom == normQuery) 50.0 else 40.0)
            }
            if (normNat.contains(normQuery)) {
                return LyricsMatchResult(true, l.textNative?.trim(), if (normNat == normQuery) 50.0 else 40.0)
            }
            if (normTrans.contains(normQuery)) {
                return LyricsMatchResult(true, l.textTranslation?.trim(), 35.0)
            }
            if (normTxt.contains(normQuery)) {
                return LyricsMatchResult(true, l.text?.trim(), 40.0)
            }
        }

        // 2. Cross-line check (consecutive pairs)
        for (i in 0 until lines.size - 1) {
            val pairRom = "${lines[i].textRomanized.orEmpty()} ${lines[i + 1].textRomanized.orEmpty()}"
            val pairNat = "${lines[i].textNative.orEmpty()} ${lines[i + 1].textNative.orEmpty()}"

            if (normalizeText(pairRom).contains(normQuery)) {
                val snippet = "${lines[i].textRomanized?.trim()} / ${lines[i + 1].textRomanized?.trim()}"
                return LyricsMatchResult(true, snippet, 32.0)
            }
            if (normalizeText(pairNat).contains(normQuery)) {
                val snippet = "${lines[i].textNative?.trim()} / ${lines[i + 1].textNative?.trim()}"
                return LyricsMatchResult(true, snippet, 32.0)
            }
        }

        // 3. Multi-token co-occurrence
        val tokens = normQuery.split(" ").filter { it.length > 1 }
        if (tokens.size > 1) {
            val allRomText = lines.mapNotNull { it.textRomanized }.joinToString(" ").lowercase()
            val allNatText = lines.mapNotNull { it.textNative }.joinToString(" ").lowercase()

            val allRomFound = tokens.all { allRomText.contains(it) }
            val allNatFound = tokens.all { allNatText.contains(it) }

            if (allRomFound) {
                val firstMatch = lines.firstOrNull { l ->
                    tokens.any { tok -> l.textRomanized?.lowercase()?.contains(tok) == true }
                }?.textRomanized?.trim()
                return LyricsMatchResult(true, firstMatch, 25.0)
            }
            if (allNatFound) {
                val firstMatch = lines.firstOrNull { l ->
                    tokens.any { tok -> l.textNative?.lowercase()?.contains(tok) == true }
                }?.textNative?.trim()
                return LyricsMatchResult(true, firstMatch, 25.0)
            }
        }

        return LyricsMatchResult(matched = false)
    }

    // -------------------------------------------------------------
    // DATABASE QUERYING & COMPOUND RETRIEVAL
    // -------------------------------------------------------------
    suspend fun performSearch(rawQuery: String): List<SearchResultItem> = withContext(Dispatchers.IO) {
        val trimmed = rawQuery.trim()
        if (trimmed.isBlank()) return@withContext emptyList()

        val normQuery = normalizeText(trimmed)
        if (normQuery.isBlank()) return@withContext emptyList()

        val tokens = normQuery.split(" ").filter { it.isNotBlank() }
        val safeFull = trimmed.replace(Regex("[%_\\\\(),]"), " ").trim()
        val nonStopTokens = tokens
            .map { it.replace(Regex("[%_\\\\(),]"), "").trim() }
            .filter { it.length > 1 && !STOP_WORDS.contains(it) }

        val significantTokens = if (nonStopTokens.isNotEmpty()) nonStopTokens.take(3) else tokens.take(2)

        // Generate stem prefixes (e.g., "taykor" -> "tay", "arjit" -> "arj") for typo recovery in SQL
        val stemPrefixes = significantTokens
            .filter { it.length >= 4 }
            .map { it.take(3) }
            .distinct()

        // If offline, execute fast local Room database search with typo tolerance
        if (!NetworkMonitor.isCurrentlyOnline()) {
            return@withContext performLocalDbSearch(trimmed, normQuery, tokens, significantTokens, stemPrefixes)
        }

        // Ensure artists cache is warm
        if (cachedArtists == null) {
            preloadArtists()
        }

        val currentUser = Supabase.client.auth.currentUserOrNull()
        val userId = currentUser?.id

        coroutineScope {
            // 1. In-memory fuzzy match across artists (handles typos like "taykor" -> "Taylor Swift")
            val fuzzyMatchedArtists = mutableListOf<ArtistSearchDto>()
            cachedArtists?.let { artistsList ->
                for (art in artistsList) {
                    val normName = normalizeText(art.name)
                    val isMatch = tokens.any { tok ->
                        normName.contains(tok) || isFuzzyMatch(tok, normName)
                    } || (stemPrefixes.any { p -> normName.contains(p) } && tokens.any { tok -> isFuzzyMatch(tok, normName) })
                    if (isMatch) {
                        fuzzyMatchedArtists.add(art)
                    }
                }
            }

            // Async parallel database requests
            val songsDeferred = async {
                try {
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
                                    ilike("lyrics_snippet", "%$safeFull%")
                                    ilike("language", "%$safeFull%")
                                    for (tok in significantTokens) {
                                        ilike("title", "%$tok%")
                                        ilike("lyrics_snippet", "%$tok%")
                                        ilike("language", "%$tok%")
                                    }
                                    for (prefix in stemPrefixes) {
                                        ilike("title", "%$prefix%")
                                        ilike("lyrics_snippet", "%$prefix%")
                                        ilike("language", "%$prefix%")
                                    }
                                }
                            }
                            limit(45)
                        }
                        .decodeList<SongSearchDto>()
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to query songs: ${e.message}")
                    emptyList()
                }
            }

            val albumsDeferred = async {
                try {
                    Supabase.client.from("albums")
                        .select(
                            columns = Columns.raw("""
                                id,
                                title,
                                image_path,
                                genre,
                                release_type,
                                artists (
                                    id,
                                    name
                                )
                            """.trimIndent())
                        ) {
                            filter {
                                or {
                                    ilike("title", "%$safeFull%")
                                    ilike("genre", "%$safeFull%")
                                    for (tok in significantTokens) {
                                        ilike("title", "%$tok%")
                                        ilike("genre", "%$tok%")
                                    }
                                    for (prefix in stemPrefixes) {
                                        ilike("title", "%$prefix%")
                                        ilike("genre", "%$prefix%")
                                    }
                                }
                            }
                            limit(20)
                        }
                        .decodeList<AlbumSearchDto>()
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to query albums: ${e.message}")
                    emptyList()
                }
            }

            val artistsDeferred = async {
                try {
                    Supabase.client.from("artists")
                        .select(
                            columns = Columns.raw("""
                                id,
                                name,
                                image_path
                            """.trimIndent())
                        ) {
                            filter {
                                or {
                                    ilike("name", "%$safeFull%")
                                    for (tok in significantTokens) {
                                        if (!STOP_WORDS.contains(tok)) {
                                            ilike("name", "%$tok%")
                                        }
                                    }
                                    for (prefix in stemPrefixes) {
                                        ilike("name", "%$prefix%")
                                    }
                                }
                            }
                            limit(10)
                        }
                        .decodeList<ArtistSearchDto>()
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to query artists: ${e.message}")
                    emptyList()
                }
            }

            val playlistsDeferred = async {
                if (userId == null) return@async emptyList()
                try {
                    Supabase.client.from("playlists")
                        .select(
                            columns = Columns.raw("""
                                id,
                                title,
                                description,
                                image_path,
                                user_id
                            """.trimIndent())
                        ) {
                            filter {
                                eq("user_id", userId)
                                or {
                                    ilike("title", "%$safeFull%")
                                    ilike("description", "%$safeFull%")
                                    for (tok in significantTokens) {
                                        ilike("title", "%$tok%")
                                    }
                                }
                            }
                            limit(8)
                        }
                        .decodeList<PlaylistSearchDto>()
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to query playlists: ${e.message}")
                    emptyList()
                }
            }

            val generatedMixesDeferred = async {
                if (userId == null) return@async emptyList()
                try {
                    Supabase.client.from("generated_playlists")
                        .select(
                            columns = Columns.raw("""
                                id,
                                title,
                                description,
                                image_url,
                                user_id,
                                song_ids,
                                type
                            """.trimIndent())
                        ) {
                            filter {
                                eq("user_id", userId)
                                or {
                                    ilike("title", "%$safeFull%")
                                    ilike("description", "%$safeFull%")
                                    for (tok in significantTokens) {
                                        ilike("title", "%$tok%")
                                    }
                                }
                            }
                            limit(8)
                        }
                        .decodeList<GeneratedPlaylistSearchDto>()
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to query generated mixes: ${e.message}")
                    emptyList()
                }
            }

            val rawSongs = songsDeferred.await().toMutableList()
            val rawAlbums = albumsDeferred.await()
            val dbArtists = artistsDeferred.await()
            val rawPlaylists = playlistsDeferred.await()
            val rawMixes = generatedMixesDeferred.await()

            // Merge DB artists and in-memory fuzzy matched artists
            val allArtistCandidates = (dbArtists + fuzzyMatchedArtists).distinctBy { it.id }

            // 🟢 COMPOUND CROSS-ENTITY EXPANSION:
            // If query matched any Artist (e.g. "Taylor Swift" via exact or fuzzy "taykor"), fetch their songs!
            if (allArtistCandidates.isNotEmpty()) {
                try {
                    val artistNames = allArtistCandidates.map { it.name.replace(Regex("[%_\\\\(),]"), "") }
                    val artistSongs = Supabase.client.from("songs")
                        .select(
                            columns = Columns.raw("""
                                id,
                                title,
                                song_path,
                                duration_seconds,
                                album_id,
                                language,
                                lyrics_snippet,
                                albums!inner (
                                    id,
                                    title,
                                    image_path,
                                    genre,
                                    release_type,
                                    artists!inner (
                                        id,
                                        name
                                    )
                                )
                            """.trimIndent())
                        ) {
                            filter {
                                or(referencedTable = "albums.artists") {
                                    for (name in artistNames) {
                                        ilike("name", "%$name%")
                                    }
                                }
                            }
                            limit(35)
                        }
                        .decodeList<SongSearchDto>()

                    val existingIds = rawSongs.map { it.id }.toSet()
                    for (asg in artistSongs) {
                        if (!existingIds.contains(asg.id)) {
                            rawSongs.add(asg)
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Compound artist song fetch failed: ${e.message}")
                }
            }

            // Score and Rank Everything into a single unified list
            val ranked = processAndRankResults(
                query = trimmed,
                normQuery = normQuery,
                tokens = tokens,
                rawSongs = rawSongs,
                rawAlbums = rawAlbums,
                rawArtists = allArtistCandidates,
                rawPlaylists = rawPlaylists,
                rawMixes = rawMixes
            )

            if (ranked.isEmpty() && (!NetworkMonitor.isCurrentlyOnline() || rawSongs.isEmpty() && rawAlbums.isEmpty())) {
                val localResults = performLocalDbSearch(trimmed, normQuery, tokens, significantTokens, stemPrefixes)
                if (localResults.isNotEmpty()) return@coroutineScope localResults
            }
            ranked
        }
    }

    private suspend fun performLocalDbSearch(
        query: String,
        normQuery: String,
        tokens: List<String>,
        significantTokens: List<String>,
        stemPrefixes: List<String>
    ): List<SearchResultItem> = withContext(Dispatchers.IO) {
        val ctx = appContext ?: return@withContext emptyList()
        val db = MuseBuzzDatabase.getInstance(ctx)

        // Give a slight realistic processing time so user gets smooth feedback with debounce
        delay(250)

        // 1. Candidate songs from Room with limits (avoid loading everything into RAM)
        val rawSongsMap = mutableMapOf<String, SongEntity>()
        db.songDao().searchSongs(query).forEach { rawSongsMap[it.id] = it }
        for (tok in significantTokens) {
            db.songDao().searchSongs(tok).forEach { rawSongsMap[it.id] = it }
        }
        for (prefix in stemPrefixes) {
            db.songDao().searchSongsByPrefix(prefix).forEach { rawSongsMap[it.id] = it }
        }

        val candidateSongs = rawSongsMap.values.take(45).map { s ->
            val localAlbum = s.album_id?.let { db.albumDao().getAlbumById(it) }
            val localArtist = localAlbum?.artist_id?.let { db.artistDao().getArtistById(it) }
            SongSearchDto(
                id = s.id,
                title = s.title,
                songPath = s.song_path,
                durationSeconds = s.duration_seconds,
                albumId = s.album_id,
                language = s.language,
                lyricsSnippet = s.lyrics_snippet,
                albums = localAlbum?.let { a ->
                    AlbumWithArtistNestedDto(
                        id = a.id,
                        title = a.title,
                        imagePath = a.image_path,
                        genre = a.genre,
                        releaseType = a.release_type,
                        artists = localArtist?.let { art ->
                            ArtistNestedDto(id = art.id, name = art.name)
                        }
                    )
                }
            )
        }

        // 2. Candidate albums from Room
        val rawAlbumsMap = mutableMapOf<String, AlbumEntity>()
        db.albumDao().searchAlbums(query).forEach { rawAlbumsMap[it.id] = it }
        for (tok in significantTokens) {
            db.albumDao().searchAlbums(tok).forEach { rawAlbumsMap[it.id] = it }
        }
        for (prefix in stemPrefixes) {
            db.albumDao().searchAlbumsByPrefix(prefix).forEach { rawAlbumsMap[it.id] = it }
        }

        val candidateAlbums = rawAlbumsMap.values.take(25).map { a ->
            val localArtist = a.artist_id?.let { db.artistDao().getArtistById(it) }
            AlbumSearchDto(
                id = a.id,
                title = a.title ?: "Album",
                imagePath = a.image_path,
                genre = a.genre,
                releaseType = a.release_type,
                artists = localArtist?.let { art ->
                    ArtistNestedDto(id = art.id, name = art.name)
                }
            )
        }

        // 3. Candidate artists from Room
        val rawArtistsMap = mutableMapOf<String, ArtistEntity>()
        db.artistDao().searchArtists(query).forEach { rawArtistsMap[it.id] = it }
        for (tok in significantTokens) {
            db.artistDao().searchArtists(tok).forEach { rawArtistsMap[it.id] = it }
        }
        for (prefix in stemPrefixes) {
            db.artistDao().searchArtistsByPrefix(prefix).forEach { rawArtistsMap[it.id] = it }
        }

        val candidateArtists = rawArtistsMap.values.take(15).map { art ->
            ArtistSearchDto(
                id = art.id,
                name = art.name ?: "Unknown Artist",
                imagePath = art.image_path
            )
        }

        // 4. Candidate playlists and mixes from Room
        val candidatePlaylists = db.playlistDao().searchPlaylists(query)
            .take(15)
            .map { pl ->
                PlaylistSearchDto(
                    id = pl.id,
                    title = pl.title ?: "Playlist",
                    description = pl.description,
                    imagePath = pl.image_path,
                    userId = pl.user_id
                )
            }

        val candidateMixes = try {
            db.generatedPlaylistDao().getUserMixesList()
                .filter { mix ->
                    val normTitle = normalizeText(mix.title)
                    tokens.any { tok -> normTitle.contains(tok) || isFuzzyMatch(tok, normTitle) }
                }
                .take(10)
                .map { mix ->
                    GeneratedPlaylistSearchDto(
                        id = mix.id,
                        title = mix.title ?: "Mix",
                        description = mix.description,
                        imageUrl = mix.image_url,
                        userId = mix.user_id,
                        type = mix.type
                    )
                }
        } catch (_: Exception) {
            emptyList()
        }

        // Run unified fuzzy scoring & ranking engine
        processAndRankResults(
            query = query,
            normQuery = normQuery,
            tokens = tokens,
            rawSongs = candidateSongs,
            rawAlbums = candidateAlbums,
            rawArtists = candidateArtists,
            rawPlaylists = candidatePlaylists,
            rawMixes = candidateMixes
        )
    }

    // -------------------------------------------------------------
    // UNIFIED SCORING & RANKING ENGINE
    // -------------------------------------------------------------
    private fun processAndRankResults(
        query: String,
        normQuery: String,
        tokens: List<String>,
        rawSongs: List<SongSearchDto>,
        rawAlbums: List<AlbumSearchDto>,
        rawArtists: List<ArtistSearchDto>,
        rawPlaylists: List<PlaylistSearchDto>,
        rawMixes: List<GeneratedPlaylistSearchDto>
    ): List<SearchResultItem> {
        val scoredItems = mutableListOf<SearchResultItem>()

        // 1. Score Songs
        for (dto in rawSongs) {
            val title = dto.title.orEmpty()
            val normTitle = normalizeText(title)
            val artistName = dto.albums?.artists?.name.orEmpty()
            val normArtist = normalizeText(artistName)
            val albumTitle = dto.albums?.title.orEmpty()
            val normAlbum = normalizeText(albumTitle)
            val albumGenre = dto.albums?.genre.orEmpty()
            val normGenre = normalizeText(albumGenre)
            val songLang = dto.language.orEmpty()
            val normLang = normalizeText(songLang)

            var score = 0.0

            // Exact / Prefix match bonuses
            if (normTitle == normQuery) score += 75.0
            else if (normTitle.startsWith(normQuery)) score += 45.0
            else if (normTitle.contains(normQuery)) score += 25.0

            if (normGenre.isNotBlank() && (normGenre == normQuery || normGenre.contains(normQuery))) {
                score += 30.0
            }
            if (normLang.isNotBlank() && (normLang == normQuery || normLang.contains(normQuery))) {
                score += 30.0
            }

            // Cross-field token matching
            var matchedTitleTokens = 0
            var matchedArtistTokens = 0
            var matchedAlbumTokens = 0

            for (tok in tokens) {
                if (normTitle.contains(tok)) {
                    score += 20.0
                    matchedTitleTokens++
                } else if (isFuzzyMatch(tok, normTitle)) {
                    score += 15.0
                    matchedTitleTokens++
                }

                if (normArtist.contains(tok)) {
                    score += 20.0
                    matchedArtistTokens++
                } else if (isFuzzyMatch(tok, normArtist)) {
                    score += 16.0
                    matchedArtistTokens++
                }

                if (normAlbum.contains(tok)) {
                    score += 10.0
                    matchedAlbumTokens++
                } else if (isFuzzyMatch(tok, normAlbum)) {
                    score += 8.0
                    matchedAlbumTokens++
                }

                if (normGenre.contains(tok)) {
                    score += 15.0
                }
                if (normLang.contains(tok)) {
                    score += 15.0
                }
            }

            // Compound synergy bonus: if search matches both song title and artist/album (e.g. "KK Pal", "Pal KK")
            if (matchedTitleTokens > 0 && matchedArtistTokens > 0) {
                score += 40.0
            } else if (matchedTitleTokens > 0 && matchedAlbumTokens > 0) {
                score += 25.0
            }

            // Lyrics match check
            val lyricsCheck = matchLyricsSnippet(dto.lyricsSnippet, query)
            if (lyricsCheck.matched) {
                score += lyricsCheck.score
            }

            if (score > 5.0) {
                val fullImageUrl = LocalStorageManager.resolveImageUri(
                    ImageBucket.ALBUMS,
                    dto.albums?.imagePath
                )

                val songModel = Song(
                    id = dto.id,
                    title = dto.title,
                    durationSeconds = dto.durationSeconds,
                    albumId = dto.albumId,
                    songPath = dto.songPath,
                    language = dto.language,
                    lyricsSnippet = dto.lyricsSnippet
                )

                val displaySubtitle = if (artistName.isNotBlank() && albumTitle.isNotBlank()) {
                    "Song • $artistName • $albumTitle"
                } else if (artistName.isNotBlank()) {
                    "Song • $artistName"
                } else {
                    "Song"
                }

                scoredItems.add(
                    SearchResultItem.SongItem(
                        id = dto.id,
                        score = score,
                        title = title,
                        subtitle = displaySubtitle,
                        imagePath = dto.albums?.imagePath,
                        imageUrl = fullImageUrl,
                        song = songModel,
                        albumId = dto.albums?.id ?: dto.albumId,
                        albumTitle = albumTitle.takeIf { it.isNotBlank() },
                        artistId = dto.albums?.artists?.id,
                        artistName = artistName.takeIf { it.isNotBlank() },
                        matchedLyricsSnippet = lyricsCheck.matchedSnippet
                    )
                )
            }
        }

        // 2. Score Albums
        for (alb in rawAlbums) {
            val title = alb.title
            val normTitle = normalizeText(title)
            val artistName = alb.artists?.name.orEmpty()
            val normArtist = normalizeText(artistName)
            val genre = alb.genre.orEmpty()
            val normGenre = normalizeText(genre)

            var score = 0.0
            if (normTitle == normQuery) score += 70.0
            else if (normTitle.startsWith(normQuery)) score += 40.0
            else if (normTitle.contains(normQuery)) score += 20.0

            if (normGenre.isNotBlank() && (normGenre == normQuery || normGenre.contains(normQuery))) {
                score += 35.0
            }

            var matchedTitle = 0
            var matchedArtist = 0
            for (tok in tokens) {
                if (normTitle.contains(tok)) {
                    score += 20.0
                    matchedTitle++
                } else if (isFuzzyMatch(tok, normTitle)) {
                    score += 15.0
                    matchedTitle++
                }

                if (normArtist.contains(tok)) {
                    score += 18.0
                    matchedArtist++
                } else if (isFuzzyMatch(tok, normArtist)) {
                    score += 14.0
                    matchedArtist++
                }

                if (normGenre.contains(tok)) {
                    score += 18.0
                }
            }

            if (matchedTitle > 0 && matchedArtist > 0) {
                score += 35.0
            }

            if (score > 5.0) {
                val fullImageUrl = LocalStorageManager.resolveImageUri(
                    ImageBucket.ALBUMS,
                    alb.imagePath
                )

                val albumModel = Album(
                    id = alb.id,
                    title = alb.title,
                    imagePath = alb.imagePath,
                    artistId = alb.artists?.id,
                    genre = alb.genre,
                    releaseType = alb.releaseType
                )

                val displaySubtitle = if (artistName.isNotBlank()) "Album • $artistName" else "Album"

                scoredItems.add(
                    SearchResultItem.AlbumItem(
                        id = alb.id,
                        score = score,
                        title = title,
                        subtitle = displaySubtitle,
                        imagePath = alb.imagePath,
                        imageUrl = fullImageUrl,
                        album = albumModel,
                        artistId = alb.artists?.id,
                        artistName = artistName.takeIf { it.isNotBlank() }
                    )
                )
            }
        }

        // 3. Score Artists
        for (art in rawArtists) {
            val name = art.name
            val normName = normalizeText(name)

            var score = 0.0
            if (normName == normQuery) score += 85.0
            else if (normName.startsWith(normQuery)) score += 55.0
            else if (normName.contains(normQuery)) score += 30.0

            for (tok in tokens) {
                if (normName.contains(tok)) {
                    score += 25.0
                } else if (isFuzzyMatch(tok, normName)) {
                    // Generous typo match bonus for artist (e.g. "taykor" -> "Taylor Swift")
                    score += 45.0
                }
            }

            if (score > 5.0) {
                val fullImageUrl = LocalStorageManager.resolveImageUri(
                    ImageBucket.ARTISTS,
                    art.imagePath
                )

                val artistModel = Artist(
                    id = art.id,
                    name = art.name,
                    imagePath = art.imagePath
                )

                scoredItems.add(
                    SearchResultItem.ArtistItem(
                        id = art.id,
                        score = score,
                        title = name,
                        subtitle = "Artist",
                        imagePath = art.imagePath,
                        imageUrl = fullImageUrl,
                        artist = artistModel
                    )
                )
            }
        }

        // 4. Score Playlists
        for (pl in rawPlaylists) {
            val title = pl.title
            val normTitle = normalizeText(title)

            var score = 0.0
            if (normTitle == normQuery) score += 95.0
            else if (normTitle.startsWith(normQuery)) score += 60.0
            else if (normTitle.contains(normQuery)) score += 30.0

            for (tok in tokens) {
                if (normTitle.contains(tok)) score += 25.0
                else if (isFuzzyMatch(tok, normTitle)) score += 15.0
            }

            if (score > 5.0) {
                val fullImageUrl = LocalStorageManager.resolveImageUri(
                    ImageBucket.PLAYLISTS,
                    pl.imagePath
                )

                val playlistModel = Playlist(
                    id = pl.id,
                    title = pl.title,
                    imagePath = pl.imagePath,
                    userId = pl.userId,
                    description = pl.description,
                    type = "playlist"
                )

                scoredItems.add(
                    SearchResultItem.PlaylistItem(
                        id = pl.id,
                        score = score,
                        title = title,
                        subtitle = "Playlist",
                        imagePath = pl.imagePath,
                        imageUrl = fullImageUrl,
                        playlist = playlistModel,
                        isGeneratedMix = false
                    )
                )
            }
        }

        // 5. Score Generated Mixes
        for (mix in rawMixes) {
            val title = mix.title
            val normTitle = normalizeText(title)

            var score = 0.0
            if (normTitle == normQuery) score += 95.0
            else if (normTitle.startsWith(normQuery)) score += 60.0
            else if (normTitle.contains(normQuery)) score += 30.0

            for (tok in tokens) {
                if (normTitle.contains(tok)) score += 25.0
                else if (isFuzzyMatch(tok, normTitle)) score += 15.0
            }

            if (score > 5.0) {
                val fullImageUrl = LocalStorageManager.resolveImageUri(
                    ImageBucket.ALBUMS,
                    mix.imageUrl
                )

                val playlistModel = Playlist(
                    id = mix.id,
                    title = mix.title,
                    imagePath = mix.imageUrl,
                    userId = mix.userId,
                    description = mix.description,
                    type = "mix"
                )

                scoredItems.add(
                    SearchResultItem.PlaylistItem(
                        id = mix.id,
                        score = score,
                        title = title,
                        subtitle = "Generated Mix",
                        imagePath = mix.imageUrl,
                        imageUrl = fullImageUrl,
                        playlist = playlistModel,
                        isGeneratedMix = true
                    )
                )
            }
        }

        // Sort descending by relevance score (Best match naturally at index 0)
        scoredItems.sortByDescending { it.score }
        return scoredItems
    }

    // -------------------------------------------------------------
    // SEARCH HISTORY PERSISTENCE (Supabase + StateFlow)
    // -------------------------------------------------------------
    suspend fun fetchSearchHistory(): List<SearchHistoryRow> = withContext(Dispatchers.IO) {
        val user = Supabase.client.auth.currentUserOrNull() ?: run {
            _searchHistory.value = emptyList()
            return@withContext emptyList()
        }
        try {
            val rows = Supabase.client.from("search_history")
                .select {
                    filter {
                        eq("user_id", user.id)
                    }
                    order("updated_at", Order.DESCENDING)
                    limit(25)
                }
                .decodeList<SearchHistoryRow>()

            _searchHistory.value = rows
            rows
        } catch (e: Exception) {
            Log.w(TAG, "Failed to fetch search history: ${e.message}")
            _searchHistory.value
        }
    }

    suspend fun addToHistory(
        itemId: String,
        itemType: String,
        title: String,
        subtitle: String?,
        imagePath: String?
    ) = withContext(Dispatchers.IO) {
        val user = Supabase.client.auth.currentUserOrNull() ?: return@withContext
        val now = Instant.now().toString()

        val newRow = SearchHistoryRow(
            userId = user.id,
            itemId = itemId,
            itemType = itemType,
            title = title,
            subtitle = subtitle,
            imagePath = imagePath,
            updatedAt = now
        )

        // Optimistically update StateFlow
        val current = _searchHistory.value.toMutableList()
        current.removeAll { it.itemId == itemId }
        current.add(0, newRow)
        _searchHistory.value = current.take(25)

        try {
            Supabase.client.from("search_history").upsert(newRow) {
                onConflict = "user_id,item_id"
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to upsert search history: ${e.message}", e)
        }
    }

    suspend fun removeFromHistory(historyId: String?, itemId: String) = withContext(Dispatchers.IO) {
        val user = Supabase.client.auth.currentUserOrNull() ?: return@withContext

        // Optimistically update
        val current = _searchHistory.value.toMutableList()
        current.removeAll { (historyId != null && it.id == historyId) || it.itemId == itemId }
        _searchHistory.value = current

        try {
            Supabase.client.from("search_history").delete {
                filter {
                    eq("user_id", user.id)
                    if (!historyId.isNullOrBlank()) {
                        eq("id", historyId)
                    } else {
                        eq("item_id", itemId)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to delete item from search history: ${e.message}", e)
        }
    }

    suspend fun clearAllHistory() = withContext(Dispatchers.IO) {
        val user = Supabase.client.auth.currentUserOrNull() ?: return@withContext
        _searchHistory.value = emptyList()

        try {
            Supabase.client.from("search_history").delete {
                filter {
                    eq("user_id", user.id)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to clear search history: ${e.message}", e)
        }
    }
}
