package com.musebuzz.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import coil.decode.SvgDecoder
import coil.request.ImageRequest
import com.musebuzz.app.data.local.DownloadManager
import com.musebuzz.app.data.models.SearchResultItem
import com.musebuzz.app.data.models.SearchHistoryRow
import com.musebuzz.app.data.local.DownloadStatus
import com.musebuzz.app.ui.components.SleekCloseIcon
import com.musebuzz.app.ui.components.SleekDownloadedIcon
import com.musebuzz.app.ui.components.SongDownloadIndicator
import com.musebuzz.app.ui.components.SleekMicIcon
import com.musebuzz.app.ui.components.SleekMoreVertIcon
import com.musebuzz.app.ui.components.SleekSearchIcon
import com.musebuzz.app.ui.components.SongActionSheet
import com.musebuzz.app.viewmodels.SearchViewModel
import io.github.jan.supabase.storage.storage

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    viewModel: SearchViewModel = viewModel(),
    onNavigate: (String) -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()
    val downloadedSongIds by DownloadManager.downloadedSongIds.collectAsState()
    val downloadStates by DownloadManager.downloadStates.collectAsState()
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current

    val fallbackAsset = "file:///android_asset/album_placeholder.svg"

    // Action sheet state for 3-dot click on song items
    var selectedSongForAction by remember { mutableStateOf<SearchResultItem.SongItem?>(null) }

    val listState = rememberLazyListState()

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
                        text = "Clear recent searches",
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
                        HistoryRowItem(
                            item = historyItem,
                            fallbackAsset = fallbackAsset,
                            onClick = {
                                viewModel.onHistoryItemClick(historyItem, context, onNavigate)
                            },
                            onRemove = {
                                viewModel.removeFromHistory(historyItem.id, historyItem.itemId)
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
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            lineHeight = 20.sp
                        )
                    }
                }
            }
        } else {
            // STATE B: UNIFIED SEARCH RESULTS
            if (!uiState.isLoading && uiState.visibleResults.isEmpty()) {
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
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        Text(
                            text = "Please check for spelling mistakes, or try searching with artist names, song titles, or lyric lines.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.Gray,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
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
                        SearchResultRowItem(
                            item = resultItem,
                            isDownloaded = isDownloaded,
                            downloadStatus = songDlStatus,
                            fallbackAsset = fallbackAsset,
                            onClick = {
                                viewModel.onItemClick(resultItem, context, onNavigate)
                            },
                            onActionClick = {
                                if (resultItem is SearchResultItem.SongItem) {
                                    selectedSongForAction = resultItem
                                }
                            }
                        )
                    }

                    // Lazy loading bottom indicator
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

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun SearchResultRowItem(
    item: SearchResultItem,
    isDownloaded: Boolean = false,
    downloadStatus: DownloadStatus = DownloadStatus.Idle,
    fallbackAsset: String = getFallbackAssetForType(item.type),
    onClick: () -> Unit,
    onActionClick: () -> Unit
) {
    val isArtist = item.type == com.musebuzz.app.data.models.SearchResultType.ARTIST
    val imageSource = if (!item.imageUrl.isNullOrBlank()) item.imageUrl else fallbackAsset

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
        // Thumbnail: circle for artist, rounded square for others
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

        // Title and Subtitle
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

        if (item is SearchResultItem.SongItem) {
            IconButton(
                onClick = onActionClick,
                modifier = Modifier.size(36.dp)
            ) {
                SleekMoreVertIcon(
                    tint = Color.Gray,
                    size = 18.dp
                )
            }
        }
    }
}

@Composable
private fun HistoryRowItem(
    item: SearchHistoryRow,
    fallbackAsset: String = getFallbackAssetForHistory(item.itemType),
    onClick: () -> Unit,
    onRemove: () -> Unit
) {
    val isArtist = item.itemType.equals("artist", ignoreCase = true)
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
    } else fallbackAsset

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

        // 'X' remove button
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
