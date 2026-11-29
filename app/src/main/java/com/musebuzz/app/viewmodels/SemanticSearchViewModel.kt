package com.musebuzz.app.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.musebuzz.app.data.GeminiEmbeddingClient
import com.musebuzz.app.data.SearchManager
import com.musebuzz.app.data.SemanticSearchManager
import com.musebuzz.app.data.Supabase
import com.musebuzz.app.data.models.SearchHistoryRow
import com.musebuzz.app.data.models.SearchResultItem
import com.musebuzz.app.data.models.Song
import com.musebuzz.app.data.models.SongSearchDto
import com.musebuzz.app.player.AudioPlayerManager
import com.musebuzz.app.player.AudioTrack
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.storage.storage
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class SemanticSearchUiState(
    val query: String = "",
    val isLoading: Boolean = false,
    val isSemanticMatch: Boolean = false,
    val searchHistory: List<SearchHistoryRow> = emptyList(),
    val visibleResults: List<SearchResultItem> = emptyList(),
    val totalResultCount: Int = 0,
    val hasMore: Boolean = false,
    val error: String? = null,
    val hasApiKey: Boolean = true
)

class SemanticSearchViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(SemanticSearchUiState())
    val uiState: StateFlow<SemanticSearchUiState> = _uiState.asStateFlow()

    private var allRankedResults: List<SearchResultItem> = emptyList()
    private var searchJob: Job? = null
    private val PAGE_SIZE = 15

    val presetVibes = listOf(
        "Late Night Drive",
        "Acoustic Heartbreak",
        "Energetic Workout Rock",
        "Rainy Day Lofi",
        "Bollywood Romantic Melodies",
        "Upbeat Pop Party"
    )

    init {
        _uiState.value = _uiState.value.copy(hasApiKey = GeminiEmbeddingClient.hasApiKey())

        viewModelScope.launch {
            SearchManager.preloadArtists()
        }
        viewModelScope.launch {
            SearchManager.searchHistory.collect { history ->
                _uiState.value = _uiState.value.copy(searchHistory = history)
            }
        }
        loadSearchHistory()
    }

    fun updateApiKey(context: Context, newKey: String) {
        GeminiEmbeddingClient.saveApiKey(context, newKey)
        _uiState.value = _uiState.value.copy(hasApiKey = GeminiEmbeddingClient.hasApiKey())
        if (_uiState.value.query.isNotBlank()) {
            onQueryChange(_uiState.value.query)
        }
    }

    fun loadSearchHistory() {
        viewModelScope.launch {
            SearchManager.fetchSearchHistory()
        }
    }

    fun onVibeSelected(vibe: String) {
        onQueryChange(vibe)
    }

    fun onQueryChange(newQuery: String) {
        _uiState.value = _uiState.value.copy(query = newQuery)

        searchJob?.cancel()

        if (newQuery.isBlank()) {
            allRankedResults = emptyList()
            _uiState.value = _uiState.value.copy(
                isLoading = false,
                isSemanticMatch = false,
                visibleResults = emptyList(),
                totalResultCount = 0,
                hasMore = false,
                error = null
            )
            return
        }

        searchJob = viewModelScope.launch {
            delay(350)
            _uiState.value = _uiState.value.copy(isLoading = true, error = null)

            try {
                val (results, isSemantic) = SemanticSearchManager.performSemanticSearch(newQuery)
                allRankedResults = results
                val firstPage = results.take(PAGE_SIZE)

                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    isSemanticMatch = isSemantic,
                    visibleResults = firstPage,
                    totalResultCount = results.size,
                    hasMore = results.size > firstPage.size
                )
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    isSemanticMatch = false,
                    error = e.message ?: "Failed to perform search"
                )
            }
        }
    }

    fun clearQuery() {
        searchJob?.cancel()
        allRankedResults = emptyList()
        _uiState.value = _uiState.value.copy(
            query = "",
            isLoading = false,
            isSemanticMatch = false,
            visibleResults = emptyList(),
            totalResultCount = 0,
            hasMore = false,
            error = null
        )
    }

    fun loadMoreResults() {
        val currentSize = _uiState.value.visibleResults.size
        if (currentSize >= allRankedResults.size || _uiState.value.isLoading) return

        val nextBatch = allRankedResults.take(currentSize + PAGE_SIZE)
        _uiState.value = _uiState.value.copy(
            visibleResults = nextBatch,
            hasMore = nextBatch.size < allRankedResults.size
        )
    }

    fun onResultClicked(item: SearchResultItem, context: Context, onNavigate: (String) -> Unit) {
        viewModelScope.launch {
            SearchManager.addToHistory(
                itemId = item.id,
                itemType = item.type.name.lowercase(),
                title = item.title,
                subtitle = item.subtitle,
                imagePath = item.imagePath
            )
        }

        when (item) {
            is SearchResultItem.SongItem -> {
                val song = item.song
                val songResults = allRankedResults.filterIsInstance<SearchResultItem.SongItem>()
                val audioTracks = songResults.map { sItem ->
                    AudioTrack(
                        song = sItem.song,
                        artistName = sItem.artistName,
                        imageUrl = sItem.imageUrl,
                        artistId = sItem.artistId,
                        albumTitle = sItem.albumTitle
                    )
                }
                val clickedIndex = songResults.indexOfFirst { it.id == song.id }.coerceAtLeast(0)

                AudioPlayerManager.playQueue(
                    tracks = if (audioTracks.isNotEmpty()) audioTracks else listOf(
                        AudioTrack(
                            song = song,
                            artistName = item.artistName,
                            imageUrl = item.imageUrl,
                            artistId = item.artistId,
                            albumTitle = item.albumTitle
                        )
                    ),
                    startIndex = clickedIndex,
                    context = context,
                    contextTitle = "Semantic Search: ${_uiState.value.query}",
                    contextId = "semantic_search",
                    contextType = "search"
                )
            }
            is SearchResultItem.AlbumItem -> {
                onNavigate("album/${item.id}")
            }
            is SearchResultItem.ArtistItem -> {
                onNavigate("artist/${item.id}")
            }
            is SearchResultItem.PlaylistItem -> {
                if (item.isGeneratedMix) {
                    onNavigate("mix/${item.id}")
                } else {
                    onNavigate("playlist/${item.id}")
                }
            }
        }
    }

    fun onHistoryItemClick(
        historyItem: SearchHistoryRow,
        context: Context,
        onNavigate: (String) -> Unit
    ) {
        // Bump item to top of history
        viewModelScope.launch {
            SearchManager.addToHistory(
                itemId = historyItem.itemId,
                itemType = historyItem.itemType,
                title = historyItem.title,
                subtitle = historyItem.subtitle,
                imagePath = historyItem.imagePath
            )
        }

        when (historyItem.itemType.lowercase()) {
            "song" -> {
                viewModelScope.launch {
                    try {
                        val songData = Supabase.client.from("songs")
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
                                        artists (
                                            id,
                                            name
                                        )
                                    )
                                """.trimIndent())
                            ) {
                                filter {
                                    eq("id", historyItem.itemId)
                                }
                            }
                            .decodeSingleOrNull<SongSearchDto>()

                        if (songData != null) {
                            val fullImageUrl = songData.albums?.imagePath?.takeIf { it.isNotBlank() }?.let { path ->
                                if (path.startsWith("http")) path
                                else Supabase.client.storage.from("images").publicUrl(path)
                            }
                            val track = AudioTrack(
                                song = Song(
                                    id = songData.id,
                                    title = songData.title,
                                    durationSeconds = songData.durationSeconds,
                                    albumId = songData.albumId,
                                    songPath = songData.songPath,
                                    language = songData.language,
                                    lyricsSnippet = songData.lyricsSnippet
                                ),
                                artistName = songData.albums?.artists?.name ?: "Unknown Artist",
                                imageUrl = fullImageUrl,
                                artistId = songData.albums?.artists?.id,
                                albumTitle = songData.albums?.title
                            )
                            AudioPlayerManager.playQueue(
                                tracks = listOf(track),
                                startIndex = 0,
                                context = context,
                                contextTitle = "Search"
                            )
                        }
                    } catch (_: Exception) {}
                }
            }
            "album" -> onNavigate("album/${historyItem.itemId}")
            "artist" -> onNavigate("artist/${historyItem.itemId}")
            "mix" -> onNavigate("mix/${historyItem.itemId}")
            "playlist" -> onNavigate("playlist/${historyItem.itemId}")
        }
    }

    fun removeHistoryItem(row: SearchHistoryRow) {
        viewModelScope.launch {
            SearchManager.removeFromHistory(row.id, row.itemId)
        }
    }

    fun clearAllHistory() {
        viewModelScope.launch {
            SearchManager.clearAllHistory()
        }
    }
}
