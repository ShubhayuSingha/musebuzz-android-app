package com.musebuzz.app.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.musebuzz.app.data.SearchManager
import com.musebuzz.app.data.Supabase
import com.musebuzz.app.data.models.*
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

data class SearchUiState(
    val query: String = "",
    val isLoading: Boolean = false,
    val searchHistory: List<SearchHistoryRow> = emptyList(),
    val visibleResults: List<SearchResultItem> = emptyList(),
    val totalResultCount: Int = 0,
    val hasMore: Boolean = false,
    val error: String? = null
)

class SearchViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(SearchUiState())
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    private var allRankedResults: List<SearchResultItem> = emptyList()
    private var searchJob: Job? = null
    private val PAGE_SIZE = 15

    init {
        // Preload artist catalog for instant typo tolerance
        viewModelScope.launch {
            SearchManager.preloadArtists()
        }
        // Collect real-time search history from SearchManager
        viewModelScope.launch {
            SearchManager.searchHistory.collect { history ->
                _uiState.value = _uiState.value.copy(searchHistory = history)
            }
        }
        loadSearchHistory()
    }

    fun loadSearchHistory() {
        viewModelScope.launch {
            SearchManager.fetchSearchHistory()
        }
    }

    fun onQueryChange(newQuery: String) {
        _uiState.value = _uiState.value.copy(query = newQuery)

        searchJob?.cancel()

        if (newQuery.isBlank()) {
            allRankedResults = emptyList()
            _uiState.value = _uiState.value.copy(
                isLoading = false,
                visibleResults = emptyList(),
                totalResultCount = 0,
                hasMore = false,
                error = null
            )
            return
        }

        searchJob = viewModelScope.launch {
            // 350ms Debounce to prevent flooding Supabase on every keystroke
            delay(350)
            _uiState.value = _uiState.value.copy(isLoading = true, error = null)

            try {
                val results = SearchManager.performSearch(newQuery)
                allRankedResults = results
                val firstPage = results.take(PAGE_SIZE)

                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    visibleResults = firstPage,
                    totalResultCount = results.size,
                    hasMore = results.size > firstPage.size
                )
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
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

    fun removeFromHistory(historyId: String?, itemId: String) {
        viewModelScope.launch {
            SearchManager.removeFromHistory(historyId, itemId)
        }
    }

    fun clearAllHistory() {
        viewModelScope.launch {
            SearchManager.clearAllHistory()
        }
    }

    fun onItemClick(
        item: SearchResultItem,
        context: Context,
        onNavigate: (String) -> Unit
    ) {
        // 1. Add / bump into search history
        viewModelScope.launch {
            SearchManager.addToHistory(
                itemId = item.id,
                itemType = item.type.name.lowercase(),
                title = item.title,
                subtitle = item.subtitle,
                imagePath = item.imagePath
            )
        }

        // 2. Perform direct action
        when (item) {
            is SearchResultItem.SongItem -> {
                val allSongsInResults = allRankedResults.filterIsInstance<SearchResultItem.SongItem>()
                val allAudioTracks = allSongsInResults.map { s ->
                    AudioTrack(
                        song = s.song,
                        artistName = s.artistName ?: "Unknown Artist",
                        imageUrl = s.imageUrl,
                        artistId = s.artistId,
                        albumTitle = s.albumTitle
                    )
                }
                val clickedIndex = allAudioTracks.indexOfFirst { it.song.id == item.id }.coerceAtLeast(0)

                AudioPlayerManager.playQueue(
                    tracks = if (allAudioTracks.isNotEmpty()) allAudioTracks else listOf(
                        AudioTrack(
                            song = item.song,
                            artistName = item.artistName ?: "Unknown Artist",
                            imageUrl = item.imageUrl,
                            artistId = item.artistId,
                            albumTitle = item.albumTitle
                        )
                    ),
                    startIndex = clickedIndex,
                    context = context,
                    contextTitle = "Search"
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
                // Fetch song track and play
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
}
