package com.musebuzz.app.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.decode.SvgDecoder
import coil.request.ImageRequest
import com.musebuzz.app.player.AudioPlayerManager
import kotlinx.coroutines.launch
import kotlin.math.abs

@Composable
fun MiniPlayer(
    onExpandPlayer: () -> Unit
) {
    val playerState by AudioPlayerManager.playerState.collectAsState()
    val track = playerState.currentTrack ?: return // Hide if no track is playing

    val isPlaying = playerState.isPlaying
    val positionMs = playerState.currentPositionMs
    val durationMs = playerState.durationMs

    val progressFraction = if (durationMs > 0) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
    val animatedProgress by animateFloatAsState(
        targetValue = progressFraction,
        animationSpec = tween(durationMillis = 200),
        label = "miniPlayerProgress"
    )

    val fallbackAsset = "file:///android_asset/album_placeholder.svg"

    val coroutineScope = rememberCoroutineScope()
    val offsetX = remember { Animatable(0f) }
    val swipeThresholdPx = with(LocalDensity.current) { 60.dp.toPx() }

    // Floating Glass Pill Card above NavigationBar - Anchored and Stationary
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = {},
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        coroutineScope.launch {
                            offsetX.snapTo(offsetX.value + dragAmount)
                        }
                    },
                    onDragEnd = {
                        coroutineScope.launch {
                            val currentOffset = offsetX.value
                            if (currentOffset < -swipeThresholdPx) {
                                // Swiped Left -> Next Track
                                offsetX.animateTo(
                                    targetValue = -300f,
                                    animationSpec = tween(120, easing = FastOutLinearInEasing)
                                )
                                AudioPlayerManager.skipToNext()
                                offsetX.snapTo(250f)
                                offsetX.animateTo(
                                    targetValue = 0f,
                                    animationSpec = spring(
                                        dampingRatio = Spring.DampingRatioLowBouncy,
                                        stiffness = Spring.StiffnessMedium
                                    )
                                )
                            } else if (currentOffset > swipeThresholdPx) {
                                // Swiped Right -> Previous Track or Reset to 0:00
                                val currentPos = AudioPlayerManager.getCurrentPositionMs()
                                if (currentPos > 3000L) {
                                    // More than 3 seconds: Reset position back to 0 without sliding text away
                                    AudioPlayerManager.seekTo(0L)
                                    offsetX.animateTo(
                                        targetValue = 0f,
                                        animationSpec = spring(
                                            dampingRatio = Spring.DampingRatioLowBouncy,
                                            stiffness = Spring.StiffnessMedium
                                        )
                                    )
                                } else {
                                    // Within 3 seconds: Go to previous song with slide animation
                                    offsetX.animateTo(
                                        targetValue = 300f,
                                        animationSpec = tween(120, easing = FastOutLinearInEasing)
                                    )
                                    AudioPlayerManager.skipToPrevious()
                                    offsetX.snapTo(-250f)
                                    offsetX.animateTo(
                                        targetValue = 0f,
                                        animationSpec = spring(
                                            dampingRatio = Spring.DampingRatioLowBouncy,
                                            stiffness = Spring.StiffnessMedium
                                        )
                                    )
                                }
                            } else {
                                offsetX.animateTo(
                                    targetValue = 0f,
                                    animationSpec = spring(
                                        dampingRatio = Spring.DampingRatioLowBouncy,
                                        stiffness = Spring.StiffnessMedium
                                    )
                                )
                            }
                        }
                    },
                    onDragCancel = {
                        coroutineScope.launch {
                            offsetX.animateTo(0f)
                        }
                    }
                )
            }
    ) {
        Surface(
            color = Color(0xF01E1A29), // Translucent Glass Surface - STAYS ANCHORED
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .shadow(8.dp, RoundedCornerShape(16.dp))
                .border(1.dp, Color(0xFF3F3F46).copy(alpha = 0.5f), RoundedCornerShape(16.dp))
                .clip(RoundedCornerShape(16.dp))
                .clickable { onExpandPlayer() }
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                // Flat Purple Progress Line at Very Top Edge of Floating Glass Card
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.5.dp)
                        .background(Color.Transparent)
                        .align(Alignment.TopStart)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(animatedProgress)
                            .background(Color(0xFFA855F7))
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Only the inner content (album art, title, artist) translates horizontally
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clipToBounds()
                            .graphicsLayer {
                                translationX = offsetX.value
                                alpha = (1f - (abs(offsetX.value) / 400f)).coerceIn(0.2f, 1f)
                            }
                    ) {
                        AnimatedContent(
                            targetState = track,
                            transitionSpec = {
                                fadeIn(animationSpec = tween(200)).togetherWith(fadeOut(animationSpec = tween(150)))
                            },
                            label = "miniPlayerContentTransition",
                            modifier = Modifier.fillMaxWidth()
                        ) { currentTrack ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val currentImageSource = if (!currentTrack.imageUrl.isNullOrBlank()) currentTrack.imageUrl else fallbackAsset

                                // Album Art Thumbnail
                                AsyncImage(
                                    model = ImageRequest.Builder(LocalContext.current)
                                        .data(currentImageSource)
                                        .decoderFactory(SvgDecoder.Factory())
                                        .crossfade(true)
                                        .build(),
                                    contentDescription = currentTrack.song.title,
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color(0xFF27272A)),
                                    contentScale = ContentScale.Crop
                                )

                                Spacer(modifier = Modifier.width(12.dp))

                                // Song Title & Artist Name
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = currentTrack.song.title ?: "Untitled Track",
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                        color = Color.White,
                                        maxLines = 1,
                                        modifier = Modifier.basicMarquee(
                                            iterations = Int.MAX_VALUE,
                                            initialDelayMillis = 1500,
                                            velocity = 25.dp
                                        )
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = currentTrack.artistName ?: "Unknown Artist",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color.Gray,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    // Play / Pause Toggle Button (Stationary on the right)
                    IconButton(onClick = { AudioPlayerManager.togglePlayPause() }) {
                        if (isPlaying) {
                            SleekPauseIcon(tint = Color.White, size = 20.dp)
                        } else {
                            SleekPlayIcon(tint = Color.White, size = 20.dp)
                        }
                    }
                }
            }
        }
    }
}
