package com.musebuzz.app.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import coil.compose.SubcomposeAsyncImage
import coil.decode.SvgDecoder
import coil.request.ImageRequest
import com.musebuzz.app.data.local.DownloadManager
import com.musebuzz.app.data.models.MediaItem
import com.musebuzz.app.data.models.MediaType
import com.musebuzz.app.data.models.Song
import com.musebuzz.app.player.AudioPlayerManager
import com.musebuzz.app.player.AudioTrack
import com.musebuzz.app.ui.components.AlbumPlaylistCard
import com.musebuzz.app.ui.components.AppPullToRefresh
import com.musebuzz.app.ui.components.MusicLoader
import com.musebuzz.app.ui.components.SleekCloseIcon
import com.musebuzz.app.ui.components.SleekDownloadedIcon
import com.musebuzz.app.ui.components.SongDownloadIndicator
import com.musebuzz.app.ui.components.SleekSearchIcon
import com.musebuzz.app.ui.components.SongActionSheet
import com.musebuzz.app.viewmodels.ArtistSongItem
import com.musebuzz.app.viewmodels.ArtistViewModel

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ArtistScreen(
    artistId: String,
    onBackClick: () -> Unit,
    onAlbumClick: (MediaItem) -> Unit,
    viewModel: ArtistViewModel = viewModel()
) {
    val appContext = LocalContext.current
    val playerState by AudioPlayerManager.playerState.collectAsState()
    val uiState by viewModel.uiState.collectAsState()
    var searchQuery by remember { mutableStateOf("") }
    val downloadedSongIds by DownloadManager.downloadedSongIds.collectAsState()
    val downloadStates by DownloadManager.downloadStates.collectAsState()

    // Track Long-Press Bottom Sheet State
    var showBottomSheet by remember { mutableStateOf(false) }
    var selectedItem by remember { mutableStateOf<ArtistSongItem?>(null) }

    var isRefreshing by remember { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()

    LaunchedEffect(artistId) {
        viewModel.loadArtist(artistId)
    }



    Scaffold(
        containerColor = MaterialTheme.colorScheme.background
    ) { innerPadding ->
        if (uiState.isLoading && !isRefreshing) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center
            ) {
                MusicLoader(label = "Tuning in to artist...")
            }
        } else if (uiState.name.isBlank() && uiState.songs.isEmpty() && !com.musebuzz.app.data.local.NetworkMonitor.isCurrentlyOnline()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    val fallbackAsset = "file:///android_asset/artist_placeholder.svg"
                    AsyncImage(
                        model = ImageRequest.Builder(LocalContext.current)
                            .data(fallbackAsset)
                            .decoderFactory(SvgDecoder.Factory())
                            .build(),
                        contentDescription = "Offline",
                        modifier = Modifier
                            .size(72.dp)
                            .alpha(0.6f)
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = "Artist Unavailable Offline",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "This artist's discography hasn't been cached for offline playback. Connect to the internet to view.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.Gray,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                    Button(
                        onClick = onBackClick,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF27272A))
                    ) {
                        Text("Go Back", color = Color.White)
                    }
                }
            }
        } else {
            val name = uiState.name.ifBlank { "Artist" }
            val albums = uiState.albumCards
            val songs = uiState.songs
            val isFollowing = uiState.isFollowing

            val filteredSongs = remember(songs, searchQuery) {
                com.musebuzz.app.utils.FuzzySearchHelper.filterList(songs, searchQuery) {
                    listOf(it.song.title, name, it.albumTitle)
                }
            }

            val fallbackAsset = "file:///android_asset/artist_placeholder.svg"
            val imageSource = if (!uiState.imageUrl.isNullOrBlank()) uiState.imageUrl else fallbackAsset

            val listState = rememberLazyListState()
            val focusManager = LocalFocusManager.current
            val density = androidx.compose.ui.platform.LocalDensity.current
            val nudgePx = remember(density) { with(density) { 280.dp.toPx().toInt() } }

            AppPullToRefresh(
                isRefreshing = isRefreshing,
                onRefresh = {
                    isRefreshing = true
                    coroutineScope.launch {
                        val currentlyOnline = com.musebuzz.app.data.local.NetworkMonitor.isCurrentlyOnline()
                        if (currentlyOnline) {
                            try {
                                com.musebuzz.app.data.local.SyncManager.flushAll()
                            } catch (_: Exception) {}
                            viewModel.loadArtist(artistId)
                            AudioPlayerManager.restoreSessionFromSupabase(appContext)
                            kotlinx.coroutines.delay(600)
                        } else {
                            viewModel.loadArtist(artistId)
                            kotlinx.coroutines.delay(600)
                            android.widget.Toast.makeText(appContext, "You are offline. Showing cached artist", android.widget.Toast.LENGTH_SHORT).show()
                        }
                        isRefreshing = false
                    }
                }
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .imePadding(),
                        contentPadding = PaddingValues(bottom = 120.dp)
                    ) {
                        // --- SCROLLABLE HEADER WITH GRADIENT ---
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        Brush.verticalGradient(
                                            colors = listOf(
                                                Color(0xFF2B0A4A),
                                                Color(0xFF1E0734),
                                                MaterialTheme.colorScheme.background
                                            )
                                        )
                                    )
                                    .statusBarsPadding()
                                    .padding(horizontal = 16.dp, vertical = 8.dp)
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 40.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    // 1. Circular Profile Photo Art
                                    SubcomposeAsyncImage(
                                        model = ImageRequest.Builder(appContext)
                                            .data(imageSource)
                                            .decoderFactory(SvgDecoder.Factory())
                                            .crossfade(true)
                                            .build(),
                                        contentDescription = name,
                                        modifier = Modifier
                                            .size(200.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.surfaceVariant),
                                        contentScale = ContentScale.Crop,
                                        error = {
                                            AsyncImage(
                                                model = ImageRequest.Builder(appContext)
                                                    .data(fallbackAsset)
                                                    .decoderFactory(SvgDecoder.Factory())
                                                    .build(),
                                                contentDescription = name,
                                                modifier = Modifier.fillMaxSize(),
                                                contentScale = ContentScale.Crop
                                            )
                                        }
                                    )

                                    Spacer(modifier = Modifier.height(20.dp))

                                    // 2. ARTIST Pill Badge (Centered)
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(Color(0xFF581C87).copy(alpha = 0.5f))
                                            .border(1.dp, Color(0xFFA855F7), CircleShape)
                                            .padding(horizontal = 16.dp, vertical = 4.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "ARTIST",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                            color = Color(0xFFD8B4FE)
                                        )
                                    }

                                    Spacer(modifier = Modifier.height(12.dp))

                                    // 3. Artist Name (Centered)
                                    Text(
                                        text = name,
                                        style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.onBackground,
                                        textAlign = TextAlign.Center,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )

                                    Spacer(modifier = Modifier.height(6.dp))

                                    // 4. Releases & Song Count in one line (Centered)
                                    Text(
                                        text = "${albums.size} ${if (albums.size == 1) "release" else "releases"} • ${songs.size} ${if (songs.size == 1) "song" else "songs"}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )

                                    Spacer(modifier = Modifier.height(16.dp))

                                    // 5. Follow / Unfollow Pill Button
                                    Button(
                                        onClick = { viewModel.toggleFollow(appContext) },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (isFollowing) Color(0xFF27272A) else Color(0xFF9333EA)
                                        ),
                                        shape = RoundedCornerShape(20.dp)
                                    ) {
                                        Text(
                                            text = if (isFollowing) "✓ Following" else "+ Follow",
                                            color = Color.White,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }

                                    Spacer(modifier = Modifier.height(8.dp))
                                }
                            }
                        }

                        // --- CONTEXTUAL SEARCH BAR ---
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp)
                            ) {
                                OutlinedTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    placeholder = {
                                        Text(
                                            "Search in $name...",
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                    },
                                    leadingIcon = {
                                        SleekSearchIcon(
                                            tint = MaterialTheme.colorScheme.primary,
                                            size = 20.dp
                                        )
                                    },
                                    trailingIcon = {
                                        if (searchQuery.isNotEmpty()) {
                                            IconButton(onClick = { searchQuery = "" }) {
                                                SleekCloseIcon(tint = Color.LightGray, size = 20.dp)
                                            }
                                        }
                                    },
                                    singleLine = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .onFocusChanged { focusState ->
                                            if (focusState.isFocused) {
                                                coroutineScope.launch {
                                                    if (listState.firstVisibleItemIndex == 0) {
                                                        listState.animateScrollToItem(0, scrollOffset = nudgePx)
                                                    }
                                                }
                                            }
                                        },
                                    shape = RoundedCornerShape(24.dp),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedContainerColor = Color(0xFF18181B),
                                        unfocusedContainerColor = Color(0xFF18181B),
                                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                                        unfocusedBorderColor = Color(0xFF27272A),
                                        focusedTextColor = Color.White,
                                        unfocusedTextColor = Color.White
                                    ),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                    keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() })
                                )
                            }
                        }

                        // --- SONGS SECTION ---
                        item {
                            Text(
                                text = "All Songs",
                                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                            )
                        }

                        if (filteredSongs.isEmpty()) {
                            item {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(24.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    val isOnline = com.musebuzz.app.data.local.NetworkMonitor.isCurrentlyOnline()
                                    val emptyMsg = when {
                                        searchQuery.isNotBlank() -> "No tracks matching \"$searchQuery\""
                                        !isOnline -> "This artist is not downloaded"
                                        else -> "No tracks found for this artist."
                                    }
                                    Text(
                                        text = emptyMsg,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        } else {
                            itemsIndexed(filteredSongs) { index, item ->
                                val song = item.song
                                val albumTitle = item.albumTitle ?: name
                                val fallbackAlbumAsset = "file:///android_asset/album_placeholder.svg"
                                val imageSource = if (!item.imageUrl.isNullOrBlank()) item.imageUrl else fallbackAlbumAsset

                                val isCurrentContextPlaying = playerState.activeContextType == "artist" &&
                                    playerState.activeContextId == artistId &&
                                    !playerState.isPlayingPriority &&
                                    !playerState.isPlayingAutoplay
                                val isOnline = com.musebuzz.app.data.local.NetworkMonitor.isCurrentlyOnline()
                                val isSongDownloaded = downloadedSongIds.contains(song.id)
                                val isPlayable = isOnline || isSongDownloaded

                                val isThisSongActive = isCurrentContextPlaying && playerState.currentTrack?.song?.id == song.id

                                val rowBackground by animateColorAsState(
                                    targetValue = if (isThisSongActive) Color(0xFF9333EA).copy(alpha = 0.16f) else Color.Transparent,
                                    animationSpec = tween(250),
                                    label = "artistRowBg"
                                )
                                val titleColor by animateColorAsState(
                                    targetValue = if (isThisSongActive) Color(0xFFC084FC) else MaterialTheme.colorScheme.onBackground,
                                    animationSpec = tween(250),
                                    label = "artistTitleColor"
                                )

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(rowBackground)
                                        .alpha(if (isPlayable) 1f else 0.45f)
                                        .combinedClickable(
                                            onClick = {
                                                if (!isPlayable) {
                                                    android.widget.Toast.makeText(appContext, "Connect to the internet to stream this song", android.widget.Toast.LENGTH_SHORT).show()
                                                    return@combinedClickable
                                                }
                                                val tracks = filteredSongs.map { 
                                                    AudioTrack(
                                                        song = it.song, 
                                                        artistName = name, 
                                                        imageUrl = it.imageUrl,
                                                        artistId = artistId,
                                                        albumTitle = it.albumTitle
                                                    ) 
                                                }
                                                AudioPlayerManager.playQueue(
                                                    tracks = tracks,
                                                    startIndex = index,
                                                    context = appContext,
                                                    contextTitle = name,
                                                    contextId = artistId,
                                                    contextType = "artist"
                                                )
                                            },
                                            onLongClick = {
                                                selectedItem = item
                                                showBottomSheet = true
                                            }
                                        )
                                        .padding(horizontal = 16.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    // Album Art Thumbnail on Extreme Left
                                    AsyncImage(
                                        model = ImageRequest.Builder(appContext)
                                            .data(imageSource)
                                            .decoderFactory(SvgDecoder.Factory())
                                            .crossfade(true)
                                            .build(),
                                        contentDescription = song.title,
                                        modifier = Modifier
                                            .size(42.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(Color(0xFF27272A)),
                                        contentScale = ContentScale.Crop
                                    )

                                    Spacer(modifier = Modifier.width(12.dp))

                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = song.title ?: "Untitled Track",
                                            style = MaterialTheme.typography.bodyLarge.copy(
                                                fontWeight = if (isThisSongActive) FontWeight.ExtraBold else FontWeight.Bold
                                            ),
                                            color = titleColor,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = albumTitle,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }

                                    val songDlStatus = downloadStates[song.id] ?: com.musebuzz.app.data.local.DownloadStatus.Idle
                                    val isSongDl = downloadedSongIds.contains(song.id)

                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.End
                                    ) {
                                        Box(
                                            modifier = Modifier.width(22.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            SongDownloadIndicator(
                                                status = songDlStatus,
                                                isDownloaded = isSongDl,
                                                size = 14.dp
                                            )
                                        }

                                        Text(
                                            text = formatDuration(song.durationSeconds),
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                fontFeatureSettings = "tnum"
                                            ),
                                            textAlign = TextAlign.End,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.width(42.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // --- DISCOGRAPHY SECTION (ALBUMS) ---
                        if (albums.isNotEmpty()) {
                            item {
                                Spacer(modifier = Modifier.height(16.dp))
                                Text(
                                    text = "Discography",
                                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                    color = Color.White,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                                )

                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = 16.dp),
                                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                                ) {
                                    items(albums) { albumItem ->
                                        AlbumPlaylistCard(
                                            item = albumItem,
                                            onClick = onAlbumClick
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // --- STICKY FLOATING BACK BUTTON ---
                    Box(
                        modifier = Modifier
                            .statusBarsPadding()
                            .padding(start = 16.dp, top = 8.dp)
                            .align(Alignment.TopStart)
                    ) {
                        IconButton(
                            onClick = onBackClick,
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.5f))
                        ) {
                            SleekBackArrow(tint = Color.White)
                        }
                    }
                }
            }
        }

        // --- CONTEXT MENU (SONG ACTION SHEET ON LONG PRESS) ---
        if (showBottomSheet && selectedItem != null) {
            val item = selectedItem!!
            SongActionSheet(
                song = item.song,
                albumTitle = item.albumTitle,
                artistName = uiState.name,
                imageUrl = item.imageUrl,
                artistId = artistId,
                albumId = item.song.albumId,
                playlistId = null,
                isPlaylistOwner = false,
                onDismiss = {
                    showBottomSheet = false
                    selectedItem = null
                },
                onNavigateToAlbum = { targetAlbumId ->
                    onAlbumClick(
                        MediaItem(
                            id = targetAlbumId,
                            type = MediaType.ALBUM,
                            title = item.albumTitle ?: "",
                            subtitle = uiState.name
                        )
                    )
                }
            )
        }
    }
}
