package com.musebuzz.app.ui.screens

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import coil.decode.SvgDecoder
import coil.request.ImageRequest
import com.musebuzz.app.data.models.MediaItem
import com.musebuzz.app.data.models.MediaType
import com.musebuzz.app.ui.components.AppPullToRefresh
import com.musebuzz.app.ui.components.CreatePlaylistDialog
import com.musebuzz.app.ui.components.DeletePlaylistDialog
import com.musebuzz.app.ui.components.EditPlaylistDialog
import com.musebuzz.app.ui.components.LibraryCompactCard
import com.musebuzz.app.ui.components.LibraryListItem
import com.musebuzz.app.ui.components.LibraryMediaCard
import com.musebuzz.app.ui.components.SleekCompactGridIcon
import com.musebuzz.app.ui.components.SleekGridViewIcon
import com.musebuzz.app.ui.components.SleekListViewIcon
import com.musebuzz.app.ui.components.SleekPlusIcon
import com.musebuzz.app.ui.components.SleekSearchIcon
import com.musebuzz.app.ui.components.SleekSettingsIcon
import com.musebuzz.app.ui.components.getFallbackSvg
import com.musebuzz.app.viewmodels.AvailabilityFilter
import com.musebuzz.app.viewmodels.LibraryFilter
import com.musebuzz.app.viewmodels.LibrarySortOption
import com.musebuzz.app.viewmodels.LibraryViewModel

enum class LibraryViewMode(val label: String) {
    LARGE_GRID("Large Icons"),
    COMPACT_GRID("Small Icons"),
    LIST("List")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    onNavigateToDetail: (MediaItem) -> Unit,
    viewModel: LibraryViewModel = viewModel()
) {
    val context = LocalContext.current
    val filter by viewModel.selectedFilter.collectAsState()
    val availability by viewModel.availabilityFilter.collectAsState()
    val currentSort by viewModel.sortOption.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val displayedItems by viewModel.displayedItems.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()

    val prefs = remember(context) {
        context.getSharedPreferences("musebuzz_network_prefs", android.content.Context.MODE_PRIVATE)
    }
    var viewMode by remember {
        val saved = prefs.getString("library_view_mode", LibraryViewMode.LARGE_GRID.name)
        mutableStateOf(
            try {
                LibraryViewMode.valueOf(saved ?: LibraryViewMode.LARGE_GRID.name)
            } catch (_: Exception) {
                LibraryViewMode.LARGE_GRID
            }
        )
    }
    var viewModeDropdownExpanded by remember { mutableStateOf(false) }

    var isRefreshing by remember { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()
    var selectedItemForMenu by remember { mutableStateOf<MediaItem?>(null) }
    var showBottomSheet by remember { mutableStateOf(false) }
    var showCreatePlaylistDialog by remember { mutableStateOf(false) }
    var editingPlaylist by remember { mutableStateOf<MediaItem?>(null) }
    var deletingPlaylist by remember { mutableStateOf<MediaItem?>(null) }
    var dropdownExpanded by remember { mutableStateOf(false) }
    var sortDropdownExpanded by remember { mutableStateOf(false) }

    val activeDownloads by com.musebuzz.app.data.local.DownloadManager.activeCollections.collectAsState()
    var showQueueBottomSheet by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        com.musebuzz.app.data.local.DownloadManager.refreshActiveCollections()
    }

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
                    viewModel.loadLibraryData()
                    kotlinx.coroutines.delay(600)
                } else {
                    viewModel.loadLibraryData()
                    kotlinx.coroutines.delay(600)
                    android.widget.Toast.makeText(context, "You are offline. Showing cached library", android.widget.Toast.LENGTH_SHORT).show()
                }
                isRefreshing = false
            }
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 16.dp)
        ) {
            // Screen Title Row with Add Playlist Button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Your Library",
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontWeight = FontWeight.Bold
                    ),
                    color = Color.White
                )

                IconButton(
                    onClick = { showCreatePlaylistDialog = true },
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF27272A))
                ) {
                    SleekPlusIcon(tint = Color.White, size = 18.dp)
                }
            }

            // Search Bar
            val searchPlaceholder = if (availability == AvailabilityFilter.DOWNLOADS) {
                when (filter) {
                    LibraryFilter.ALL -> "Search in downloads..."
                    LibraryFilter.PLAYLISTS -> "Search downloaded playlists..."
                    LibraryFilter.ALBUMS -> "Search downloaded albums..."
                    LibraryFilter.ARTISTS -> "Search downloaded artists..."
                    LibraryFilter.MIXES -> "Search downloaded mixes..."
                }
            } else {
                when (filter) {
                    LibraryFilter.ALL -> "Search in library..."
                    LibraryFilter.PLAYLISTS -> "Search playlists..."
                    LibraryFilter.ALBUMS -> "Search albums..."
                    LibraryFilter.ARTISTS -> "Search artists..."
                    LibraryFilter.MIXES -> "Search mixes..."
                }
            }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { viewModel.setSearchQuery(it) },
                placeholder = {
                    Text(
                        text = searchPlaceholder,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.Gray
                    )
                },
                leadingIcon = {
                    SleekSearchIcon(tint = Color.Gray, size = 18.dp)
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        Text(
                            text = "✕",
                            color = Color.Gray,
                            modifier = Modifier
                                .clickable { viewModel.setSearchQuery("") }
                                .padding(8.dp)
                        )
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(24.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = Color(0xFF18181B).copy(alpha = 0.8f),
                    unfocusedContainerColor = Color(0xFF18181B).copy(alpha = 0.5f),
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = Color(0xFF27272A),
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .height(52.dp)
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Two Primary Pills Row: All vs Downloads + View Mode Dropdown
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AvailabilityFilter.entries.forEach { tab ->
                        val isSelected = availability == tab
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(20.dp))
                                .background(
                                    if (isSelected) Color.White
                                    else Color(0xFF18181B).copy(alpha = 0.7f)
                                )
                                .border(
                                    width = 1.dp,
                                    color = if (isSelected) Color.White else Color(0xFF27272A),
                                    shape = RoundedCornerShape(20.dp)
                                )
                                .clickable { viewModel.setAvailabilityFilter(tab) }
                                .padding(horizontal = 18.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = tab.label,
                                color = if (isSelected) Color.Black else Color(0xFFD4D4D8),
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                )
                            )
                        }
                    }
                }

                // View Mode Dropdown
                Box {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color(0xFF18181B).copy(alpha = 0.7f))
                            .border(
                                width = 1.dp,
                                color = Color(0xFF27272A),
                                shape = RoundedCornerShape(20.dp)
                            )
                            .clickable { viewModeDropdownExpanded = true }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        when (viewMode) {
                            LibraryViewMode.LARGE_GRID -> SleekGridViewIcon(tint = Color.White, size = 16.dp)
                            LibraryViewMode.COMPACT_GRID -> SleekCompactGridIcon(tint = Color.White, size = 16.dp)
                            LibraryViewMode.LIST -> SleekListViewIcon(tint = Color.White, size = 16.dp)
                        }
                        Text(
                            text = if (viewModeDropdownExpanded) "▲" else "▼",
                            color = Color.Gray,
                            fontSize = 10.sp
                        )
                    }

                    DropdownMenu(
                        expanded = viewModeDropdownExpanded,
                        onDismissRequest = { viewModeDropdownExpanded = false },
                        modifier = Modifier.background(Color(0xFF27272A))
                    ) {
                        LibraryViewMode.entries.forEach { mode ->
                            val isModeSelected = viewMode == mode
                            DropdownMenuItem(
                                leadingIcon = {
                                    when (mode) {
                                        LibraryViewMode.LARGE_GRID -> SleekGridViewIcon(
                                            tint = if (isModeSelected) MaterialTheme.colorScheme.primary else Color.White,
                                            size = 18.dp
                                        )
                                        LibraryViewMode.COMPACT_GRID -> SleekCompactGridIcon(
                                            tint = if (isModeSelected) MaterialTheme.colorScheme.primary else Color.White,
                                            size = 18.dp
                                        )
                                        LibraryViewMode.LIST -> SleekListViewIcon(
                                            tint = if (isModeSelected) MaterialTheme.colorScheme.primary else Color.White,
                                            size = 18.dp
                                        )
                                    }
                                },
                                text = {
                                    Text(
                                        text = mode.label,
                                        color = if (isModeSelected) MaterialTheme.colorScheme.primary else Color.White,
                                        fontWeight = if (isModeSelected) FontWeight.Bold else FontWeight.Normal
                                    )
                                },
                                onClick = {
                                    viewMode = mode
                                    prefs.edit().putString("library_view_mode", mode.name).apply()
                                    viewModeDropdownExpanded = false
                                },
                                trailingIcon = {
                                    if (isModeSelected) {
                                        Text(
                                            text = "✓",
                                            color = MaterialTheme.colorScheme.primary,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Category & Sort Dropdowns Row below the two pills
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // 1. Category Filter Dropdown
                Box {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (filter != LibraryFilter.ALL) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                                else Color(0xFF18181B).copy(alpha = 0.7f)
                            )
                            .border(
                                width = 1.dp,
                                color = if (filter != LibraryFilter.ALL) MaterialTheme.colorScheme.primary
                                else Color(0xFF27272A),
                                shape = RoundedCornerShape(12.dp)
                            )
                            .clickable { dropdownExpanded = true }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = if (filter == LibraryFilter.ALL) "All Types" else filter.label,
                            color = if (filter != LibraryFilter.ALL) MaterialTheme.colorScheme.primary else Color.White,
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium)
                        )
                        Text(
                            text = if (dropdownExpanded) "▲" else "▼",
                            color = if (filter != LibraryFilter.ALL) MaterialTheme.colorScheme.primary else Color.Gray,
                            fontSize = 10.sp
                        )
                    }

                    DropdownMenu(
                        expanded = dropdownExpanded,
                        onDismissRequest = { dropdownExpanded = false },
                        modifier = Modifier.background(Color(0xFF27272A))
                    ) {
                        LibraryFilter.entries.forEach { cat ->
                            val isCatSelected = filter == cat
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = if (cat == LibraryFilter.ALL) "All Types" else cat.label,
                                        color = if (isCatSelected) MaterialTheme.colorScheme.primary else Color.White,
                                        fontWeight = if (isCatSelected) FontWeight.Bold else FontWeight.Normal
                                    )
                                },
                                onClick = {
                                    viewModel.setFilter(cat)
                                    dropdownExpanded = false
                                },
                                trailingIcon = {
                                    if (isCatSelected) {
                                        Text(
                                            text = "✓",
                                            color = MaterialTheme.colorScheme.primary,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            )
                        }
                    }
                }

                // 2. Sort Option Dropdown
                Box {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (currentSort != LibrarySortOption.RECENTLY_PLAYED) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                                else Color(0xFF18181B).copy(alpha = 0.7f)
                            )
                            .border(
                                width = 1.dp,
                                color = if (currentSort != LibrarySortOption.RECENTLY_PLAYED) MaterialTheme.colorScheme.primary
                                else Color(0xFF27272A),
                                shape = RoundedCornerShape(12.dp)
                            )
                            .clickable { sortDropdownExpanded = true }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = currentSort.label,
                            color = if (currentSort != LibrarySortOption.RECENTLY_PLAYED) MaterialTheme.colorScheme.primary else Color.White,
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium)
                        )
                        Text(
                            text = if (sortDropdownExpanded) "▲" else "▼",
                            color = if (currentSort != LibrarySortOption.RECENTLY_PLAYED) MaterialTheme.colorScheme.primary else Color.Gray,
                            fontSize = 10.sp
                        )
                    }

                    DropdownMenu(
                        expanded = sortDropdownExpanded,
                        onDismissRequest = { sortDropdownExpanded = false },
                        modifier = Modifier.background(Color(0xFF27272A))
                    ) {
                        LibrarySortOption.entries.forEach { option ->
                            val isOptionSelected = currentSort == option
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = option.label,
                                        color = if (isOptionSelected) MaterialTheme.colorScheme.primary else Color.White,
                                        fontWeight = if (isOptionSelected) FontWeight.Bold else FontWeight.Normal
                                    )
                                },
                                onClick = {
                                    viewModel.setSortOption(option)
                                    sortDropdownExpanded = false
                                },
                                trailingIcon = {
                                    if (isOptionSelected) {
                                        Text(
                                            text = "✓",
                                            color = MaterialTheme.colorScheme.primary,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            )
                        }
                    }
                }

                if (filter != LibraryFilter.ALL) {
                    Text(
                        text = "Clear filter",
                        color = Color.Gray,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .clickable { viewModel.setFilter(LibraryFilter.ALL) }
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Active Downloads Hub Banner
            if (activeDownloads.isNotEmpty()) {
                val downloadingCount = activeDownloads.count { it.status == "DOWNLOADING" }
                val firstItem = activeDownloads.firstOrNull()

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { showQueueBottomSheet = true },
                    color = Color(0xFF1E1E24),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF27272A))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(
                                    if (downloadingCount > 0) Color(0xFFFBBF24).copy(alpha = 0.15f)
                                    else Color(0xFFF59E0B).copy(alpha = 0.15f)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            if (downloadingCount > 0) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = Color(0xFFFBBF24)
                                )
                            } else {
                                Text("⏸", fontSize = 14.sp, color = Color(0xFFF59E0B))
                            }
                        }

                        Spacer(modifier = Modifier.width(12.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            val bannerTitle = if (downloadingCount > 0) {
                                if (activeDownloads.size > 1) "Downloading (${downloadingCount} of ${activeDownloads.size} active)"
                                else "Downloading 1 collection"
                            } else {
                                "Downloads Paused (${activeDownloads.size})"
                            }
                            Text(
                                text = bannerTitle,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val bannerSubtitle = firstItem?.let {
                                "${it.title} • ${it.completedSongs}/${it.totalSongs} tracks"
                            } ?: "Tap to manage download queue"
                            Text(
                                text = bannerSubtitle,
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                color = Color(0xFFA1A1AA),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Spacer(modifier = Modifier.width(8.dp))

                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFF27272A))
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = "Manage ›",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = Color(0xFFFBBF24)
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
            }

            // Main Content
            if (isLoading && displayedItems.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = 80.dp),
                    contentAlignment = Alignment.TopCenter
                ) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                }
            } else if (displayedItems.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = 60.dp, start = 24.dp, end = 24.dp),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val emptyTitle = if (searchQuery.isNotBlank()) {
                            "No matching items found"
                        } else if (availability == AvailabilityFilter.DOWNLOADS) {
                            when (filter) {
                                LibraryFilter.MIXES -> "No downloaded mixes"
                                LibraryFilter.PLAYLISTS -> "No downloaded playlists"
                                LibraryFilter.ALBUMS -> "No downloaded albums"
                                LibraryFilter.ARTISTS -> "No downloaded artists"
                                LibraryFilter.ALL -> "No downloaded music"
                            }
                        } else {
                            when (filter) {
                                LibraryFilter.MIXES -> "No saved mixes yet"
                                LibraryFilter.PLAYLISTS -> "No playlists found"
                                LibraryFilter.ALBUMS -> "No albums in library"
                                LibraryFilter.ARTISTS -> "No followed artists"
                                LibraryFilter.ALL -> "Your library is empty"
                            }
                        }

                        val emptySubtitle = if (searchQuery.isNotBlank()) {
                            "Try checking the spelling or use a different search keyword."
                        } else if (availability == AvailabilityFilter.DOWNLOADS) {
                            "Downloaded music will appear here so you can listen offline."
                        } else {
                            when (filter) {
                                LibraryFilter.MIXES -> "Explore your Made For You mixes on the home page and save your favorites to your library."
                                else -> "Explore music and save playlists, albums, artists, and mixes to your library."
                            }
                        }

                        Text(
                            text = emptyTitle,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = Color.White
                        )
                        Text(
                            text = emptySubtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.Gray,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                        if (searchQuery.isNotBlank()) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Button(
                                onClick = { viewModel.setSearchQuery("") },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFF27272A),
                                    contentColor = Color.White
                                ),
                                shape = RoundedCornerShape(20.dp)
                            ) {
                                Text("Clear search", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            } else {
                val gridColumns = when (viewMode) {
                    LibraryViewMode.LARGE_GRID -> 2
                    LibraryViewMode.COMPACT_GRID -> 4
                    LibraryViewMode.LIST -> 1
                }
                val spacingH = when (viewMode) {
                    LibraryViewMode.LARGE_GRID -> 14.dp
                    LibraryViewMode.COMPACT_GRID -> 8.dp
                    LibraryViewMode.LIST -> 0.dp
                }
                val spacingV = when (viewMode) {
                    LibraryViewMode.LARGE_GRID -> 16.dp
                    LibraryViewMode.COMPACT_GRID -> 10.dp
                    LibraryViewMode.LIST -> 4.dp
                }

                LazyVerticalGrid(
                    columns = GridCells.Fixed(gridColumns),
                    horizontalArrangement = Arrangement.spacedBy(spacingH),
                    verticalArrangement = Arrangement.spacedBy(spacingV),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 130.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(
                        items = displayedItems,
                        key = { "${it.type}_${it.id}" }
                    ) { item ->
                        val isDownloaded = availability == AvailabilityFilter.DOWNLOADS ||
                                com.musebuzz.app.data.local.DownloadManager.isParentDownloaded(item.type.name.lowercase(), item.id)
                        when (viewMode) {
                            LibraryViewMode.LARGE_GRID -> {
                                LibraryMediaCard(
                                    item = item,
                                    isDownloaded = isDownloaded,
                                    onClick = { onNavigateToDetail(item) },
                                    onLongClick = {
                                        selectedItemForMenu = item
                                        showBottomSheet = true
                                    }
                                )
                            }
                            LibraryViewMode.COMPACT_GRID -> {
                                LibraryCompactCard(
                                    item = item,
                                    isDownloaded = isDownloaded,
                                    onClick = { onNavigateToDetail(item) },
                                    onLongClick = {
                                        selectedItemForMenu = item
                                        showBottomSheet = true
                                    }
                                )
                            }
                            LibraryViewMode.LIST -> {
                                LibraryListItem(
                                    item = item,
                                    isDownloaded = isDownloaded,
                                    onClick = { onNavigateToDetail(item) },
                                    onLongClick = {
                                        selectedItemForMenu = item
                                        showBottomSheet = true
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // --- CONTEXT MENU MODAL BOTTOM SHEET ON TAP & HOLD ---
    if (showBottomSheet && selectedItemForMenu != null) {
        val targetItem = selectedItemForMenu!!
        ModalBottomSheet(
            onDismissRequest = {
                showBottomSheet = false
                selectedItemForMenu = null
            },
            containerColor = Color(0xFF18181B),
            scrimColor = Color.Black.copy(alpha = 0.6f)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 16.dp)
            ) {
                // Header Thumbnail + Title
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val fallbackAsset = getFallbackSvg(targetItem.type)
                    val imageSource = if (!targetItem.imageUrl.isNullOrBlank()) targetItem.imageUrl else fallbackAsset

                    AsyncImage(
                        model = ImageRequest.Builder(context)
                            .data(imageSource)
                            .decoderFactory(SvgDecoder.Factory())
                            .crossfade(true)
                            .build(),
                        contentDescription = targetItem.title,
                        modifier = Modifier
                            .size(56.dp)
                            .clip(if (targetItem.type == MediaType.ARTIST) CircleShape else RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentScale = ContentScale.Crop
                    )

                    Spacer(modifier = Modifier.width(16.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = targetItem.title,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = targetItem.subtitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.Gray,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
                HorizontalDivider(color = Color(0xFF27272A))
                Spacer(modifier = Modifier.height(8.dp))

                // Action: Play
                ListItem(
                    headlineContent = { Text("Play", color = Color.White, fontWeight = FontWeight.Medium) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable {
                        showBottomSheet = false
                        viewModel.playItem(targetItem, context)
                        selectedItemForMenu = null
                    }
                )

                // Action: Add to Queue
                ListItem(
                    headlineContent = { Text("Add to Queue", color = Color.White, fontWeight = FontWeight.Medium) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable {
                        showBottomSheet = false
                        viewModel.addItemToQueue(targetItem, context)
                        selectedItemForMenu = null
                    }
                )

                // Action: Remove / Unfollow / Delete
                when (targetItem.type) {
                    MediaType.ALBUM -> {
                        ListItem(
                            headlineContent = { Text("Remove from Library", color = Color(0xFFEF4444), fontWeight = FontWeight.Medium) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable {
                                showBottomSheet = false
                                viewModel.removeAlbum(targetItem.id, context)
                                selectedItemForMenu = null
                            }
                        )
                    }
                    MediaType.ARTIST -> {
                        ListItem(
                            headlineContent = { Text("Unfollow Artist", color = Color(0xFFEF4444), fontWeight = FontWeight.Medium) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable {
                                showBottomSheet = false
                                viewModel.unfollowArtist(targetItem.id, context)
                                selectedItemForMenu = null
                            }
                        )
                    }
                    MediaType.MIX -> {
                        ListItem(
                            headlineContent = { Text("Remove Mix from Library", color = Color(0xFFEF4444), fontWeight = FontWeight.Medium) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable {
                                showBottomSheet = false
                                viewModel.removeMix(targetItem.id, context)
                                selectedItemForMenu = null
                            }
                        )
                    }
                    MediaType.PLAYLIST -> {
                        ListItem(
                            headlineContent = { Text("Edit Playlist", color = Color.White, fontWeight = FontWeight.Medium) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable {
                                editingPlaylist = targetItem
                                showBottomSheet = false
                                selectedItemForMenu = null
                            }
                        )
                        ListItem(
                            headlineContent = { Text("Delete Playlist", color = Color(0xFFEF4444), fontWeight = FontWeight.Medium) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable {
                                deletingPlaylist = targetItem
                                showBottomSheet = false
                                selectedItemForMenu = null
                            }
                        )
                    }
                    MediaType.LIKED -> {
                        // Liked Songs can't be deleted, user manages songs inside
                    }
                }

                // Action: Share
                ListItem(
                    headlineContent = { Text("Share", color = Color.White, fontWeight = FontWeight.Medium) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable {
                        showBottomSheet = false
                        try {
                            val sendIntent = Intent().apply {
                                action = Intent.ACTION_SEND
                                putExtra(Intent.EXTRA_TEXT, "Check out \"${targetItem.title}\" on MuseBuzz!")
                                type = "text/plain"
                            }
                            context.startActivity(Intent.createChooser(sendIntent, "Share with"))
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                        selectedItemForMenu = null
                    }
                )

                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }

    if (showCreatePlaylistDialog) {
        CreatePlaylistDialog(
            onDismiss = { showCreatePlaylistDialog = false },
            onPlaylistCreated = {
                viewModel.loadLibraryData()
            }
        )
    }

    if (editingPlaylist != null) {
        EditPlaylistDialog(
            playlistId = editingPlaylist!!.id,
            initialTitle = editingPlaylist!!.title,
            initialDescription = null,
            onDismiss = { editingPlaylist = null },
            onPlaylistUpdated = { _, _ ->
                viewModel.loadLibraryData()
                editingPlaylist = null
            }
        )
    }

    if (deletingPlaylist != null) {
        DeletePlaylistDialog(
            playlistId = deletingPlaylist!!.id,
            playlistTitle = deletingPlaylist!!.title,
            onDismiss = { deletingPlaylist = null },
            onPlaylistDeleted = {
                viewModel.deletePlaylist(deletingPlaylist!!.id, context)
                deletingPlaylist = null
            }
        )
    }

    if (showQueueBottomSheet) {
        com.musebuzz.app.ui.components.DownloadQueueBottomSheet(
            onDismiss = { showQueueBottomSheet = false },
            onNavigateToCollection = { parentType, parentId ->
                val mediaType = when (parentType.lowercase()) {
                    "album" -> MediaType.ALBUM
                    "playlist" -> MediaType.PLAYLIST
                    "mix" -> MediaType.MIX
                    "artist" -> MediaType.ARTIST
                    else -> MediaType.LIKED
                }
                onNavigateToDetail(
                    MediaItem(
                        id = parentId,
                        title = "",
                        subtitle = "",
                        type = mediaType
                    )
                )
            }
        )
    }
}
