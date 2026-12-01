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
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import coil.decode.SvgDecoder
import coil.request.ImageRequest
import com.musebuzz.app.data.local.CollectionDownloadState
import com.musebuzz.app.data.local.DownloadManager
import com.musebuzz.app.data.local.DownloadStatus
import com.musebuzz.app.data.models.Song
import com.musebuzz.app.player.AudioPlayerManager
import com.musebuzz.app.player.AudioTrack
import com.musebuzz.app.ui.components.AppPullToRefresh
import com.musebuzz.app.ui.components.DeletePlaylistDialog
import com.musebuzz.app.ui.components.EditPlaylistDialog
import com.musebuzz.app.ui.components.MusicLoader
import com.musebuzz.app.ui.components.CellularDownloadDialog
import com.musebuzz.app.ui.components.CollectionDialogType
import com.musebuzz.app.ui.components.CollectionDownloadButton
import com.musebuzz.app.ui.components.CollectionDownloadDialog
import com.musebuzz.app.ui.components.EmptyDownloadsView
import com.musebuzz.app.ui.components.SleekCloseIcon
import com.musebuzz.app.ui.components.SleekDownloadedIcon
import com.musebuzz.app.ui.components.SongDownloadIndicator
import com.musebuzz.app.ui.components.SleekSearchIcon
import com.musebuzz.app.ui.components.SongActionSheet
import com.musebuzz.app.viewmodels.PlaylistTrackItem
import com.musebuzz.app.viewmodels.PlaylistViewModel
import io.github.jan.supabase.auth.auth

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun PlaylistScreen(
    playlistId: String,
    onBackClick: () -> Unit,
    onNavigateToArtist: ((artistId: String) -> Unit)? = null,
    onNavigateToAlbum: ((albumId: String) -> Unit)? = null,
    viewModel: PlaylistViewModel = viewModel()
) {
    val appContext = LocalContext.current
    val playerState by AudioPlayerManager.playerState.collectAsState()
    val uiState by viewModel.uiState.collectAsState()
    var searchQuery by remember { mutableStateOf("") }

    val downloadedParents by DownloadManager.downloadedParents.collectAsState()
    val downloadedSongIds by DownloadManager.downloadedSongIds.collectAsState()
    val downloadStates by DownloadManager.downloadStates.collectAsState()
    val parentStatuses by DownloadManager.parentStatuses.collectAsState()
    val isPlaylistDownloaded = downloadedParents.contains("playlist:$playlistId")
    val downloadStatus = downloadStates[playlistId] ?: DownloadStatus.Idle

    // Dropdown Menu State (Top Right 3-dots)
    var showOptionsMenu by remember { mutableStateOf(false) }

    // Dialog States
    var showEditDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var activeDialogType by remember { mutableStateOf<CollectionDialogType?>(null) }
    var showCellularDialog by remember { mutableStateOf(false) }
    var pendingCellularAction by remember { mutableStateOf(DownloadManager.WifiDownloadAction.DOWNLOAD) }

    // Track Long-Press Bottom Sheet State
    var showBottomSheet by remember { mutableStateOf(false) }
    var selectedTrackItem by remember { mutableStateOf<PlaylistTrackItem?>(null) }

    var isRefreshing by remember { mutableStateOf(false) }

    LaunchedEffect(playlistId) {
        viewModel.loadPlaylist(playlistId)
    }



    Scaffold(
        containerColor = MaterialTheme.colorScheme.background
    ) { innerPadding ->
        if (uiState.isLoading && uiState.playlist == null && !isRefreshing) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center
            ) {
                MusicLoader(label = "Tuning in to playlist...")
            }
        } else if (uiState.playlist == null && !com.musebuzz.app.data.local.NetworkMonitor.isCurrentlyOnline()) {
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
                    val fallbackAsset = "file:///android_asset/playlist_placeholder.svg"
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
                        text = "Playlist Unavailable Offline",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "This playlist hasn't been downloaded for offline playback. Connect to the internet to listen.",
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
            val playlist = uiState.playlist
            val title = playlist?.title ?: "Playlist"
            val description = playlist?.description ?: ""
            val authorName = uiState.authorName
            val songs = uiState.songs

            val visibleSongs = remember(songs, isOnline, downloadedSongIds) {
                if (!isOnline) {
                    songs.filter {
                        downloadedSongIds.contains(it.song.id) &&
                        com.musebuzz.app.data.local.LocalStorageManager.isAudioDownloaded(it.song.id)
                    }
                } else {
                    songs
                }
            }

            val filteredSongs = remember(visibleSongs, searchQuery) {
                com.musebuzz.app.utils.FuzzySearchHelper.filterList(visibleSongs, searchQuery) {
                    listOf(it.song.title, it.artistName, it.albumTitle)
                }
            }

            val songsList = remember(filteredSongs) {
                filteredSongs.map { AudioTrack(song = it.song, artistName = it.artistName, imageUrl = it.imageUrl, artistId = it.artistId, albumTitle = it.albumTitle) }
            }

            val collectionSongs = remember(songs) { songs.map { it.song } }
            val collectionState = remember(downloadedParents, downloadStates, parentStatuses, collectionSongs, downloadedSongIds) {
                DownloadManager.getCollectionState("playlist", playlistId, collectionSongs)
            }
            val missingSongsCount = remember(collectionSongs, downloadedSongIds) {
                collectionSongs.count { !DownloadManager.isSongDownloaded(it.id) }
            }

            val fallbackAsset = "file:///android_asset/playlist_placeholder.svg"
            val imageSource = if (!uiState.imageUrl.isNullOrBlank()) uiState.imageUrl else fallbackAsset

            val coroutineScope = rememberCoroutineScope()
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
                            viewModel.loadPlaylist(playlistId)
                            AudioPlayerManager.restoreSessionFromSupabase(appContext)
                            kotlinx.coroutines.delay(600)
                        } else {
                            viewModel.loadPlaylist(playlistId)
                            kotlinx.coroutines.delay(600)
                            android.widget.Toast.makeText(appContext, "You are offline. Showing cached playlist", android.widget.Toast.LENGTH_SHORT).show()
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
                                    // 1. Playlist Art
                                    AsyncImage(
                                        model = ImageRequest.Builder(appContext)
                                            .data(imageSource)
                                            .decoderFactory(SvgDecoder.Factory())
                                            .crossfade(true)
                                            .build(),
                                        contentDescription = title,
                                        modifier = Modifier
                                            .size(200.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(MaterialTheme.colorScheme.surfaceVariant),
                                        contentScale = ContentScale.Crop
                                    )

                                    Spacer(modifier = Modifier.height(20.dp))

                                    // 2. PLAYLIST Pill Badge (Centered)
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(Color(0xFF581C87).copy(alpha = 0.5f))
                                            .border(1.dp, Color(0xFFA855F7), CircleShape)
                                            .padding(horizontal = 16.dp, vertical = 4.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "PLAYLIST",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                            color = Color(0xFFD8B4FE)
                                        )
                                    }

                                    Spacer(modifier = Modifier.height(12.dp))

                                    // 3. Playlist Title (Centered)
                                    Text(
                                        text = title,
                                        style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.onBackground,
                                        textAlign = TextAlign.Center,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )

                                    if (description.isNotBlank()) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = description,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = Color.White.copy(alpha = 0.8f),
                                            textAlign = TextAlign.Center,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }

                                    Spacer(modifier = Modifier.height(6.dp))

                                    // 4. Author Name & Song Count in one line (Centered)
                                    val countText = if (uiState.isLoading && songs.isEmpty()) {
                                        "$authorName • Loading..."
                                    } else {
                                        "$authorName • ${songs.size} ${if (songs.size == 1) "song" else "songs"}"
                                    }
                                    Text(
                                        text = countText,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )

                                    Spacer(modifier = Modifier.height(16.dp))

                                    // 5. Action Button: Download (Deterministic 5-state with modal dialogs)
                                    CollectionDownloadButton(
                                        state = collectionState,
                                        status = downloadStatus,
                                        missingCount = missingSongsCount,
                                        onClick = {
                                            if (uiState.isLoading && songs.isEmpty()) {
                                                android.widget.Toast.makeText(appContext, "Loading playlist tracks, please wait...", android.widget.Toast.LENGTH_SHORT).show()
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
                                            "Search in $title...",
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

                        // --- TRACKLIST WITH ALBUM ART THUMBNAILS ---
                        if (filteredSongs.isEmpty()) {
                            if (searchQuery.isEmpty() && uiState.isLoading && songs.isEmpty()) {
                                items(6) {
                                    com.musebuzz.app.ui.components.TrackSkeletonItem(showThumbnail = true)
                                }
                            } else {
                                item {
                                    if (!isOnline && (collectionState == CollectionDownloadState.PAUSED || collectionState == CollectionDownloadState.DOWNLOADING)) {
                                        EmptyDownloadsView(
                                            message = "No songs downloaded yet. Downloads were paused.",
                                            isPaused = true,
                                            onResumeDownload = {
                                                DownloadManager.resumeCollectionDownload("playlist", playlistId)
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
                                                !isOnline -> "This playlist is not downloaded"
                                                else -> "No songs in this playlist."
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
                            val isOnline = com.musebuzz.app.data.local.NetworkMonitor.isCurrentlyOnline()

                            itemsIndexed(filteredSongs) { index, item ->
                                val song = item.song
                                val artistName = item.artistName ?: "Unknown Artist"
                                val fallbackAlbumAsset = "file:///android_asset/album_placeholder.svg"
                                val imageSource = if (!item.imageUrl.isNullOrBlank()) item.imageUrl else fallbackAlbumAsset

                                val isSongDownloaded = downloadedSongIds.contains(song.id)
                                val isPlayable = isOnline || isSongDownloaded

                                val isCurrentContextPlaying = playerState.activeContextType == "playlist" &&
                                    playerState.activeContextId == playlistId &&
                                    !playerState.isPlayingPriority &&
                                    !playerState.isPlayingAutoplay
                                val isThisSongActive = isCurrentContextPlaying && playerState.currentTrack?.song?.id == song.id

                                val rowBackground by animateColorAsState(
                                    targetValue = if (isThisSongActive) Color(0xFF9333EA).copy(alpha = 0.16f) else Color.Transparent,
                                    animationSpec = tween(250),
                                    label = "playlistRowBg"
                                )
                                val titleColor by animateColorAsState(
                                    targetValue = if (isThisSongActive) Color(0xFFC084FC) else if (!isPlayable) Color.Gray else MaterialTheme.colorScheme.onBackground,
                                    animationSpec = tween(250),
                                    label = "playlistTitleColor"
                                )

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .alpha(if (isPlayable) 1f else 0.45f)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(rowBackground)
                                        .combinedClickable(
                                            onClick = {
                                                if (!isPlayable) {
                                                    android.widget.Toast.makeText(appContext, "Connect to the internet to stream this song", android.widget.Toast.LENGTH_SHORT).show()
                                                } else {
                                                    AudioPlayerManager.playQueue(
                                                        tracks = songsList,
                                                        startIndex = index,
                                                        context = appContext,
                                                        contextTitle = title,
                                                        contextId = playlistId,
                                                        contextType = "playlist"
                                                    )
                                                }
                                            },
                                            onLongClick = {
                                                selectedTrackItem = item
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

                    // --- STICKY FLOATING OPTIONS MENU BUTTON (TOP RIGHT) ---
                    val currentUserId = com.musebuzz.app.data.Supabase.client.auth.currentUserOrNull()?.id
                        ?: com.musebuzz.app.data.local.LocalStorageManager.getActiveLocalUserId(appContext)
                    val isOwner = playlist?.userId != null && playlist.userId == currentUserId

                    if (isOwner) {
                        Box(
                            modifier = Modifier
                                .statusBarsPadding()
                                .padding(end = 16.dp, top = 8.dp)
                                .align(Alignment.TopEnd)
                        ) {
                            IconButton(
                                onClick = { showOptionsMenu = true },
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.5f))
                            ) {
                                Text("⋮", color = Color.White, fontSize = 22.sp)
                            }

                            DropdownMenu(
                                expanded = showOptionsMenu,
                                onDismissRequest = { showOptionsMenu = false },
                                modifier = Modifier.background(Color(0xFF18181B))
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Edit Playlist", color = Color.White) },
                                    onClick = {
                                        showOptionsMenu = false
                                        showEditDialog = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Delete Playlist", color = Color(0xFFEF4444)) },
                                    onClick = {
                                        showOptionsMenu = false
                                        showDeleteDialog = true
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        val playlistData = uiState.playlist

        // --- EDIT PLAYLIST DIALOG ---
        if (showEditDialog && playlistData != null) {
            EditPlaylistDialog(
                playlistId = playlistData.id,
                initialTitle = playlistData.title ?: "",
                initialDescription = playlistData.description,
                onDismiss = { showEditDialog = false },
                onPlaylistUpdated = { newTitle, newDesc ->
                    viewModel.updateLocalPlaylistDetails(newTitle, newDesc ?: "")
                }
            )
        }

        // --- DELETE PLAYLIST DIALOG ---
        if (showDeleteDialog && playlistData != null) {
            DeletePlaylistDialog(
                playlistId = playlistData.id,
                playlistTitle = playlistData.title ?: "Playlist",
                onDismiss = { showDeleteDialog = false },
                onPlaylistDeleted = {
                    onBackClick()
                }
            )
        }

        // --- CONTEXT MENU (SONG HOLD ACTION SHEET) ---
        // --- DETERMINISTIC COLLECTION DOWNLOAD DIALOG ---
        val allPlaylistSongs = remember(uiState.songs) { uiState.songs.map { it.song } }
        val playlistMissingCount = remember(allPlaylistSongs, downloadedSongIds) {
            allPlaylistSongs.count { !DownloadManager.isSongDownloaded(it.id) }
        }

        CollectionDownloadDialog(
            dialogType = activeDialogType,
            collectionTitle = uiState.playlist?.title ?: "Playlist",
            totalSongsCount = allPlaylistSongs.size,
            missingSongsCount = playlistMissingCount,
            onDismiss = { activeDialogType = null },
            onDownloadConfirm = {
                DownloadManager.toggleParentDownload(
                    parentType = "playlist",
                    parentId = playlistId,
                    songs = allPlaylistSongs,
                    playlist = uiState.playlist
                )
            },
            onPauseDownload = {
                DownloadManager.pauseCollectionDownload("playlist", playlistId)
            },
            onResumeDownload = {
                if (!com.musebuzz.app.data.local.NetworkMonitor.isCurrentlyOnline()) {
                    android.widget.Toast.makeText(appContext, "You are offline. Connect to internet to resume.", android.widget.Toast.LENGTH_SHORT).show()
                } else if (com.musebuzz.app.data.local.NetworkMonitor.isCurrentlyCellular() && !com.musebuzz.app.data.local.NetworkMonitor.isCellularDownloadsAllowed(appContext)) {
                    pendingCellularAction = DownloadManager.WifiDownloadAction.RESUME
                    showCellularDialog = true
                } else {
                    DownloadManager.resumeCollectionDownload("playlist", playlistId)
                }
            },
            onStopAndKeepDownloaded = {
                DownloadManager.stopAndKeepDownloaded("playlist", playlistId)
            },
            onCancelDownload = {
                DownloadManager.toggleParentDownload(
                    parentType = "playlist",
                    parentId = playlistId,
                    songs = allPlaylistSongs,
                    playlist = uiState.playlist,
                    forceRemove = true
                )
            },
            onRemoveDownload = {
                DownloadManager.toggleParentDownload(
                    parentType = "playlist",
                    parentId = playlistId,
                    songs = allPlaylistSongs,
                    playlist = uiState.playlist,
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
                        parentType = "playlist",
                        parentId = playlistId,
                        songs = allPlaylistSongs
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
                    val playlist = uiState.playlist
                    val songsList = uiState.songs.map { it.song }
                    when (pendingCellularAction) {
                        DownloadManager.WifiDownloadAction.DOWNLOAD -> {
                            DownloadManager.toggleParentDownload(
                                parentType = "playlist",
                                parentId = playlistId,
                                songs = songsList,
                                playlist = playlist
                            )
                        }
                        DownloadManager.WifiDownloadAction.SYNC -> {
                            DownloadManager.syncCollectionDownload(
                                parentType = "playlist",
                                parentId = playlistId,
                                songs = songsList
                            )
                        }
                        DownloadManager.WifiDownloadAction.RESUME -> {
                            DownloadManager.resumeCollectionDownload("playlist", playlistId)
                        }
                    }
                },
                onWaitForWifi = {
                    showCellularDialog = false
                    val playlist = uiState.playlist
                    val songsList = uiState.songs.map { it.song }
                    DownloadManager.queueForWifi(
                        parentType = "playlist",
                        parentId = playlistId,
                        songs = songsList,
                        playlist = playlist,
                        action = pendingCellularAction
                    )
                    android.widget.Toast.makeText(appContext, "Download will start when connected to Wi-Fi", android.widget.Toast.LENGTH_SHORT).show()
                }
            )
        }

        if (showBottomSheet && selectedTrackItem != null) {
            val trackItem = selectedTrackItem!!
            val currentUserId = com.musebuzz.app.data.Supabase.client.auth.currentUserOrNull()?.id
                ?: com.musebuzz.app.data.local.LocalStorageManager.getActiveLocalUserId(appContext)
            val isOwner = playlistData?.userId != null && playlistData.userId == currentUserId

            SongActionSheet(
                song = trackItem.song,
                albumTitle = trackItem.albumTitle,
                artistName = trackItem.artistName,
                imageUrl = trackItem.imageUrl,
                artistId = trackItem.artistId,
                albumId = trackItem.song.albumId,
                playlistId = playlistData?.id,
                isPlaylistOwner = isOwner,
                onDismiss = {
                    showBottomSheet = false
                    selectedTrackItem = null
                },
                onNavigateToArtist = onNavigateToArtist,
                onNavigateToAlbum = onNavigateToAlbum,
                onSongRemovedFromPlaylist = {
                    viewModel.loadPlaylist(playlistId)
                }
            )
        }
    }
}
