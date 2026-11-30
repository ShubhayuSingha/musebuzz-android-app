package com.musebuzz.app.ui.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.decode.SvgDecoder
import coil.request.ImageRequest
import com.musebuzz.app.player.AudioPlayerManager
import com.musebuzz.app.player.AudioTrack
import com.musebuzz.app.ui.screens.formatDuration
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun InlineQueueView(
    modifier: Modifier = Modifier,
    onNavigateToArtist: ((String) -> Unit)? = null,
    onNavigateToAlbum: ((String) -> Unit)? = null
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current

    val playerState by AudioPlayerManager.playerState.collectAsState()
    val currentTrack = playerState.currentTrack
    val isPlaying = playerState.isPlaying
    val bucketB = playerState.bucketB
    val bucketA = playerState.bucketA
    val autoplay = playerState.autoplay
    val isPlayingAutoplay = playerState.isPlayingAutoplay
    val isOnline by com.musebuzz.app.data.local.NetworkMonitor.isOnline.collectAsState()
    val contextTitle = playerState.activeContextTitle ?: "Queue"

    val fallbackAsset = "file:///android_asset/album_placeholder.svg"

    // Context menu state for queue items
    var actionSheetTrack by remember { mutableStateOf<AudioTrack?>(null) }
    var actionSheetBucketType by remember { mutableStateOf<String?>(null) } // "priority", "context", "autoplay", "now_playing"

    // Slice only upcoming tracks after current song in context bucket A
    val activeIndexInBucketA = remember(bucketA, currentTrack) {
        if (currentTrack == null) -1
        else bucketA.indexOfFirst { it.song.id == currentTrack.song.id }
    }

    val upcomingContext = remember(bucketA, activeIndexInBucketA, currentTrack, isPlayingAutoplay) {
        if (isPlayingAutoplay || currentTrack == null) {
            emptyList()
        } else if (activeIndexInBucketA != -1) {
            bucketA.drop(activeIndexInBucketA + 1)
        } else {
            bucketA.filter { it.song.id != currentTrack.song.id }
        }
    }

    val upcomingAutoplay = remember(autoplay, currentTrack, isPlayingAutoplay, isOnline) {
        if (!isOnline) {
            emptyList()
        } else if (isPlayingAutoplay && currentTrack != null) {
            val activeAutoIdx = autoplay.indexOfFirst { it.song.id == currentTrack.song.id }
            if (activeAutoIdx != -1) autoplay.drop(activeAutoIdx + 1) else autoplay
        } else {
            autoplay.filter { it.song.id != currentTrack?.song?.id }
        }
    }

    // Local snapshot lists for high-speed, zero-lag 120 FPS reordering
    val priorityTracks = remember { mutableStateListOf<AudioTrack>() }
    val contextTracks = remember { mutableStateListOf<AudioTrack>() }
    val autoplayTracks = remember { mutableStateListOf<AudioTrack>() }

    val listState = rememberLazyListState()

    // Setup high-performance Reorderable LazyList state with edge auto-scrolling
    val reorderableState = rememberReorderableLazyListState(
        lazyListState = listState,
        scrollThreshold = 56.dp
    ) { from, to ->
        val fromKey = from.key.toString()
        val toKey = to.key.toString()

        when {
            fromKey.startsWith("priority_") && toKey.startsWith("priority_") -> {
                val fromId = fromKey.removePrefix("priority_")
                val toId = toKey.removePrefix("priority_")
                val fromIdx = priorityTracks.indexOfFirst { it.song.id == fromId }
                val toIdx = priorityTracks.indexOfFirst { it.song.id == toId }
                if (fromIdx != -1 && toIdx != -1 && (fromIdx != toIdx)) {
                    priorityTracks.add(toIdx, priorityTracks.removeAt(fromIdx))
                }
            }
            fromKey.startsWith("context_") && toKey.startsWith("context_") -> {
                val fromId = fromKey.removePrefix("context_")
                val toId = toKey.removePrefix("context_")
                val fromIdx = contextTracks.indexOfFirst { it.song.id == fromId }
                val toIdx = contextTracks.indexOfFirst { it.song.id == toId }
                if (fromIdx != -1 && toIdx != -1 && (fromIdx != toIdx)) {
                    contextTracks.add(toIdx, contextTracks.removeAt(fromIdx))
                }
            }
            fromKey.startsWith("autoplay_") && toKey.startsWith("autoplay_") -> {
                val fromId = fromKey.removePrefix("autoplay_")
                val toId = toKey.removePrefix("autoplay_")
                val fromIdx = autoplayTracks.indexOfFirst { it.song.id == fromId }
                val toIdx = autoplayTracks.indexOfFirst { it.song.id == toId }
                if (fromIdx != -1 && toIdx != -1 && (fromIdx != toIdx)) {
                    autoplayTracks.add(toIdx, autoplayTracks.removeAt(fromIdx))
                }
            }
        }
    }

    val isAnyDragging = reorderableState.isAnyItemDragging

    // Synchronize local snapshot lists with global player state when NOT actively dragging
    LaunchedEffect(bucketB, isAnyDragging) {
        if (!isAnyDragging) {
            priorityTracks.clear()
            priorityTracks.addAll(bucketB)
        }
    }

    LaunchedEffect(upcomingContext, isAnyDragging) {
        if (!isAnyDragging) {
            contextTracks.clear()
            contextTracks.addAll(upcomingContext)
        }
    }

    LaunchedEffect(upcomingAutoplay, isAnyDragging) {
        if (!isAnyDragging) {
            autoplayTracks.clear()
            autoplayTracks.addAll(upcomingAutoplay)
        }
    }

    // Function to commit local changes back to AudioPlayerManager upon drag completion
    val commitChanges = rememberUpdatedState {
        AudioPlayerManager.setBucketB(priorityTracks.toList())

        val fullBucketA = AudioPlayerManager.playerState.value.bucketA
        val activeIdx = if (currentTrack != null) fullBucketA.indexOfFirst { it.song.id == currentTrack.song.id } else -1
        val history = if (activeIdx != -1) fullBucketA.take(activeIdx + 1) else emptyList()
        AudioPlayerManager.setBucketA(history + contextTracks.toList())

        val fullAutoplay = AudioPlayerManager.playerState.value.autoplay
        val activeAutoIdx = if (currentTrack != null) fullAutoplay.indexOfFirst { it.song.id == currentTrack.song.id } else -1
        val autoHistory = if (activeAutoIdx != -1) fullAutoplay.take(activeAutoIdx + 1) else emptyList()
        AudioPlayerManager.setAutoplay(if (activeAutoIdx != -1) autoHistory + autoplayTracks.toList() else autoplayTracks.toList())
    }

    // Watch for drag termination to commit clean reorders
    var wasDragging by remember { mutableStateOf(false) }
    LaunchedEffect(isAnyDragging) {
        if (wasDragging && !isAnyDragging) {
            commitChanges.value.invoke()
        }
        wasDragging = isAnyDragging
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp))
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(vertical = 8.dp, horizontal = 2.dp)
        ) {
            // ==========================================
            // 1. SECTION: NOW PLAYING
            // ==========================================
            if (currentTrack != null) {
                item(key = "header_now_playing") {
                    Text(
                        text = "NOW PLAYING",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = Color.Gray,
                        letterSpacing = 1.sp,
                        modifier = Modifier.padding(vertical = 6.dp)
                    )

                    val imageSource = if (!currentTrack.imageUrl.isNullOrBlank()) currentTrack.imageUrl else fallbackAsset

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF27272A).copy(alpha = 0.6f))
                            .border(1.dp, Color(0xFFA855F7).copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                            .combinedClickable(
                                onClick = { AudioPlayerManager.togglePlayPause() },
                                onLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    actionSheetTrack = currentTrack
                                    actionSheetBucketType = "now_playing"
                                }
                            )
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AsyncImage(
                            model = ImageRequest.Builder(context)
                                .data(imageSource)
                                .decoderFactory(SvgDecoder.Factory())
                                .crossfade(true)
                                .build(),
                            contentDescription = currentTrack.song.title,
                            modifier = Modifier
                                .size(42.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0xFF18181B)),
                            contentScale = ContentScale.Crop
                        )

                        Spacer(modifier = Modifier.width(12.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = currentTrack.song.title ?: "Untitled Track",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                color = Color(0xFFC084FC),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = currentTrack.artistName ?: "Unknown Artist",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.Gray,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        // Mini Equalizer Animation for active track
                        MiniEqualizer(
                            isPlaying = isPlaying,
                            color = Color(0xFFC084FC),
                            modifier = Modifier.padding(horizontal = 8.dp)
                        )

                        Text(
                            text = formatDuration(currentTrack.song.durationSeconds),
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.Gray,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(16.dp))
                }
            }

            // ==========================================
            // 2. SECTION: PRIORITY QUEUE (BUCKET B)
            // ==========================================
            if (priorityTracks.isNotEmpty()) {
                item(key = "header_priority") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "NEXT UP: PRIORITY QUEUE",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = Color(0xFFA855F7),
                                letterSpacing = 1.sp,
                                modifier = Modifier.padding(vertical = 6.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(Color(0xFFA855F7).copy(alpha = 0.2f))
                                    .padding(horizontal = 5.dp, vertical = 1.dp)
                            ) {
                                Text(
                                    text = priorityTracks.size.toString(),
                                    color = Color(0xFFA855F7),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        TextButton(
                            onClick = { AudioPlayerManager.clearPriorityQueue() },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text("Clear", color = Color(0xFFEF4444), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                itemsIndexed(
                    items = priorityTracks,
                    key = { _, item -> "priority_${item.song.id}" }
                ) { _, track ->
                    val itemKey = "priority_${track.song.id}"
                    ReorderableItem(
                        state = reorderableState,
                        key = itemKey
                    ) { isDraggingItem ->
                        val elevation by animateDpAsState(
                            targetValue = if (isDraggingItem) 12.dp else 0.dp,
                            label = "priorityElevation"
                        )
                        val scale by animateFloatAsState(
                            targetValue = if (isDraggingItem) 1.03f else 1.0f,
                            label = "priorityScale"
                        )

                        DismissibleQueueItem(
                            modifier = Modifier
                                .animateItem()
                                .padding(vertical = 3.dp),
                            enabled = !isDraggingItem,
                            onDismiss = {
                                priorityTracks.removeAll { it.song.id == track.song.id }
                                AudioPlayerManager.removeFromPriorityBucket(track.song.id)
                            }
                        ) {
                            QueueTrackRow(
                                track = track,
                                accentColor = Color(0xFFA855F7),
                                fallbackAsset = fallbackAsset,
                                isDragging = isDraggingItem,
                                modifier = Modifier
                                    .shadow(elevation, RoundedCornerShape(8.dp))
                                    .graphicsLayer {
                                        scaleX = scale
                                        scaleY = scale
                                    }
                                    .border(
                                        width = if (isDraggingItem) 1.5.dp else 0.dp,
                                        color = if (isDraggingItem) Color(0xFFA855F7) else Color.Transparent,
                                        shape = RoundedCornerShape(8.dp)
                                    ),
                                dragHandleModifier = Modifier.draggableHandle(
                                    onDragStarted = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    },
                                    onDragStopped = {
                                        commitChanges.value.invoke()
                                    }
                                ),
                                onRowClick = {
                                    AudioPlayerManager.playPriorityTrack(track.song.id)
                                },
                                onRowLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    actionSheetTrack = track
                                    actionSheetBucketType = "priority"
                                }
                            )
                        }
                    }
                }

                item(key = "spacer_priority") { Spacer(modifier = Modifier.height(16.dp)) }
            }

            // ==========================================
            // 3. SECTION: CONTEXT QUEUE (BUCKET A)
            // ==========================================
            if (contextTracks.isNotEmpty()) {
                item(key = "header_context") {
                    Text(
                        text = "NEXT FROM: ${contextTitle.uppercase()}",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = Color.Gray,
                        letterSpacing = 1.sp,
                        modifier = Modifier.padding(vertical = 6.dp)
                    )
                }

                itemsIndexed(
                    items = contextTracks,
                    key = { _, item -> "context_${item.song.id}" }
                ) { _, track ->
                    val itemKey = "context_${track.song.id}"
                    ReorderableItem(
                        state = reorderableState,
                        key = itemKey
                    ) { isDraggingItem ->
                        val elevation by animateDpAsState(
                            targetValue = if (isDraggingItem) 12.dp else 0.dp,
                            label = "contextElevation"
                        )
                        val scale by animateFloatAsState(
                            targetValue = if (isDraggingItem) 1.03f else 1.0f,
                            label = "contextScale"
                        )

                        DismissibleQueueItem(
                            modifier = Modifier
                                .animateItem()
                                .padding(vertical = 3.dp),
                            enabled = !isDraggingItem,
                            onDismiss = {
                                contextTracks.removeAll { it.song.id == track.song.id }
                                AudioPlayerManager.removeFromContextBucket(track.song.id)
                            }
                        ) {
                            QueueTrackRow(
                                track = track,
                                accentColor = Color(0xFFA855F7),
                                fallbackAsset = fallbackAsset,
                                isDragging = isDraggingItem,
                                modifier = Modifier
                                    .shadow(elevation, RoundedCornerShape(8.dp))
                                    .graphicsLayer {
                                        scaleX = scale
                                        scaleY = scale
                                    }
                                    .border(
                                        width = if (isDraggingItem) 1.5.dp else 0.dp,
                                        color = if (isDraggingItem) Color(0xFFA855F7) else Color.Transparent,
                                        shape = RoundedCornerShape(8.dp)
                                    ),
                                dragHandleModifier = Modifier.draggableHandle(
                                    onDragStarted = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    },
                                    onDragStopped = {
                                        commitChanges.value.invoke()
                                    }
                                ),
                                onRowClick = {
                                    AudioPlayerManager.playContextTrack(track.song.id)
                                },
                                onRowLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    actionSheetTrack = track
                                    actionSheetBucketType = "context"
                                }
                            )
                        }
                    }
                }

                item(key = "spacer_context") { Spacer(modifier = Modifier.height(16.dp)) }
            }

            // ==========================================
            // 4. SECTION: AUTOPLAY QUEUE (BUCKET C)
            // ==========================================
            if (autoplayTracks.isNotEmpty()) {
                item(key = "header_autoplay") {
                    Text(
                        text = "RECOMMENDED NEXT",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = Color(0xFF06B6D4),
                        letterSpacing = 1.sp,
                        modifier = Modifier.padding(vertical = 6.dp)
                    )
                }

                itemsIndexed(
                    items = autoplayTracks,
                    key = { _, item -> "autoplay_${item.song.id}" }
                ) { _, track ->
                    val itemKey = "autoplay_${track.song.id}"
                    ReorderableItem(
                        state = reorderableState,
                        key = itemKey
                    ) { isDraggingItem ->
                        val elevation by animateDpAsState(
                            targetValue = if (isDraggingItem) 12.dp else 0.dp,
                            label = "autoplayElevation"
                        )
                        val scale by animateFloatAsState(
                            targetValue = if (isDraggingItem) 1.03f else 1.0f,
                            label = "autoplayScale"
                        )

                        DismissibleQueueItem(
                            modifier = Modifier
                                .animateItem()
                                .padding(vertical = 3.dp),
                            enabled = !isDraggingItem,
                            onDismiss = {
                                autoplayTracks.removeAll { it.song.id == track.song.id }
                                AudioPlayerManager.removeFromAutoplayBucket(track.song.id)
                            }
                        ) {
                            QueueTrackRow(
                                track = track,
                                accentColor = Color(0xFF06B6D4),
                                fallbackAsset = fallbackAsset,
                                isDragging = isDraggingItem,
                                modifier = Modifier
                                    .shadow(elevation, RoundedCornerShape(8.dp))
                                    .graphicsLayer {
                                        scaleX = scale
                                        scaleY = scale
                                    }
                                    .border(
                                        width = if (isDraggingItem) 1.5.dp else 0.dp,
                                        color = if (isDraggingItem) Color(0xFF06B6D4) else Color.Transparent,
                                        shape = RoundedCornerShape(8.dp)
                                    ),
                                dragHandleModifier = Modifier.draggableHandle(
                                    onDragStarted = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    },
                                    onDragStopped = {
                                        commitChanges.value.invoke()
                                    }
                                ),
                                onRowClick = {
                                    AudioPlayerManager.playAutoplayTrack(track.song.id)
                                },
                                onRowLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    actionSheetTrack = track
                                    actionSheetBucketType = "autoplay"
                                }
                            )
                        }
                    }
                }
            }

            // Empty State
            if (priorityTracks.isEmpty() && contextTracks.isEmpty() && autoplayTracks.isEmpty() && currentTrack == null) {
                item(key = "empty_state") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Your play queue is empty",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.Gray
                        )
                    }
                }
            }
        }
    }

    // Modular Context Menu Bottom Sheet
    if (actionSheetTrack != null) {
        val selectedTrack = actionSheetTrack!!
        SongActionSheet(
            song = selectedTrack.song,
            albumTitle = selectedTrack.albumTitle,
            artistName = selectedTrack.artistName,
            imageUrl = selectedTrack.imageUrl,
            artistId = selectedTrack.artistId,
            albumId = selectedTrack.song.albumId,
            onDismiss = {
                actionSheetTrack = null
                actionSheetBucketType = null
            },
            onNavigateToArtist = onNavigateToArtist,
            onNavigateToAlbum = onNavigateToAlbum,
            onRemoveFromQueue = if (actionSheetBucketType != "now_playing") {
                {
                    when (actionSheetBucketType) {
                        "priority" -> {
                            priorityTracks.removeAll { it.song.id == selectedTrack.song.id }
                            AudioPlayerManager.removeFromPriorityBucket(selectedTrack.song.id)
                        }
                        "context" -> {
                            contextTracks.removeAll { it.song.id == selectedTrack.song.id }
                            AudioPlayerManager.removeFromContextBucket(selectedTrack.song.id)
                        }
                        "autoplay" -> {
                            autoplayTracks.removeAll { it.song.id == selectedTrack.song.id }
                            AudioPlayerManager.removeFromAutoplayBucket(selectedTrack.song.id)
                        }
                    }
                }
            } else null
        )
    }
}

// -----------------------------------------------------------------------------------------
// DISMISSIBLE QUEUE ITEM WRAPPER (SWIPE TO REMOVE FROM QUEUE WITH ANIMATION)
// -----------------------------------------------------------------------------------------
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DismissibleQueueItem(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val dismissState = rememberSwipeToDismissBoxState()

    LaunchedEffect(dismissState.currentValue) {
        if (dismissState.currentValue == SwipeToDismissBoxValue.StartToEnd ||
            dismissState.currentValue == SwipeToDismissBoxValue.EndToStart
        ) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            currentOnDismiss()
        }
    }

    SwipeToDismissBox(
        state = dismissState,
        modifier = modifier,
        enableDismissFromStartToEnd = enabled,
        enableDismissFromEndToStart = enabled,
        backgroundContent = {
            val direction = dismissState.dismissDirection
            val alignment = when (direction) {
                SwipeToDismissBoxValue.StartToEnd -> Alignment.CenterStart
                SwipeToDismissBoxValue.EndToStart -> Alignment.CenterEnd
                else -> Alignment.Center
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFFEF4444).copy(alpha = 0.85f))
                    .padding(horizontal = 20.dp),
                contentAlignment = alignment
            ) {
                SleekTrashIcon(tint = Color.White, size = 20.dp)
            }
        },
        content = {
            content()
        }
    )
}

// -----------------------------------------------------------------------------------------
// REUSABLE QUEUE TRACK ROW (CLEAN HORIZONTAL LAYOUT WITHOUT LEADING NUMBERS)
// -----------------------------------------------------------------------------------------
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QueueTrackRow(
    track: AudioTrack,
    accentColor: Color,
    fallbackAsset: String,
    isDragging: Boolean,
    modifier: Modifier = Modifier,
    dragHandleModifier: Modifier = Modifier,
    onRowClick: () -> Unit,
    onRowLongClick: () -> Unit
) {
    val context = LocalContext.current
    val imageSource = if (!track.imageUrl.isNullOrBlank()) track.imageUrl else fallbackAsset

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (isDragging) Color(0xFF2E1045) else Color(0xFF1A1128))
            .combinedClickable(
                onClick = onRowClick,
                onLongClick = onRowLongClick
            )
            .padding(vertical = 6.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AsyncImage(
            model = ImageRequest.Builder(context)
                .data(imageSource)
                .decoderFactory(SvgDecoder.Factory())
                .crossfade(true)
                .build(),
            contentDescription = track.song.title,
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color(0xFF27272A)),
            contentScale = ContentScale.Crop
        )

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.song.title ?: "Untitled Track",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = track.artistName ?: "Unknown Artist",
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Dedicated Touch Target Drag Handle anchored to the extreme right
        Box(
            modifier = Modifier
                .padding(start = 8.dp, end = 2.dp)
                .size(36.dp)
                .then(dragHandleModifier),
            contentAlignment = Alignment.Center
        ) {
            SleekDragHandleIcon(
                tint = if (isDragging) accentColor else Color.Gray,
                size = 18.dp
            )
        }
    }
}

// -----------------------------------------------------------------------------------------
// MINI EQUALIZER ANIMATION (FOR ACTIVE TRACK IN NOW PLAYING)
// -----------------------------------------------------------------------------------------
@Composable
private fun MiniEqualizer(
    isPlaying: Boolean,
    color: Color,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "miniEqualizer")

    val bar1 by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.95f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 450, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "bar1"
    )

    val bar2 by transition.animateFloat(
        initialValue = 0.85f,
        targetValue = 0.20f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 550, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "bar2"
    )

    val bar3 by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "bar3"
    )

    Row(
        modifier = modifier.height(16.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        listOf(bar1, bar2, bar3).forEach { frac ->
            val heightFraction = if (isPlaying) frac else 0.3f
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .fillMaxHeight(heightFraction)
                    .clip(RoundedCornerShape(1.5.dp))
                    .background(color)
            )
        }
    }
}
