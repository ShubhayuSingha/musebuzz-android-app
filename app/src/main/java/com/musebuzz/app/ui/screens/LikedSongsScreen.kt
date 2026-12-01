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
import coil.decode.SvgDecoder
import coil.request.ImageRequest
import com.musebuzz.app.data.Supabase
import com.musebuzz.app.data.local.CollectionDownloadState
import com.musebuzz.app.data.local.DownloadManager
import com.musebuzz.app.data.local.DownloadStatus
import com.musebuzz.app.data.models.Song
import com.musebuzz.app.player.AudioPlayerManager
import com.musebuzz.app.player.AudioTrack
import com.musebuzz.app.ui.components.AppPullToRefresh
import com.musebuzz.app.ui.components.CellularDownloadDialog
import com.musebuzz.app.ui.components.CollectionDialogType
import com.musebuzz.app.ui.components.CollectionDownloadButton
import com.musebuzz.app.ui.components.CollectionDownloadDialog
import com.musebuzz.app.ui.components.EmptyDownloadsView
import com.musebuzz.app.ui.components.MusicLoader
import com.musebuzz.app.ui.components.SleekCloseIcon
import com.musebuzz.app.ui.components.SleekDownloadedIcon
import com.musebuzz.app.ui.components.SongDownloadIndicator
import com.musebuzz.app.ui.components.SleekSearchIcon
import com.musebuzz.app.ui.components.SongActionSheet
import io.github.jan.supabase.auth.auth
import com.musebuzz.app.viewmodels.LikedSongItem
import com.musebuzz.app.viewmodels.LikedSongsViewModel

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun LikedSongsScreen(
    onBackClick: () -> Unit,
    onNavigateToArtist: ((artistId: String) -> Unit)? = null,
    onNavigateToAlbum: ((albumId: String) -> Unit)? = null,
    viewModel: LikedSongsViewModel = viewModel()
) {
    val appContext = LocalContext.current
    val playerState by AudioPlayerManager.playerState.collectAsState()
    val uiState by viewModel.uiState.collectAsState()
    var searchQuery by remember { mutableStateOf("") }
    val coroutineScope = rememberCoroutineScope()

    val downloadedSongIds by DownloadManager.downloadedSongIds.collectAsState()
    val downloadedParents by DownloadManager.downloadedParents.collectAsState()
    val downloadStates by DownloadManager.downloadStates.collectAsState()
    val parentStatuses by DownloadManager.parentStatuses.collectAsState()
    val currentUserId = Supabase.client.auth.currentUserOrNull()?.id ?: ""
    val isLikedDownloaded = downloadedParents.contains("liked") || downloadedParents.contains("liked:liked") || downloadedParents.any { it.startsWith("liked:") } || (currentUserId.isNotBlank() && downloadedParents.contains("liked:$currentUserId"))
    val downloadStatus = downloadStates["liked"] ?: (if (currentUserId.isNotBlank()) downloadStates[currentUserId] else null) ?: DownloadStatus.Idle

    // Collection Download State & Dialog State
    var activeDialogType by remember { mutableStateOf<CollectionDialogType?>(null) }

    // Bottom Sheet Context Menu State
    var showBottomSheet by remember { mutableStateOf(false) }
    var selectedLikedItem by remember { mutableStateOf<LikedSongItem?>(null) }
    var showCellularDialog by remember { mutableStateOf(false) }
    var pendingCellularAction by remember { mutableStateOf(DownloadManager.WifiDownloadAction.DOWNLOAD) }

    var isRefreshing by remember { mutableStateOf(false) }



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
                MusicLoader(label = "Loading liked songs...")
            }
        } else {
            val isOnline = com.musebuzz.app.data.local.NetworkMonitor.isCurrentlyOnline()
            val items = uiState.songs

            // When offline, strictly only show verified downloaded songs on disk
            val visibleItems = remember(items, isOnline, downloadedSongIds) {
                if (!isOnline) {
                    items.filter { 
                        downloadedSongIds.contains(it.song.id) && 
                        com.musebuzz.app.data.local.LocalStorageManager.isAudioDownloaded(it.song.id) 
                    }
                } else {
                    items
                }
            }

            val filteredItems = remember(visibleItems, searchQuery) {
                com.musebuzz.app.utils.FuzzySearchHelper.filterList(visibleItems, searchQuery) {
                    listOf(it.song.title, it.artistName, it.albumTitle)
                }
            }

            val songsList = remember(filteredItems) { 
                filteredItems.map { AudioTrack(song = it.song, artistName = it.artistName, imageUrl = it.imageUrl, artistId = it.artistId, albumTitle = it.albumTitle) } 
            }

            val collectionSongs = remember(items) { items.map { it.song } }
            val collectionState = remember(downloadedParents, downloadStates, parentStatuses, collectionSongs, downloadedSongIds) {
                DownloadManager.getCollectionState("liked", "liked", collectionSongs)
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
                            viewModel.loadLikedSongs()
                            AudioPlayerManager.restoreSessionFromSupabase(appContext)
                            kotlinx.coroutines.delay(600)
                        } else {
                            viewModel.loadLikedSongs()
                            kotlinx.coroutines.delay(600)
                            android.widget.Toast.makeText(appContext, "You are offline. Showing cached liked songs", android.widget.Toast.LENGTH_SHORT).show()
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
                                    // 1. Liked Songs SVG Artwork
                                    AsyncImage(
                                        model = ImageRequest.Builder(appContext)
                                            .data("file:///android_asset/liked_placeholder.svg")
                                            .decoderFactory(SvgDecoder.Factory())
                                            .crossfade(true)
                                            .build(),
                                        contentDescription = "Liked Songs Art",
                                        modifier = Modifier
                                            .size(200.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(MaterialTheme.colorScheme.surfaceVariant),
                                        contentScale = ContentScale.Crop
                                    )

                                    Spacer(modifier = Modifier.height(20.dp))

                                    // 2. LIKED SONGS Pill Badge (Centered)
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(Color(0xFF581C87).copy(alpha = 0.5f))
                                            .border(1.dp, Color(0xFFA855F7), CircleShape)
                                            .padding(horizontal = 16.dp, vertical = 4.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "LIKED SONGS",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                            color = Color(0xFFD8B4FE)
                                        )
                                    }

                                    Spacer(modifier = Modifier.height(12.dp))

                                    // 3. Title (Centered)
                                    Text(
                                        text = "Liked Songs",
                                        style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.onBackground,
                                        textAlign = TextAlign.Center
                                    )

                                    Spacer(modifier = Modifier.height(6.dp))

                                    // 4. Song Count (Centered)
                                    Text(
                                        text = "${items.size} ${if (items.size == 1) "song" else "songs"}",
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
                                            "Search in Liked Songs...", 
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
                        val isOnline = com.musebuzz.app.data.local.NetworkMonitor.isCurrentlyOnline()

                        if (!isOnline && !isLikedDownloaded && filteredItems.isNotEmpty()) {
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
                                        text = "Showing downloaded songs. Connect to the internet to listen to all liked songs.",
                                        style = MaterialTheme.typography.bodySmall.copy(color = Color(0xFFA1A1AA))
                                    )
                                }
                            }
                        }

                        if (filteredItems.isEmpty()) {
                            item {
                                if (!isOnline && (collectionState == CollectionDownloadState.PAUSED || collectionState == CollectionDownloadState.DOWNLOADING)) {
                                    EmptyDownloadsView(
                                        message = "No songs downloaded yet. Downloads were paused.",
                                        isPaused = true,
                                        onResumeDownload = {
                                            DownloadManager.resumeCollectionDownload("liked", "liked")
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
                                            !isOnline -> "Liked songs are not downloaded"
                                            else -> "No liked songs found."
                                        }
                                        Text(
                                            text = emptyMsg,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        } else {
                            itemsIndexed(
                                items = filteredItems,
                                key = { _, item -> item.song.id }
                            ) { index, item ->
                                val song = item.song
                                val artistName = item.artistName ?: "Unknown Artist"
                                val fallbackAsset = "file:///android_asset/album_placeholder.svg"
                                val imageSource = if (!item.imageUrl.isNullOrBlank()) item.imageUrl else fallbackAsset
                                val isSongDownloaded = downloadedSongIds.contains(song.id)
                                val isPlayable = isOnline || isSongDownloaded

                                val isCurrentContextPlaying = playerState.activeContextType == "liked" &&
                                    !playerState.isPlayingPriority &&
                                    !playerState.isPlayingAutoplay
                                val isThisSongActive = isCurrentContextPlaying && playerState.currentTrack?.song?.id == song.id

                                val rowBackground by animateColorAsState(
                                    targetValue = if (isThisSongActive) Color(0xFF9333EA).copy(alpha = 0.16f) else Color.Transparent,
                                    animationSpec = tween(250),
                                    label = "likedRowBg"
                                )
                                val titleColor by animateColorAsState(
                                    targetValue = if (isThisSongActive) Color(0xFFC084FC) else MaterialTheme.colorScheme.onBackground,
                                    animationSpec = tween(250),
                                    label = "likedTitleColor"
                                )

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .animateItem()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(rowBackground)
                                        .alpha(if (isPlayable) 1f else 0.45f)
                                        .combinedClickable(
                                            onClick = {
                                                if (!isPlayable) {
                                                    android.widget.Toast.makeText(appContext, "Connect to the internet to stream this song", android.widget.Toast.LENGTH_SHORT).show()
                                                    return@combinedClickable
                                                }
                                                AudioPlayerManager.playQueue(
                                                    tracks = songsList,
                                                    startIndex = index,
                                                    context = appContext,
                                                    contextTitle = "Liked Songs",
                                                    contextId = "liked-songs",
                                                    contextType = "liked"
                                                )
                                            },
                                            onLongClick = {
                                                selectedLikedItem = item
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
                }
            }
        }

        // --- DETERMINISTIC COLLECTION DOWNLOAD DIALOG ---
        val allSongs = remember(uiState.songs) { uiState.songs.map { it.song } }
        val missingCount = remember(allSongs, downloadedSongIds) {
            allSongs.count { !DownloadManager.isSongDownloaded(it.id) }
        }

        CollectionDownloadDialog(
            dialogType = activeDialogType,
            collectionTitle = "Liked Songs",
            totalSongsCount = allSongs.size,
            missingSongsCount = missingCount,
            onDismiss = { activeDialogType = null },
            onDownloadConfirm = {
                DownloadManager.toggleParentDownload(
                    parentType = "liked",
                    parentId = "liked",
                    songs = allSongs
                )
            },
            onPauseDownload = {
                DownloadManager.pauseCollectionDownload("liked", "liked")
            },
            onResumeDownload = {
                if (!com.musebuzz.app.data.local.NetworkMonitor.isCurrentlyOnline()) {
                    android.widget.Toast.makeText(appContext, "You are offline. Connect to internet to resume.", android.widget.Toast.LENGTH_SHORT).show()
                } else if (com.musebuzz.app.data.local.NetworkMonitor.isCurrentlyCellular() && !com.musebuzz.app.data.local.NetworkMonitor.isCellularDownloadsAllowed(appContext)) {
                    pendingCellularAction = DownloadManager.WifiDownloadAction.RESUME
                    showCellularDialog = true
                } else {
                    DownloadManager.resumeCollectionDownload("liked", "liked")
                }
            },
            onStopAndKeepDownloaded = {
                DownloadManager.stopAndKeepDownloaded("liked", "liked")
            },
            onCancelDownload = {
                DownloadManager.toggleParentDownload(
                    parentType = "liked",
                    parentId = "liked",
                    songs = allSongs,
                    forceRemove = true
                )
            },
            onRemoveDownload = {
                DownloadManager.toggleParentDownload(
                    parentType = "liked",
                    parentId = "liked",
                    songs = allSongs,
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
                        parentType = "liked",
                        parentId = "liked",
                        songs = allSongs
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
                    val songs = uiState.songs.map { it.song }
                    when (pendingCellularAction) {
                        DownloadManager.WifiDownloadAction.DOWNLOAD -> {
                            DownloadManager.toggleParentDownload(
                                parentType = "liked",
                                parentId = "liked",
                                songs = songs
                            )
                        }
                        DownloadManager.WifiDownloadAction.SYNC -> {
                            DownloadManager.syncCollectionDownload(
                                parentType = "liked",
                                parentId = "liked",
                                songs = songs
                            )
                        }
                        DownloadManager.WifiDownloadAction.RESUME -> {
                            DownloadManager.resumeCollectionDownload("liked", "liked")
                        }
                    }
                },
                onWaitForWifi = {
                    showCellularDialog = false
                    val songs = uiState.songs.map { it.song }
                    DownloadManager.queueForWifi(
                        parentType = "liked",
                        parentId = "liked",
                        songs = songs,
                        action = pendingCellularAction
                    )
                    android.widget.Toast.makeText(appContext, "Download will start when connected to Wi-Fi", android.widget.Toast.LENGTH_SHORT).show()
                }
            )
        }

        // --- CONTEXT MENU (SONG HOLD ACTION SHEET) ---
        if (showBottomSheet && selectedLikedItem != null) {
            val likedItem = selectedLikedItem!!
            SongActionSheet(
                song = likedItem.song,
                albumTitle = likedItem.albumTitle,
                artistName = likedItem.artistName,
                imageUrl = likedItem.imageUrl,
                artistId = likedItem.artistId,
                albumId = likedItem.song.albumId,
                playlistId = null,
                isPlaylistOwner = false,
                onDismiss = {
                    showBottomSheet = false
                    selectedLikedItem = null
                },
                onNavigateToArtist = onNavigateToArtist,
                onNavigateToAlbum = onNavigateToAlbum
            )
        }
    }
}
