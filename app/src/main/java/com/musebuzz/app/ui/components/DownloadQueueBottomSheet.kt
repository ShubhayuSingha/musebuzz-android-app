package com.musebuzz.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
import coil.compose.AsyncImage
import coil.decode.SvgDecoder
import coil.request.ImageRequest
import com.musebuzz.app.data.local.ActiveCollectionProgress
import com.musebuzz.app.data.local.DownloadManager
import com.musebuzz.app.data.local.NetworkMonitor
import com.musebuzz.app.data.models.MediaType

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadQueueBottomSheet(
    onDismiss: () -> Unit,
    onNavigateToCollection: (parentType: String, parentId: String) -> Unit
) {
    val context = LocalContext.current
    val activeCollections by DownloadManager.activeCollections.collectAsState()
    val isOnline = remember { NetworkMonitor.isCurrentlyOnline() }
    val isCellularRestricted = remember {
        NetworkMonitor.isCurrentlyCellular() && !NetworkMonitor.isCellularDownloadsAllowed(context)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF18181B),
        dragHandle = {
            BottomSheetDefaults.DragHandle(
                color = Color(0xFF3F3F46)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .padding(bottom = 32.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Download Queue",
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 20.sp
                        ),
                        color = Color.White
                    )
                    if (activeCollections.isNotEmpty()) {
                        Spacer(modifier = Modifier.width(10.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFF27272A))
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "${activeCollections.size}",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = Color(0xFFFBBF24)
                            )
                        }
                    }
                }

                TextButton(
                    onClick = onDismiss,
                    colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFFA1A1AA))
                ) {
                    Text("Done", fontWeight = FontWeight.SemiBold)
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Network warnings
            if (!isOnline) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFFEF4444).copy(alpha = 0.15f))
                        .padding(12.dp)
                ) {
                    Text(
                        text = "⚠️ Network disconnected. Downloads will resume automatically when connected.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFFCA5A5)
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
            } else if (isCellularRestricted) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFFF59E0B).copy(alpha = 0.15f))
                        .padding(12.dp)
                ) {
                    Text(
                        text = "⚠️ On mobile data. Downloads paused until Wi-Fi connects (or enable cellular downloads in Settings).",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFFCD34D)
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
            }

            // Global action buttons
            if (activeCollections.isNotEmpty()) {
                val hasDownloading = activeCollections.any { it.status == "DOWNLOADING" }
                val hasPaused = activeCollections.any { it.status == "PAUSED" }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (hasPaused) {
                        Button(
                            onClick = { DownloadManager.resumeAllDownloads() },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF10B981).copy(alpha = 0.2f),
                                contentColor = Color(0xFF10B981)
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("▶ Resume All", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        }
                    }
                    if (hasDownloading) {
                        Button(
                            onClick = { DownloadManager.pauseAllDownloads() },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFFF59E0B).copy(alpha = 0.2f),
                                contentColor = Color(0xFFF59E0B)
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("⏸ Pause All", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
            }

            // Collection items list
            if (activeCollections.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "No active downloads",
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                            color = Color(0xFFA1A1AA)
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Albums and playlists downloading offline will appear here.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF71717A)
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(
                        items = activeCollections,
                        key = { "${it.parentType}_${it.parentId}" }
                    ) { item ->
                        QueueCollectionItemRow(
                            item = item,
                            onClick = {
                                onDismiss()
                                onNavigateToCollection(item.parentType, item.parentId)
                            },
                            onPause = { DownloadManager.pauseCollectionDownload(item.parentType, item.parentId) },
                            onResume = { DownloadManager.resumeCollectionDownload(item.parentType, item.parentId) },
                            onCancel = { DownloadManager.stopAndKeepDownloaded(item.parentType, item.parentId) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QueueCollectionItemRow(
    item: ActiveCollectionProgress,
    onClick: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit
) {
    val context = LocalContext.current
    val progressRatio = if (item.totalSongs > 0) {
        (item.completedSongs.toFloat() / item.totalSongs).coerceIn(0f, 1f)
    } else {
        0f
    }
    val isDownloading = item.status == "DOWNLOADING"

    val mediaType = when (item.parentType.lowercase()) {
        "album" -> MediaType.ALBUM
        "playlist" -> MediaType.PLAYLIST
        "mix" -> MediaType.MIX
        "artist" -> MediaType.ARTIST
        else -> MediaType.LIKED
    }
    val fallbackAsset = getFallbackSvg(mediaType)
    val imageSource = if (!item.imageUrl.isNullOrBlank()) item.imageUrl else fallbackAsset

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF27272A).copy(alpha = 0.5f))
            .clickable { onClick() }
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Thumbnail
        Box(
            modifier = Modifier
                .size(54.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF3F3F46))
        ) {
            AsyncImage(
                model = ImageRequest.Builder(context)
                    .data(imageSource)
                    .decoderFactory(SvgDecoder.Factory())
                    .crossfade(true)
                    .build(),
                contentDescription = item.title,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )

            // Small badge over thumbnail
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(3.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.7f))
                    .padding(2.dp)
            ) {
                if (isDownloading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(10.dp),
                        strokeWidth = 1.5.dp,
                        color = Color(0xFFFBBF24)
                    )
                } else {
                    Text(
                        text = "⏸",
                        fontSize = 8.sp,
                        color = Color(0xFFF59E0B)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        // Titles and progress bar
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(2.dp))

            val typeLabel = item.parentType.replaceFirstChar { it.uppercase() }
            val countLabel = "${item.completedSongs} of ${item.totalSongs} downloaded"
            Text(
                text = "$typeLabel • $countLabel",
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                color = if (isDownloading) Color(0xFFFBBF24) else Color(0xFFA1A1AA),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(6.dp))

            LinearProgressIndicator(
                progress = { progressRatio },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp)),
                color = if (isDownloading) Color(0xFFFBBF24) else Color(0xFFF59E0B),
                trackColor = Color(0xFF3F3F46)
            )
        }

        Spacer(modifier = Modifier.width(10.dp))

        // Action controls
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (isDownloading) {
                IconButton(
                    onClick = onPause,
                    modifier = Modifier.size(36.dp)
                ) {
                    Text(text = "⏸", fontSize = 16.sp, color = Color(0xFFF59E0B))
                }
            } else {
                IconButton(
                    onClick = onResume,
                    modifier = Modifier.size(36.dp)
                ) {
                    Text(text = "▶", fontSize = 16.sp, color = Color(0xFF10B981))
                }
            }

            IconButton(
                onClick = onCancel,
                modifier = Modifier.size(36.dp)
            ) {
                Text(text = "✕", fontSize = 14.sp, color = Color(0xFF71717A))
            }
        }
    }
}
