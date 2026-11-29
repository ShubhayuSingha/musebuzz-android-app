package com.musebuzz.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import coil.decode.SvgDecoder
import coil.request.ImageRequest
import com.musebuzz.app.data.local.DownloadManager
import com.musebuzz.app.data.local.DownloadStatus
import com.musebuzz.app.data.models.SearchHistoryRow
import com.musebuzz.app.data.models.SearchResultItem
import com.musebuzz.app.data.models.SearchResultType
import com.musebuzz.app.ui.components.*
import com.musebuzz.app.viewmodels.SemanticSearchViewModel
import io.github.jan.supabase.storage.storage

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SemanticSearchScreen(
    viewModel: SemanticSearchViewModel = viewModel(),
    onNavigate: (String) -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()
    val downloadedSongIds by DownloadManager.downloadedSongIds.collectAsState()
    val downloadStates by DownloadManager.downloadStates.collectAsState()
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    // Action sheet state for 3-dot click on song items
    var selectedSongForAction by remember { mutableStateOf<SearchResultItem.SongItem?>(null) }
    var showApiKeyDialog by remember { mutableStateOf(false) }
    var apiKeyInput by remember { mutableStateOf("") }

    val listState = rememberLazyListState()

    // Dismiss keyboard on scroll
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) {
            focusManager.clearFocus()
            keyboardController?.hide()
        }
    }

    // Lazy Loading / Infinite Scroll observer
    LaunchedEffect(listState, uiState.visibleResults) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index }
            .collect { lastVisibleIndex ->
                if (lastVisibleIndex != null &&
                    lastVisibleIndex >= uiState.visibleResults.size - 4 &&
                    uiState.hasMore &&
                    !uiState.isLoading
                ) {
                    viewModel.loadMoreResults()
                }
            }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
    ) {
        // --- SEARCH HEADER BAR ---
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            OutlinedTextField(
                value = uiState.query,
                onValueChange = { viewModel.onQueryChange(it) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
                placeholder = {
                    Text(
                        text = "Songs, albums, artists, or lyrics...",
                        color = Color.Gray,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                leadingIcon = {
                    SleekSearchIcon(
                        tint = if (uiState.query.isNotBlank()) MaterialTheme.colorScheme.primary else Color.Gray,
                        size = 20.dp
                    )
                },
                trailingIcon = {
                    if (uiState.query.isNotBlank()) {
                        IconButton(onClick = { viewModel.clearQuery() }) {
                            SleekCloseIcon(
                                tint = Color.LightGray,
                                size = 18.dp
                            )
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(27.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = Color(0xFF27272A),
                    unfocusedContainerColor = Color(0xFF1F1F23),
                    disabledContainerColor = Color(0xFF1F1F23),
                    focusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f),
                    unfocusedBorderColor = Color(0xFF3F3F46).copy(alpha = 0.5f),
                    cursorColor = MaterialTheme.colorScheme.primary,
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() })
            )
        }

        // Loading indicator bar
        if (uiState.isLoading) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
                color = MaterialTheme.colorScheme.primary,
                trackColor = Color.Transparent
            )
        } else {
            Spacer(modifier = Modifier.height(2.dp))
        }

        // --- CONTENT AREA ---
        if (uiState.query.isBlank()) {
            // STATE A: RECENT SEARCH HISTORY (OR EMPTY WELCOME)
            if (uiState.searchHistory.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Recent searches",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = Color.White
                    )

                    Text(
                        text = "Clear all",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = Color(0xFFC084FC),
                        modifier = Modifier
                            .clickable { viewModel.clearAllHistory() }
                            .padding(4.dp)
                    )
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp),
                    contentPadding = PaddingValues(bottom = 120.dp)
                ) {
                    items(
                        items = uiState.searchHistory,
                        key = { "${it.userId}_${it.itemId}_${it.itemType}" }
                    ) { historyItem ->
                        SemanticHistoryRowItem(
                            item = historyItem,
                            onClick = {
                                focusManager.clearFocus()
                                keyboardController?.hide()
                                viewModel.onHistoryItemClick(historyItem, context, onNavigate)
                            },
                            onRemove = {
                                viewModel.removeHistoryItem(historyItem)
                            }
                        )
                    }
                }
            } else {
                // Empty search state (welcome prompt)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(88.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF27272A)),
                            contentAlignment = Alignment.Center
                        ) {
                            SleekSearchIcon(
                                tint = MaterialTheme.colorScheme.primary,
                                size = 40.dp
                            )
                        }

                        Spacer(modifier = Modifier.height(20.dp))

                        Text(
                            text = "Search",
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                            color = Color.White
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        Text(
                            text = "Search for artists, songs, albums, playlists, and more.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.Gray,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        } else {
            // STATE B: UNIFIED SEARCH RESULTS
            if (uiState.isLoading && uiState.visibleResults.isEmpty()) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp),
                    contentPadding = PaddingValues(top = 8.dp, bottom = 120.dp)
                ) {
                    items(6) {
                        TrackSkeletonItem(showThumbnail = true)
                    }
                }
            } else if (!uiState.isLoading && uiState.visibleResults.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = "No results found for \"${uiState.query}\"",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = Color.White,
                            textAlign = TextAlign.Center
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        Text(
                            text = "Try searching for a different vibe, mood, genre, or specific song title.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.Gray,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp),
                    contentPadding = PaddingValues(top = 8.dp, bottom = 120.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(
                        items = uiState.visibleResults,
                        key = { "${it.type}_${it.id}" }
                    ) { resultItem ->
                        val isDownloaded = (resultItem is SearchResultItem.SongItem && (downloadedSongIds.contains(resultItem.song.id) || DownloadManager.isSongDownloaded(resultItem.song.id)))
                        val songDlStatus = if (resultItem is SearchResultItem.SongItem) downloadStates[resultItem.song.id] ?: DownloadStatus.Idle else DownloadStatus.Idle

                        SemanticResultRowItem(
                            item = resultItem,
                            isDownloaded = isDownloaded,
                            downloadStatus = songDlStatus,
                            onClick = {
                                focusManager.clearFocus()
                                keyboardController?.hide()
                                viewModel.onResultClicked(resultItem, context, onNavigate)
                            },
                            onActionClick = {
                                if (resultItem is SearchResultItem.SongItem) {
                                    selectedSongForAction = resultItem
                                }
                            }
                        )
                    }

                    if (uiState.hasMore) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 16.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(24.dp),
                                    color = MaterialTheme.colorScheme.primary,
                                    strokeWidth = 2.dp
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // --- GEMINI API KEY CONFIGURATION MODAL DIALOG ---
    if (showApiKeyDialog) {
        AlertDialog(
            onDismissRequest = { showApiKeyDialog = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SleekSparkleIcon(tint = Color(0xFFC084FC), size = 20.dp)
                    Text("Gemini API Key", color = Color.White, fontWeight = FontWeight.Bold)
                }
            },
            text = {
                Column {
                    Text(
                        text = "Enter your Google Gemini API key to generate 768-dimensional embeddings for semantic vibe matching.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.LightGray
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    OutlinedTextField(
                        value = apiKeyInput,
                        onValueChange = { apiKeyInput = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("AIzaSy...", color = Color.Gray, fontSize = 14.sp) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = Color(0xFFA855F7),
                            unfocusedBorderColor = Color(0xFF3F3F46)
                        )
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (apiKeyInput.isNotBlank()) {
                            viewModel.updateApiKey(context, apiKeyInput.trim())
                        }
                        showApiKeyDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF9333EA))
                ) {
                    Text("Save", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { showApiKeyDialog = false }) {
                    Text("Cancel", color = Color.Gray)
                }
            },
            containerColor = Color(0xFF18181B)
        )
    }

    // --- SONG ACTION BOTTOM SHEET ---
    selectedSongForAction?.let { songItem ->
        SongActionSheet(
            song = songItem.song,
            albumTitle = songItem.albumTitle,
            artistName = songItem.artistName,
            imageUrl = songItem.imageUrl,
            artistId = songItem.artistId,
            albumId = songItem.albumId,
            onDismiss = { selectedSongForAction = null },
            onNavigateToArtist = { artistId ->
                selectedSongForAction = null
                onNavigate("artist/$artistId")
            },
            onNavigateToAlbum = { albumId ->
                selectedSongForAction = null
                onNavigate("album/$albumId")
            }
        )
    }
}

fun getFallbackAssetForType(type: SearchResultType): String {
    return when (type) {
        SearchResultType.ARTIST -> "file:///android_asset/artist_placeholder.svg"
        SearchResultType.ALBUM -> "file:///android_asset/album_placeholder.svg"
        SearchResultType.PLAYLIST -> "file:///android_asset/playlist_placeholder.svg"
        SearchResultType.MIX -> "file:///android_asset/mix_placeholder.svg"
        SearchResultType.SONG -> "file:///android_asset/album_placeholder.svg"
    }
}

fun getFallbackAssetForHistory(itemType: String): String {
    return when (itemType.lowercase()) {
        "artist" -> "file:///android_asset/artist_placeholder.svg"
        "album" -> "file:///android_asset/album_placeholder.svg"
        "playlist" -> "file:///android_asset/playlist_placeholder.svg"
        "mix" -> "file:///android_asset/mix_placeholder.svg"
        "liked" -> "file:///android_asset/liked_placeholder.svg"
        else -> "file:///android_asset/album_placeholder.svg"
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun SemanticResultRowItem(
    item: SearchResultItem,
    isDownloaded: Boolean = false,
    downloadStatus: DownloadStatus = DownloadStatus.Idle,
    onClick: () -> Unit,
    onActionClick: () -> Unit
) {
    val isArtist = item.type == SearchResultType.ARTIST
    val fallback = getFallbackAssetForType(item.type)
    val imageSource = if (!item.imageUrl.isNullOrBlank()) item.imageUrl else fallback

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onActionClick
            )
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AsyncImage(
            model = ImageRequest.Builder(LocalContext.current)
                .data(imageSource)
                .decoderFactory(SvgDecoder.Factory())
                .crossfade(true)
                .build(),
            contentDescription = item.title,
            modifier = Modifier
                .size(52.dp)
                .clip(if (isArtist) CircleShape else RoundedCornerShape(8.dp))
                .background(Color(0xFF27272A)),
            contentScale = ContentScale.Crop
        )

        Spacer(modifier = Modifier.width(14.dp))

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 6.dp)
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(2.dp))

            Text(
                text = item.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (item is SearchResultItem.SongItem) {
            Box(
                modifier = Modifier.width(22.dp),
                contentAlignment = Alignment.Center
            ) {
                SongDownloadIndicator(
                    status = downloadStatus,
                    isDownloaded = isDownloaded,
                    size = 14.dp
                )
            }
        }
    }
}

@Composable
private fun SemanticHistoryRowItem(
    item: SearchHistoryRow,
    onClick: () -> Unit,
    onRemove: () -> Unit
) {
    val isArtist = item.itemType.equals("artist", ignoreCase = true)
    val fallback = getFallbackAssetForHistory(item.itemType)
    val imageSource = if (!item.imagePath.isNullOrBlank()) {
        if (item.imagePath.startsWith("http")) item.imagePath
        else {
            val bucket = when (item.itemType.lowercase()) {
                "artist" -> "artist_images"
                "playlist" -> "playlist_images"
                else -> "images"
            }
            com.musebuzz.app.data.Supabase.client.storage.from(bucket).publicUrl(item.imagePath)
        }
    } else fallback

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AsyncImage(
            model = ImageRequest.Builder(LocalContext.current)
                .data(imageSource)
                .decoderFactory(SvgDecoder.Factory())
                .crossfade(true)
                .build(),
            contentDescription = item.title,
            modifier = Modifier
                .size(48.dp)
                .clip(if (isArtist) CircleShape else RoundedCornerShape(8.dp))
                .background(Color(0xFF27272A)),
            contentScale = ContentScale.Crop
        )

        Spacer(modifier = Modifier.width(14.dp))

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 6.dp)
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            if (!item.subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = item.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.Gray,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        IconButton(
            onClick = onRemove,
            modifier = Modifier.size(32.dp)
        ) {
            SleekCloseIcon(
                tint = Color.Gray,
                size = 14.dp
            )
        }
    }
}
