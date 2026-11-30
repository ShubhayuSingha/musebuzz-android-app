package com.musebuzz.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueSheet(
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    val playerState by AudioPlayerManager.playerState.collectAsState()
    val currentTrack = playerState.currentTrack
    val bucketB = playerState.bucketB
    val bucketA = playerState.bucketA
    val autoplay = playerState.autoplay
    val isPlayingAutoplay = playerState.isPlayingAutoplay
    val isOnline by com.musebuzz.app.data.local.NetworkMonitor.isOnline.collectAsState()
    val contextTitle = playerState.activeContextTitle ?: "Queue"

    // SLICE ONLY UPCOMING TRACKS AFTER CURRENT SONG IN BUCKET A!
    val upcomingContextTracks = remember(bucketA, currentTrack, isPlayingAutoplay) {
        if (isPlayingAutoplay || currentTrack == null) emptyList()
        else {
            val activeIndex = bucketA.indexOfFirst { it.song.id == currentTrack.song.id }
            if (activeIndex != -1) {
                bucketA.drop(activeIndex + 1) // SLICES ONLY UPCOMING TRACKS!
            } else {
                bucketA.filter { it.song.id != currentTrack.song.id }
            }
        }
    }

    val upcomingAutoplayTracks = remember(autoplay, currentTrack, isPlayingAutoplay, isOnline) {
        if (!isOnline) emptyList()
        else if (isPlayingAutoplay && currentTrack != null) {
            val activeAutoIdx = autoplay.indexOfFirst { it.song.id == currentTrack.song.id }
            if (activeAutoIdx != -1) autoplay.drop(activeAutoIdx + 1) else autoplay
        } else {
            autoplay.filter { it.song.id != currentTrack?.song?.id }
        }
    }

    val dismissSmoothly = {
        scope.launch { sheetState.hide() }.invokeOnCompletion {
            onDismiss()
        }
    }

    // Light 10% Dampened Elastic Connection: Smooth scrolling with 10% bounce
    val smoothElasticScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                return if (source == NestedScrollSource.UserInput) {
                    available * 0.90f // Consumes 90% of excess boundary drag, leaving 10% for subtle elastic stretch
                } else {
                    Offset.Zero
                }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF18181B),
        scrimColor = Color.Black.copy(alpha = 0.6f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.70f) // Clamped to 70% screen height max so top handle never collides with status bar!
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .nestedScroll(smoothElasticScrollConnection)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Play Queue",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = Color.White
                )

                TextButton(onClick = { dismissSmoothly() }) {
                    Text("Close", color = Color(0xFFA855F7), fontWeight = FontWeight.Bold)
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 32.dp)
            ) {
                // --- SECTION 1: NOW PLAYING ---
                if (currentTrack != null) {
                    item {
                        Text(
                            text = "Now Playing",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = Color(0xFFD8B4FE),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFF27272A))
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val fallbackAsset = "file:///android_asset/album_placeholder.svg"
                            val imageSource = if (!currentTrack.imageUrl.isNullOrBlank()) currentTrack.imageUrl else fallbackAsset

                            AsyncImage(
                                model = ImageRequest.Builder(LocalContext.current)
                                    .data(imageSource)
                                    .decoderFactory(SvgDecoder.Factory())
                                    .crossfade(true)
                                    .build(),
                                contentDescription = currentTrack.song.title,
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0xFF18181B)),
                                contentScale = ContentScale.Crop
                            )

                            Spacer(modifier = Modifier.width(12.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = currentTrack.song.title ?: "Untitled Track",
                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                                    color = Color.White,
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

                            Text(
                                text = formatDuration(currentTrack.song.durationSeconds),
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.Gray,
                                modifier = Modifier.padding(start = 8.dp)
                            )
                        }

                        Spacer(modifier = Modifier.height(16.dp))
                    }
                }

                // --- SECTION 2: BUCKET B (PRIORITY QUEUE) ---
                if (bucketB.isNotEmpty()) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Next Up (Priority Queue)",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = Color(0xFFA855F7),
                                modifier = Modifier.padding(vertical = 8.dp)
                            )

                            TextButton(onClick = { AudioPlayerManager.clearPriorityQueue() }) {
                                Text("Clear Priority", color = Color(0xFFEF4444), fontSize = 12.sp)
                            }
                        }
                    }

                    val fallbackAsset = "file:///android_asset/album_placeholder.svg"

                    itemsIndexed(bucketB) { _, track ->
                        val imageSource = if (!track.imageUrl.isNullOrBlank()) track.imageUrl else fallbackAsset
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .padding(vertical = 6.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AsyncImage(
                                model = ImageRequest.Builder(LocalContext.current)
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

                            IconButton(onClick = { AudioPlayerManager.removeFromPriorityBucket(track.song.id) }) {
                                SleekTrashIcon(tint = Color.Gray, size = 18.dp)
                            }
                        }
                    }

                    item { Spacer(modifier = Modifier.height(16.dp)) }
                }

                // --- SECTION 3: BUCKET A (CONTEXT QUEUE - UPCOMING TRACKS ONLY) ---
                if (upcomingContextTracks.isNotEmpty()) {
                    item {
                        Text(
                            text = "Next From: $contextTitle",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = Color.White,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    }

                    val fallbackAsset = "file:///android_asset/album_placeholder.svg"

                    itemsIndexed(upcomingContextTracks) { _, track ->
                        val imageSource = if (!track.imageUrl.isNullOrBlank()) track.imageUrl else fallbackAsset
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .padding(vertical = 6.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AsyncImage(
                                model = ImageRequest.Builder(LocalContext.current)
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

                            IconButton(onClick = { AudioPlayerManager.removeFromContextBucket(track.song.id) }) {
                                SleekTrashIcon(tint = Color.Gray, size = 18.dp)
                            }
                        }
                    }

                    item { Spacer(modifier = Modifier.height(16.dp)) }
                }

                // --- SECTION 4: BUCKET C (AI AUTOPLAY QUEUE) ---
                if (upcomingAutoplayTracks.isNotEmpty()) {
                    item {
                        Text(
                            text = "Recommended Next",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = Color(0xFF06B6D4),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    }

                    val fallbackAsset = "file:///android_asset/album_placeholder.svg"

                    itemsIndexed(upcomingAutoplayTracks) { _, track ->
                        val imageSource = if (!track.imageUrl.isNullOrBlank()) track.imageUrl else fallbackAsset
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .padding(vertical = 6.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AsyncImage(
                                model = ImageRequest.Builder(LocalContext.current)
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

                            IconButton(onClick = { AudioPlayerManager.removeFromAutoplayBucket(track.song.id) }) {
                                SleekTrashIcon(tint = Color.Gray, size = 18.dp)
                            }
                        }
                    }
                }
            }
        }
    }
}
