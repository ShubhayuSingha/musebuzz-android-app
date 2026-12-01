package com.musebuzz.app.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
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
import coil.compose.AsyncImagePainter
import coil.compose.SubcomposeAsyncImage
import coil.compose.SubcomposeAsyncImageContent
import coil.decode.SvgDecoder
import coil.request.ImageRequest
import com.musebuzz.app.data.local.CollectionDownloadState
import com.musebuzz.app.data.local.DownloadManager
import com.musebuzz.app.data.local.DownloadStatus
import com.musebuzz.app.data.models.Song
import com.musebuzz.app.player.AudioPlayerManager
import com.musebuzz.app.player.AudioTrack
import com.musebuzz.app.ui.components.AppPullToRefresh
import com.musebuzz.app.ui.components.MusicLoader
import com.musebuzz.app.ui.components.SleekCloseIcon
import com.musebuzz.app.ui.components.CellularDownloadDialog
import com.musebuzz.app.ui.components.CollectionDialogType
import com.musebuzz.app.ui.components.CollectionDownloadButton
import com.musebuzz.app.ui.components.CollectionDownloadDialog
import com.musebuzz.app.ui.components.EmptyDownloadsView
import com.musebuzz.app.ui.components.SleekDownloadedIcon
import com.musebuzz.app.ui.components.SongDownloadIndicator
import com.musebuzz.app.ui.components.SleekSearchIcon
import com.musebuzz.app.ui.components.SongActionSheet
import com.musebuzz.app.viewmodels.AlbumViewModel

@Composable
fun SleekBackArrow(
    tint: Color = MaterialTheme.colorScheme.onBackground,
    modifier: Modifier = Modifier.size(20.dp)
) {
    Canvas(modifier = modifier) {
        val path = Path().apply {
            moveTo(size.width * 0.62f, size.height * 0.18f)
            lineTo(size.width * 0.32f, size.height * 0.50f)
            lineTo(size.width * 0.62f, size.height * 0.82f)
        }
        drawPath(
            path = path,
            color = tint,
            style = Stroke(
                width = 2.8.dp.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )
    }
}

fun formatDuration(seconds: Long?): String {
    if (seconds == null || seconds <= 0) return "0:00"
    val mins = seconds / 60
    val secs = seconds % 60
    return String.format("%d:%02d", mins, secs)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun AlbumScreen(
    albumId: String, 
    onBackClick: () -> Unit,
    onNavigateToArtist: ((artistId: String) -> Unit)? = null,
    viewModel: AlbumViewModel = viewModel()
) {
    val appContext = LocalContext.current
    val playerState by AudioPlayerManager.playerState.collectAsState()
    val uiState by viewModel.uiState.collectAsState()
    var searchQuery by remember { mutableStateOf("") }
    
    val downloadedParents by DownloadManager.downloadedParents.collectAsState()
    val downloadedSongIds by DownloadManager.downloadedSongIds.collectAsState()
    val downloadStates by DownloadManager.downloadStates.collectAsState()
    val parentStatuses by DownloadManager.parentStatuses.collectAsState()
    val isAlbumDownloaded = downloadedParents.contains("album:$albumId")
    val downloadStatus = downloadStates[albumId] ?: DownloadStatus.Idle
    
    // Collection Download State & Dialog State
    var activeDialogType by remember { mutableStateOf<CollectionDialogType?>(null) }

    // Bottom Sheet Context Menu State
    var showBottomSheet by remember { mutableStateOf(false) }
    var selectedSong by remember { mutableStateOf<Song?>(null) }
    var showCellularDialog by remember { mutableStateOf(false) }
    var pendingCellularAction by remember { mutableStateOf(DownloadManager.WifiDownloadAction.DOWNLOAD) }

    var isRefreshing by remember { mutableStateOf(false) }
    var isSaved by remember { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()

    LaunchedEffect(albumId) {
        viewModel.loadAlbum(albumId)
        isSaved = com.musebuzz.app.data.LibraryManager.isAlbumSaved(albumId)
    }



    Scaffold(
        containerColor = MaterialTheme.colorScheme.background
    ) { innerPadding ->
        if (uiState.isLoading && uiState.album == null && !isRefreshing) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center
            ) {
                MusicLoader(label = "Tuning in to album...")
            }
        } else if (uiState.album == null && !com.musebuzz.app.data.local.NetworkMonitor.isCurrentlyOnline()) {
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
                    val fallbackAsset = "file:///android_asset/album_placeholder.svg"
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
                        text = "Album Unavailable Offline",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "This album hasn't been downloaded for offline playback. Connect to the internet to listen.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.Gray,
                        textAlign = TextAlign.Center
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
            val isOnline = com.musebuzz.app.data.local.NetworkMonitor.isCurrentlyOnline()
            val album = uiState.album
            val artistName = uiState.artistName ?: "Unknown Artist"
            val songs = uiState.songs

            val visibleSongs = remember(songs, isOnline, downloadedSongIds) {
                if (!isOnline) {
                    songs.filter {
                        downloadedSongIds.contains(it.id) &&
                        com.musebuzz.app.data.local.LocalStorageManager.isAudioDownloaded(it.id)
                    }
                } else {
                    songs
                }
            }

            val filteredSongs = remember(visibleSongs, searchQuery) {
                com.musebuzz.app.utils.FuzzySearchHelper.filterList(visibleSongs, searchQuery) {
                    listOf(it.title, artistName, album?.title)
                }
            }

            val collectionSongs = songs
            val collectionState = remember(downloadedParents, downloadStates, parentStatuses, collectionSongs, downloadedSongIds) {
                DownloadManager.getCollectionState("album", albumId, collectionSongs)
            }
            val missingSongsCount = remember(collectionSongs, downloadedSongIds) {
                collectionSongs.count { !DownloadManager.isSongDownloaded(it.id) }
            }

            val listState = androidx.compose.foundation.lazy.rememberLazyListState()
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
                            viewModel.loadAlbum(albumId)
                            AudioPlayerManager.restoreSessionFromSupabase(appContext)
                            kotlinx.coroutines.delay(600)
                        } else {
                            viewModel.loadAlbum(albumId)
                            kotlinx.coroutines.delay(600)
                            android.widget.Toast.makeText(appContext, "You are offline. Showing cached album", android.widget.Toast.LENGTH_SHORT).show()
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
                        // --- SCROLLABLE HEADER WITH PURPLE GRADIENT ---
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
                                    // 1. Album Art with Robust SVG Fallback
                                    val fallbackAsset = "file:///android_asset/album_placeholder.svg"
                                    val imageSource = if (!uiState.imageUrl.isNullOrBlank()) uiState.imageUrl else fallbackAsset

                                    SubcomposeAsyncImage(
                                        model = ImageRequest.Builder(appContext)
                                            .data(imageSource)
                                            .decoderFactory(SvgDecoder.Factory())
                                            .crossfade(true)
                                            .build(),
                                        contentDescription = album?.title ?: "Album Art",
                                        modifier = Modifier
                                            .size(200.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(Color(0xFF27272A)),
                                        contentScale = ContentScale.Crop,
                                        loading = {
                                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                                MusicLoader(label = "")
                                            }
                                        },
                                        error = {
                                            AsyncImage(
                                                model = ImageRequest.Builder(appContext)
                                                    .data(fallbackAsset)
                                                    .decoderFactory(SvgDecoder.Factory())
                                                    .build(),
                                                contentDescription = album?.title ?: "Album Art",
                                                modifier = Modifier.fillMaxSize(),
                                                contentScale = ContentScale.Crop
                                            )
                                        }
                                    )

                                    Spacer(modifier = Modifier.height(20.dp))

                                    // 2. ALBUM Pill Badge (Centered)
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(Color(0xFF581C87).copy(alpha = 0.5f))
                                            .border(1.dp, Color(0xFFA855F7), CircleShape)
                                            .padding(horizontal = 16.dp, vertical = 4.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "ALBUM",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                            color = Color(0xFFD8B4FE)
                                        )
                                    }

                                    Spacer(modifier = Modifier.height(12.dp))

                                    // 3. Album Name (Centered)
                                    Text(
                                        text = album?.title ?: "Unknown Album",
                                        style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.onBackground,
                                        textAlign = TextAlign.Center,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )

                                    Spacer(modifier = Modifier.height(6.dp))

                                    // 4. Artist Name (Centered)
                                    Text(
                                        text = artistName,
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                                        color = Color.White.copy(alpha = 0.9f),
                                        textAlign = TextAlign.Center
                                    )

                                    Spacer(modifier = Modifier.height(4.dp))

                                    // 5. Song Count (Centered)
                                    val countText = if (uiState.isLoading && songs.isEmpty()) {
                                        "Loading tracks..."
                                    } else {
                                        "${songs.size} ${if (songs.size == 1) "song" else "songs"}"
                                    }
                                    Text(
                                        text = countText,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )

                                    Spacer(modifier = Modifier.height(16.dp))

                                    // 6. Action Buttons Row
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Button(
                                            onClick = {
                                                coroutineScope.launch {
                                                    if (isSaved) {
                                                        com.musebuzz.app.data.LibraryManager.removeAlbum(albumId, appContext)
                                                        isSaved = false
                                                    } else {
                                                        com.musebuzz.app.data.LibraryManager.addAlbum(albumId, appContext)
                                                        isSaved = true
                                                    }
                                                }
                                            },
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = if (isSaved) MaterialTheme.colorScheme.primary else Color(0xFF27272A)
                                            ),
                                            shape = RoundedCornerShape(20.dp)
                                        ) {
                                            Text(
                                                text = if (isSaved) "✓ In Library" else "+ Add to Library",
                                                color = Color.White,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }

                                        CollectionDownloadButton(
                                            state = collectionState,
                                            status = downloadStatus,
                                            missingCount = missingSongsCount,
                                            onClick = {
                                                if (uiState.isLoading && songs.isEmpty()) {
                                                    android.widget.Toast.makeText(appContext, "Loading album tracks, please wait...", android.widget.Toast.LENGTH_SHORT).show()
                                                    return@CollectionDownloadButton
                                                }
                                                if (!isSaved) {
                                                    android.widget.Toast.makeText(appContext, "Add album to library before downloading", android.widget.Toast.LENGTH_SHORT).show()
                                                    return@CollectionDownloadButton
                                                }
                                                when (collectionState) {
                                                    CollectionDownloadState.DEFAULT -> {
                                                        if (!com.musebuzz.app.data.local.NetworkMonitor.isCurrentlyOnline()) {
                                                            android.widget.Toast.makeText(appContext, "You are offline. Connect to internet to download.", android.widget.Toast.LENGTH_SHORT).show()
                                                        } else if (com.musebuzz.app.data.local.NetworkMonitor.isCurrentlyCellular() && !com.musebuzz.app.data.local.NetworkMonitor.isCellularDownloadsAllowed(appContext)) {
                                                            pendingCellularAction = DownloadManager.WifiDownloadAction.DOWNLOAD
                                                            showCellularDialog = true
                                                        } else {
                                                            activeDialogType = CollectionDialogType.DOWNLOAD_CONFIRM
                                                        }
                                                    }
                                                    CollectionDownloadState.DOWNLOADING -> {
                                                        activeDialogType = CollectionDialogType.DOWNLOADING_ACTIONS
                                                    }
                                                    CollectionDownloadState.PAUSED -> {
                                                        activeDialogType = CollectionDialogType.PAUSED_ACTIONS
                                                    }
                                                    CollectionDownloadState.DOWNLOADED -> {
                                                        activeDialogType = CollectionDialogType.REMOVE_CONFIRM
                                                    }
                                                    CollectionDownloadState.SYNC_NEEDED -> {
                                                        activeDialogType = CollectionDialogType.SYNC_ACTIONS
                                                    }
                                                }
                                            }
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
                                            "Search in ${album?.title ?: "album"}...", 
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

                        // --- TRACKLIST ---
                        val isOnline = com.musebuzz.app.data.local.NetworkMonitor.isCurrentlyOnline()

                        if (!isOnline && !isAlbumDownloaded && filteredSongs.isNotEmpty()) {
                            item {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 6.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color(0xFF1E1B24))
                                        .border(1.dp, Color(0xFF2E2A36), RoundedCornerShape(8.dp))
                                        .padding(horizontal = 12.dp, vertical = 8.dp)
                                ) {
                                    Text(
                                        text = "Showing downloaded songs. Connect to the internet to listen to the full album.",
                                        style = MaterialTheme.typography.bodySmall.copy(color = Color(0xFFA1A1AA))
                                    )
                                }
                            }
                        }

                        if (filteredSongs.isEmpty()) {
                            if (searchQuery.isEmpty() && uiState.isLoading && songs.isEmpty()) {
                                items(6) {
                                    com.musebuzz.app.ui.components.TrackSkeletonItem(showThumbnail = false)
                                }
                            } else {
                                item {
                                    if (!isOnline && (collectionState == CollectionDownloadState.PAUSED || collectionState == CollectionDownloadState.DOWNLOADING)) {
                                        EmptyDownloadsView(
                                            message = "No songs downloaded yet. Downloads were paused.",
                                            isPaused = true,
                                            onResumeDownload = {
                                                DownloadManager.resumeCollectionDownload("album", albumId)
                                            }
                                        )
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(32.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            val emptyMsg = when {
                                                searchQuery.isNotBlank() -> "No songs matching \"$searchQuery\""
                                                !isOnline -> "This album is not downloaded"
                                                else -> "No songs found in this album."
                                            }
                                            Text(
                                                text = emptyMsg,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            itemsIndexed(filteredSongs) { index, song ->
                                val isSongDownloaded = downloadedSongIds.contains(song.id)
                                val isPlayable = isOnline || isSongDownloaded

                                val isCurrentContextPlaying = playerState.activeContextType == "album" &&
                                    playerState.activeContextId == albumId &&
                                    !playerState.isPlayingPriority &&
                                    !playerState.isPlayingAutoplay
                                val isThisSongActive = isCurrentContextPlaying && playerState.currentTrack?.song?.id == song.id

                                val rowBackground by animateColorAsState(
                                    targetValue = if (isThisSongActive) Color(0xFF9333EA).copy(alpha = 0.16f) else Color.Transparent,
                                    animationSpec = tween(250),
                                    label = "albumRowBg"
                                )
                                val titleColor by animateColorAsState(
                                    targetValue = if (isThisSongActive) Color(0xFFC084FC) else MaterialTheme.colorScheme.onBackground,
                                    animationSpec = tween(250),
                                    label = "albumTitleColor"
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
                                                        song = it,
                                                        artistName = artistName,
                                                        imageUrl = uiState.imageUrl,
                                                        artistId = album?.artistId,
                                                        albumTitle = album?.title
                                                    ) 
                                                }
                                                AudioPlayerManager.playQueue(
                                                    tracks = tracks,
                                                    startIndex = index,
                                                    context = appContext,
                                                    contextTitle = album?.title ?: "Album",
                                                    contextId = albumId,
                                                    contextType = "album"
                                                )
                                            },
                                            onLongClick = {
                                                selectedSong = song
                                                showBottomSheet = true
                                            }
                                        )
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = song.title ?: "Untitled Track",
                                            style = MaterialTheme.typography.bodyLarge.copy(
                                                fontWeight = if (isThisSongActive) FontWeight.Bold else FontWeight.SemiBold
                                            ),
                                            color = titleColor,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = artistName,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }

                                    val songDlStatus = downloadStates[song.id] ?: DownloadStatus.Idle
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

        // --- DETERMINISTIC COLLECTION DOWNLOAD DIALOG ---
        val allAlbumSongs = uiState.songs
        val albumMissingCount = remember(allAlbumSongs, downloadedSongIds) {
            allAlbumSongs.count { !DownloadManager.isSongDownloaded(it.id) }
        }
        val albumArtist = remember(uiState.artistId, uiState.artistName) {
            uiState.artistId?.let { id ->
                com.musebuzz.app.data.models.Artist(id = id, name = uiState.artistName ?: "Unknown Artist")
            }
        }

        CollectionDownloadDialog(
            dialogType = activeDialogType,
            collectionTitle = uiState.album?.title ?: "Album",
            totalSongsCount = allAlbumSongs.size,
            missingSongsCount = albumMissingCount,
            onDismiss = { activeDialogType = null },
            onDownloadConfirm = {
                DownloadManager.toggleParentDownload(
                    parentType = "album",
                    parentId = albumId,
                    songs = allAlbumSongs,
                    artist = albumArtist,
                    album = uiState.album
                )
            },
            onPauseDownload = {
                DownloadManager.pauseCollectionDownload("album", albumId)
            },
            onResumeDownload = {
                if (!com.musebuzz.app.data.local.NetworkMonitor.isCurrentlyOnline()) {
                    android.widget.Toast.makeText(appContext, "You are offline. Connect to internet to resume.", android.widget.Toast.LENGTH_SHORT).show()
                } else if (com.musebuzz.app.data.local.NetworkMonitor.isCurrentlyCellular() && !com.musebuzz.app.data.local.NetworkMonitor.isCellularDownloadsAllowed(appContext)) {
                    pendingCellularAction = DownloadManager.WifiDownloadAction.RESUME
                    showCellularDialog = true
                } else {
                    DownloadManager.resumeCollectionDownload("album", albumId)
                }
            },
            onStopAndKeepDownloaded = {
                DownloadManager.stopAndKeepDownloaded("album", albumId)
            },
            onCancelDownload = {
                DownloadManager.toggleParentDownload(
                    parentType = "album",
                    parentId = albumId,
                    songs = allAlbumSongs,
                    artist = albumArtist,
                    album = uiState.album,
                    forceRemove = true
                )
            },
            onRemoveDownload = {
                DownloadManager.toggleParentDownload(
                    parentType = "album",
                    parentId = albumId,
                    songs = allAlbumSongs,
                    artist = albumArtist,
                    album = uiState.album,
                    forceRemove = true
                )
            },
            onSyncDownload = {
                if (!com.musebuzz.app.data.local.NetworkMonitor.isCurrentlyOnline()) {
                    android.widget.Toast.makeText(appContext, "You are offline. Connect to internet to sync.", android.widget.Toast.LENGTH_SHORT).show()
                } else if (com.musebuzz.app.data.local.NetworkMonitor.isCurrentlyCellular() && !com.musebuzz.app.data.local.NetworkMonitor.isCellularDownloadsAllowed(appContext)) {
                    pendingCellularAction = DownloadManager.WifiDownloadAction.SYNC
                    showCellularDialog = true
                } else {
                    DownloadManager.syncCollectionDownload(
                        parentType = "album",
                        parentId = albumId,
                        songs = allAlbumSongs
                    )
                }
            }
        )

        if (showCellularDialog) {
            CellularDownloadDialog(
                onDismiss = { showCellularDialog = false },
                onDownloadNow = { alwaysAllow ->
                    showCellularDialog = false
                    if (alwaysAllow) {
                        com.musebuzz.app.data.local.NetworkMonitor.setCellularDownloadsAllowed(true, appContext)
                    }
                    val album = uiState.album
                    val artist = uiState.artistId?.let { id ->
                        com.musebuzz.app.data.models.Artist(id = id, name = uiState.artistName ?: "Unknown Artist")
                    }
                    val songsList = uiState.songs
                    when (pendingCellularAction) {
                        DownloadManager.WifiDownloadAction.DOWNLOAD -> {
                            DownloadManager.toggleParentDownload(
                                parentType = "album",
                                parentId = albumId,
                                songs = songsList,
                                artist = artist,
                                album = album
                            )
                        }
                        DownloadManager.WifiDownloadAction.SYNC -> {
                            DownloadManager.syncCollectionDownload(
                                parentType = "album",
                                parentId = albumId,
                                songs = songsList
                            )
                        }
                        DownloadManager.WifiDownloadAction.RESUME -> {
                            DownloadManager.resumeCollectionDownload("album", albumId)
                        }
                    }
                },
                onWaitForWifi = {
                    showCellularDialog = false
                    val album = uiState.album
                    val artist = uiState.artistId?.let { id ->
                        com.musebuzz.app.data.models.Artist(id = id, name = uiState.artistName ?: "Unknown Artist")
                    }
                    val songsList = uiState.songs
                    DownloadManager.queueForWifi(
                        parentType = "album",
                        parentId = albumId,
                        songs = songsList,
                        artist = artist,
                        album = album,
                        action = pendingCellularAction
                    )
                    android.widget.Toast.makeText(appContext, "Download will start when connected to Wi-Fi", android.widget.Toast.LENGTH_SHORT).show()
                }
            )
        }

        // --- CONTEXT MENU (MODAL BOTTOM SHEET ON LONG PRESS) ---
        if (showBottomSheet && selectedSong != null) {
            SongActionSheet(
                song = selectedSong!!,
                albumTitle = uiState.album?.title,
                artistName = uiState.artistName,
                imageUrl = uiState.imageUrl,
                artistId = uiState.artistId,
                albumId = null,
                playlistId = null,
                isPlaylistOwner = false,
                onDismiss = {
                    showBottomSheet = false
                    selectedSong = null
                },
                onNavigateToArtist = onNavigateToArtist
            )
        }
    }
}
