package com.musebuzz.app.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.decode.SvgDecoder
import coil.request.ImageRequest
import com.musebuzz.app.player.AudioPlayerManager
import com.musebuzz.app.ui.screens.formatDuration
import kotlinx.coroutines.launch

enum class PlayerViewMode {
    ARTWORK,
    QUEUE,
    LYRICS
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FullPlayerSheet(
    onDismiss: () -> Unit,
    onNavigateToArtist: ((String) -> Unit)? = null,
    onNavigateToAlbum: ((String) -> Unit)? = null
) {
    val appContext = LocalContext.current
    val likedIds by com.musebuzz.app.data.LikeManager.likedSongIds.collectAsState()

    val playerState by AudioPlayerManager.playerState.collectAsState()
    val track = playerState.currentTrack
    val song = track?.song
    val artistName = track?.artistName ?: "Unknown Artist"
    val isPlaying = playerState.isPlaying
    val positionMs = playerState.currentPositionMs
    val durationMs = playerState.durationMs

    var isSeeking by remember { mutableStateOf(false) }
    var sliderPositionMs by remember { mutableFloatStateOf(0f) }
    var showSongActionSheet by remember { mutableStateOf(false) }

    val currentPositionSec = if (isSeeking) (sliderPositionMs / 1000).toLong() else positionMs / 1000
    val totalDurationSec = durationMs / 1000

    val isShuffle = playerState.isShuffled
    val isPlayingAutoplay = playerState.isPlayingAutoplay
    val repeatMode = playerState.repeatMode

    val isLiked = song?.id != null && likedIds.contains(song.id)

    val context = LocalContext.current
    // Toggle State for Center Viewport (ARTWORK vs QUEUE vs LYRICS)
    val savedMode = remember {
        try {
            PlayerViewMode.valueOf(AudioPlayerManager.getPlayerViewMode(context))
        } catch (e: Exception) {
            PlayerViewMode.ARTWORK
        }
    }
    var activeViewMode by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(savedMode) }

    LaunchedEffect(activeViewMode) {
        AudioPlayerManager.setPlayerViewMode(activeViewMode.name, context)
    }

    val fallbackAsset = "file:///android_asset/album_placeholder.svg"
    val imageSource = if (!track?.imageUrl.isNullOrBlank()) track.imageUrl else fallbackAsset

    val coroutineScope = rememberCoroutineScope()
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val screenHeightPx = with(density) { configuration.screenHeightDp.dp.toPx() }
    val dismissThresholdPx = with(density) { 120.dp.toPx() }

    var isDragging by remember { mutableStateOf(false) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    val animOffsetY = remember { Animatable(0f) }
    var settleJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    LaunchedEffect(Unit) {
        animOffsetY.snapTo(0f)
        dragOffsetY = 0f
        isDragging = false
    }

    // Back gesture minimizes the full player directly (handled by parent BackHandler in MainScreen)

    val onDragStartedAction: suspend kotlinx.coroutines.CoroutineScope.(androidx.compose.ui.geometry.Offset) -> Unit = {
        settleJob?.cancel()
        dragOffsetY = animOffsetY.value
        isDragging = true
    }

    val draggableState = rememberDraggableState { delta ->
        dragOffsetY = (dragOffsetY + delta).coerceAtLeast(0f)
    }

    val onDragStoppedAction: suspend kotlinx.coroutines.CoroutineScope.(Float) -> Unit = { velocity ->
        val currentOffset = dragOffsetY
        settleJob = coroutineScope.launch {
            animOffsetY.snapTo(currentOffset)
            isDragging = false

            // If user flicked upward aggressively, snap back to full screen; otherwise check threshold or downward fling
            val shouldDismiss = if (velocity < -300f) {
                false
            } else {
                currentOffset > dismissThresholdPx || (velocity > 600f && currentOffset > 30f)
            }

            if (shouldDismiss) {
                animOffsetY.animateTo(
                    targetValue = screenHeightPx,
                    animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing)
                )
                onDismiss()
            } else {
                animOffsetY.animateTo(
                    targetValue = 0f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioLowBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    )
                )
                dragOffsetY = 0f
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                translationY = if (isDragging) dragOffsetY else animOffsetY.value
            }
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF2B0A4A), // Rich Purple top
                        Color(0xFF130624),
                        Color(0xFF080210)  // Deep Black bottom
                    )
                )
            )
            .draggable(
                state = draggableState,
                orientation = Orientation.Vertical,
                enabled = activeViewMode != PlayerViewMode.QUEUE,
                onDragStarted = onDragStartedAction,
                onDragStopped = onDragStoppedAction
            )
            .statusBarsPadding()
            .padding(horizontal = 24.dp, vertical = 16.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // --- TOP BAR: SLEEK DRAG HANDLE & HEADER (SWIPE DOWN OR TAP TO MINIMIZE) ---
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .draggable(
                        state = draggableState,
                        orientation = Orientation.Vertical,
                        enabled = activeViewMode == PlayerViewMode.QUEUE,
                        onDragStarted = onDragStartedAction,
                        onDragStopped = onDragStoppedAction
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        coroutineScope.launch {
                            settleJob?.cancel()
                            isDragging = false
                            animOffsetY.snapTo(0f)
                            animOffsetY.animateTo(
                                targetValue = screenHeightPx,
                                animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing)
                            )
                            onDismiss()
                        }
                    }
                    .padding(top = 2.dp, bottom = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Subtle Pill Drag Handle Bar
                Box(
                    modifier = Modifier
                        .width(38.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.35f))
                )

                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = when (activeViewMode) {
                        PlayerViewMode.ARTWORK -> "PLAYING FROM YOUR LIBRARY"
                        PlayerViewMode.QUEUE -> "CURRENT PLAY QUEUE"
                        PlayerViewMode.LYRICS -> "LYRICS"
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = Color(0xFFD8B4FE),
                    letterSpacing = 1.sp
                )
            }

            // --- CENTER VIEWPORT SWAP AREA WITH SMOOTH FLUID TRANSITIONS ---
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                AnimatedContent(
                    targetState = activeViewMode,
                    transitionSpec = {
                        (fadeIn(animationSpec = tween(280)) + scaleIn(initialScale = 0.93f, animationSpec = tween(280)))
                            .togetherWith(fadeOut(animationSpec = tween(200)) + scaleOut(targetScale = 0.96f, animationSpec = tween(200)))
                    },
                    label = "viewportTransition"
                ) { targetMode ->
                    when (targetMode) {
                        PlayerViewMode.ARTWORK -> {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                AnimatedContent(
                                    targetState = track,
                                    transitionSpec = {
                                        (fadeIn(animationSpec = tween(250)) + scaleIn(initialScale = 0.95f, animationSpec = tween(250)))
                                            .togetherWith(fadeOut(animationSpec = tween(200)) + scaleOut(targetScale = 0.98f, animationSpec = tween(200)))
                                    },
                                    label = "artworkTransition"
                                ) { currentTrack ->
                                    val currentImageSource = if (!currentTrack?.imageUrl.isNullOrBlank()) currentTrack.imageUrl else fallbackAsset
                                    AsyncImage(
                                        model = ImageRequest.Builder(LocalContext.current)
                                            .data(currentImageSource)
                                            .decoderFactory(SvgDecoder.Factory())
                                            .crossfade(true)
                                            .build(),
                                        contentDescription = currentTrack?.song?.title ?: "Album Artwork",
                                        modifier = Modifier
                                            .size(260.dp)
                                            .clip(RoundedCornerShape(16.dp))
                                            .background(Color(0xFF18181B))
                                            .pointerInput(currentTrack?.song) {
                                                detectTapGestures(
                                                    onLongPress = {
                                                        if (currentTrack?.song != null) {
                                                            showSongActionSheet = true
                                                        }
                                                    }
                                                )
                                            },
                                        contentScale = ContentScale.Crop
                                    )
                                }
                            }
                        }

                        PlayerViewMode.QUEUE -> {
                            InlineQueueView(
                                modifier = Modifier.fillMaxSize(),
                                onNavigateToArtist = onNavigateToArtist,
                                onNavigateToAlbum = onNavigateToAlbum
                            )
                        }

                        PlayerViewMode.LYRICS -> {
                            LyricsView(
                                songId = song?.id,
                                isPlaying = isPlaying,
                                onSeek = { positionMs ->
                                    AudioPlayerManager.seekTo(positionMs)
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
            }

            // --- FIXED BOTTOM CONTROLS SECTION (ALWAYS VISIBLE & ACCESSIBLE) ---
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // SONG TITLE, ARTIST NAME & HEART ICON ROW
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    AnimatedContent(
                        targetState = track,
                        transitionSpec = {
                            fadeIn(animationSpec = tween(220)).togetherWith(fadeOut(animationSpec = tween(180)))
                        },
                        label = "trackTitleTransition",
                        modifier = Modifier.weight(1f)
                    ) { currentTrack ->
                        Column {
                            Text(
                                text = currentTrack?.song?.title ?: "No Song Playing",
                                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                                color = Color.White,
                                maxLines = 1,
                                modifier = Modifier.basicMarquee(
                                    iterations = Int.MAX_VALUE,
                                    initialDelayMillis = 1500,
                                    velocity = 30.dp
                                )
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = currentTrack?.artistName ?: "Unknown Artist",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.Gray,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    IconButton(
                        onClick = {
                            if (song?.id != null) {
                                com.musebuzz.app.data.LikeManager.toggleLike(song.id, appContext)
                            }
                        }
                    ) {
                        SleekHeartIcon(
                            isLiked = isLiked,
                            size = 26.dp
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // --- PROGRESS SLIDER & TIMESTAMPS ---
                Column(modifier = Modifier.fillMaxWidth()) {
                    val totalDuration = durationMs.coerceAtLeast(1L).toFloat()
                    val progressFraction = if (isSeeking) {
                        (sliderPositionMs / totalDuration).coerceIn(0f, 1f)
                    } else {
                        (positionMs.toFloat() / totalDuration).coerceIn(0f, 1f)
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(28.dp)
                            .pointerInput(totalDuration) {
                                awaitEachGesture {
                                    val down = awaitFirstDown()
                                    isSeeking = true
                                    val downFraction = (down.position.x / size.width).coerceIn(0f, 1f)
                                    sliderPositionMs = downFraction * totalDuration

                                    val pointerId = down.id
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                        if (change.changedToUp()) {
                                            change.consume()
                                            val upFraction = (change.position.x / size.width).coerceIn(0f, 1f)
                                            AudioPlayerManager.seekTo((upFraction * totalDuration).toLong())
                                            isSeeking = false
                                            break
                                        } else if (!change.pressed) {
                                            AudioPlayerManager.seekTo(sliderPositionMs.toLong())
                                            isSeeking = false
                                            break
                                        } else {
                                            change.consume()
                                            val moveFraction = (change.position.x / size.width).coerceIn(0f, 1f)
                                            sliderPositionMs = moveFraction * totalDuration
                                        }
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        // Continuous full-width track bar (unbroken, never disappears)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(percent = 50))
                                .background(Color(0xFF3F3F46))
                        ) {
                            // Foreground filling progress
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(fraction = progressFraction)
                                    .fillMaxHeight()
                                    .background(Color(0xFFA855F7))
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = formatDuration(currentPositionSec),
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.Gray
                        )
                        Text(
                            text = formatDuration(totalDurationSec),
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.Gray
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // --- MAIN CONTROLS (SHUFFLE, PREV, PLAY/PAUSE, NEXT, REPEAT) ---
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { AudioPlayerManager.toggleShuffle() },
                        enabled = !isPlayingAutoplay
                    ) {
                        SleekShuffleIcon(
                            tint = when {
                                isPlayingAutoplay -> Color.Gray.copy(alpha = 0.35f)
                                isShuffle -> Color(0xFFA855F7)
                                else -> Color.Gray
                            },
                            size = 20.dp
                        )
                    }

                    IconButton(onClick = { AudioPlayerManager.skipToPrevious() }) {
                        SleekPreviousIcon(
                            tint = Color.White,
                            size = 24.dp
                        )
                    }

                    // Main Big Circular Play/Pause Button
                    Box(
                        modifier = Modifier
                            .size(68.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFA855F7))
                            .clickable { AudioPlayerManager.togglePlayPause() },
                        contentAlignment = Alignment.Center
                    ) {
                        if (isPlaying) {
                            SleekPauseIcon(tint = Color.White, size = 28.dp)
                        } else {
                            SleekPlayIcon(tint = Color.White, size = 28.dp)
                        }
                    }

                    IconButton(onClick = { AudioPlayerManager.skipToNext() }) {
                        SleekNextIcon(
                            tint = Color.White,
                            size = 24.dp
                        )
                    }

                    IconButton(onClick = { AudioPlayerManager.toggleRepeat() }) {
                        SleekRepeatIcon(
                            tint = if (repeatMode != com.musebuzz.app.player.RepeatMode.OFF) Color(0xFFA855F7) else Color.Gray,
                            size = 20.dp,
                            isOne = repeatMode == com.musebuzz.app.player.RepeatMode.ONE
                        )
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                // --- BOTTOM PANEL TOGGLES: QUEUE (LEFT) & LYRICS (RIGHT) 50% CLOSER TO CENTER ---
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val isQueueOpen = activeViewMode == PlayerViewMode.QUEUE
                    val isLyricsOpen = activeViewMode == PlayerViewMode.LYRICS

                    // Queue Toggle Pill
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (isQueueOpen) Color(0xFF9333EA) else Color(0xFF27272A))
                            .clickable {
                                activeViewMode = if (isQueueOpen) PlayerViewMode.ARTWORK else PlayerViewMode.QUEUE
                            }
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            SleekQueueIcon(
                                tint = if (isQueueOpen) Color.White else Color.Gray,
                                size = 18.dp
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(96.dp))

                    // Lyrics Toggle Pill
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (isLyricsOpen) Color(0xFF9333EA) else Color(0xFF27272A))
                            .clickable {
                                activeViewMode = if (isLyricsOpen) PlayerViewMode.ARTWORK else PlayerViewMode.LYRICS
                            }
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            SleekMicIcon(
                                tint = if (isLyricsOpen) Color.White else Color.Gray,
                                size = 18.dp
                            )
                        }
                    }
                }
            }
        }
    }

    if (showSongActionSheet && song != null && track != null) {
        SongActionSheet(
            song = song,
            albumTitle = track.albumTitle,
            artistName = artistName,
            imageUrl = track.imageUrl,
            artistId = track.artistId,
            albumId = song.albumId,
            onDismiss = { showSongActionSheet = false },
            onNavigateToArtist = { id ->
                showSongActionSheet = false
                onDismiss()
                onNavigateToArtist?.invoke(id)
            },
            onNavigateToAlbum = { id ->
                showSongActionSheet = false
                onDismiss()
                onNavigateToAlbum?.invoke(id)
            }
        )
    }
}
