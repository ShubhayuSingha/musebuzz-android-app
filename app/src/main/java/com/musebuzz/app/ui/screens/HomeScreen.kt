package com.musebuzz.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.musebuzz.app.data.local.NetworkMonitor
import com.musebuzz.app.data.models.MediaItem
import com.musebuzz.app.player.AudioPlayerManager
import com.musebuzz.app.ui.components.AppPullToRefresh
import com.musebuzz.app.ui.components.MediaSection
import com.musebuzz.app.viewmodels.HomeViewModel

@Composable
fun HomeScreen(
    onNavigateToDetail: (MediaItem) -> Unit,
    viewModel: HomeViewModel = viewModel(
        viewModelStoreOwner = (androidx.compose.ui.platform.LocalContext.current as? androidx.activity.ComponentActivity)
            ?: checkNotNull(androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner.current)
    )
) {
    val appContext = LocalContext.current
    val userName by viewModel.userName.collectAsState()
    val jumpBackIn by viewModel.jumpBackIn.collectAsState()
    val madeForYou by viewModel.madeForYou.collectAsState()
    val yourPlaylists by viewModel.yourPlaylists.collectAsState()
    val newestAlbums by viewModel.newestAlbums.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val isOnline by NetworkMonitor.isOnline.collectAsState()
    val downloadedParents by com.musebuzz.app.data.local.DownloadManager.downloadedParents.collectAsState()

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                viewModel.refreshFromRoom()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(downloadedParents) {
        viewModel.refreshFromRoom()
    }

    var isRefreshing by remember { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()

    val greetingText = if (!userName.isNullOrBlank()) "Hello, $userName" else "Good Evening"

    AppPullToRefresh(
        isRefreshing = isRefreshing,
        onRefresh = {
            isRefreshing = true
            coroutineScope.launch {
                val currentlyOnline = NetworkMonitor.isCurrentlyOnline()
                if (currentlyOnline) {
                    try {
                        com.musebuzz.app.data.local.SyncManager.flushAll()
                    } catch (_: Exception) {}
                    viewModel.loadHomeData(force = true)
                    AudioPlayerManager.restoreSessionFromSupabase(appContext)
                    kotlinx.coroutines.delay(600)
                } else {
                    viewModel.loadHomeData(force = true)
                    kotlinx.coroutines.delay(600)
                    android.widget.Toast.makeText(appContext, "You are offline. Showing cached home", android.widget.Toast.LENGTH_SHORT).show()
                }
                isRefreshing = false
            }
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(vertical = 24.dp)
        ) {
            // Greeting Header
            Text(
                text = greetingText,
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontWeight = FontWeight.Bold
                ),
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )

            // Subtle Offline Banner
            AnimatedVisibility(
                visible = !isOnline,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF1E1B24))
                        .border(1.dp, Color(0xFF2E2A36), RoundedCornerShape(8.dp))
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "You are offline",
                        style = MaterialTheme.typography.bodySmall.copy(
                            color = Color(0xFFA1A1AA),
                            fontWeight = FontWeight.Medium
                        )
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            val isInitialLoading = isLoading && isOnline

            if (isInitialLoading) {
                com.musebuzz.app.ui.components.MediaSectionSkeleton(title = "Jump Back In")
                Spacer(modifier = Modifier.height(24.dp))
                com.musebuzz.app.ui.components.MediaSectionSkeleton(title = "Made for You")
                Spacer(modifier = Modifier.height(24.dp))
                com.musebuzz.app.ui.components.MediaSectionSkeleton(title = "Your Playlists")
                Spacer(modifier = Modifier.height(24.dp))
                com.musebuzz.app.ui.components.MediaSectionSkeleton(title = "Newest Albums")
            } else {
                // 1. Jump Back In Row
                if (jumpBackIn.isNotEmpty()) {
                    MediaSection(
                        title = "Jump Back In",
                        items = jumpBackIn,
                        onItemClick = onNavigateToDetail
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                }

                // 2. Made For You Row (AI Mixes)
                if (madeForYou.isNotEmpty()) {
                    MediaSection(
                        title = "Made for You",
                        items = madeForYou,
                        onItemClick = onNavigateToDetail
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                }

                // 3. Your Playlists Row
                if (yourPlaylists.isNotEmpty()) {
                    MediaSection(
                        title = "Your Playlists",
                        items = yourPlaylists,
                        onItemClick = onNavigateToDetail
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                }

                // 4. Newest Albums Row
                if (newestAlbums.isNotEmpty()) {
                    MediaSection(
                        title = "Newest Albums", 
                        items = newestAlbums, 
                        onItemClick = onNavigateToDetail
                    )
                }
            }

            Spacer(modifier = Modifier.height(130.dp)) // Padding for MiniPlayer
        }
    }
}
