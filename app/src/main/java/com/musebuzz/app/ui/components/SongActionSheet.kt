package com.musebuzz.app.ui.components

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.decode.SvgDecoder
import coil.request.ImageRequest
import com.musebuzz.app.data.LibraryManager
import com.musebuzz.app.data.LikeManager
import com.musebuzz.app.data.models.Song
import com.musebuzz.app.player.AudioPlayerManager
import com.musebuzz.app.player.AudioTrack
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongActionSheet(
    song: Song,
    albumTitle: String? = null,
    artistName: String? = null,
    imageUrl: String? = null,
    artistId: String? = null,
    albumId: String? = null,
    playlistId: String? = null,
    isPlaylistOwner: Boolean = false,
    onDismiss: () -> Unit,
    onNavigateToArtist: ((artistId: String) -> Unit)? = null,
    onNavigateToAlbum: ((albumId: String) -> Unit)? = null,
    onSongRemovedFromPlaylist: (() -> Unit)? = null,
    onRemoveFromQueue: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val likedIds by LikeManager.likedSongIds.collectAsState()
    val isLiked = likedIds.contains(song.id)

    var showAddToPlaylistSheet by remember { mutableStateOf(false) }
    var effectiveArtistId by remember(artistId) { mutableStateOf(artistId) }
    var effectiveArtistName by remember(artistName) { mutableStateOf(artistName) }

    LaunchedEffect(song.id, albumId, artistId) {
        val db = com.musebuzz.app.data.local.MuseBuzzDatabase.getInstance(context)
        if (effectiveArtistId.isNullOrBlank() && !albumId.isNullOrBlank()) {
            try {
                val localAlbum = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    db.albumDao().getAlbumById(albumId)
                }
                if (!localAlbum?.artist_id.isNullOrBlank()) {
                    effectiveArtistId = localAlbum?.artist_id
                    val localArtist = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        localAlbum.artist_id?.let { db.artistDao().getArtistById(it) }
                    }
                    if (!localArtist?.name.isNullOrBlank()) {
                        effectiveArtistName = localArtist?.name
                    }
                    return@LaunchedEffect
                }
            } catch (e: Exception) {
                // Fallback ignore
            }

            if (com.musebuzz.app.data.local.NetworkMonitor.isCurrentlyOnline()) {
                try {
                    val row = com.musebuzz.app.data.Supabase.client.from("albums")
                        .select(columns = io.github.jan.supabase.postgrest.query.Columns.raw("artist_id")) {
                            filter { eq("id", albumId) }
                        }
                        .decodeSingleOrNull<kotlinx.serialization.json.JsonObject>()
                    val fetched = row?.get("artist_id")?.let {
                        try { it.toString().trim('"') } catch (e: Exception) { null }
                    }
                    if (!fetched.isNullOrBlank()) {
                        effectiveArtistId = fetched
                    }
                } catch (e: Exception) {
                    // Fallback ignore
                }
            }
        }
    }

    val fallbackAsset = "file:///android_asset/album_placeholder.svg"
    val imageSource = if (!imageUrl.isNullOrBlank()) imageUrl else fallbackAsset

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val configuration = LocalConfiguration.current
    val maxSheetHeight = (configuration.screenHeightDp * 0.70f).dp

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF18181B),
        scrimColor = Color.Black.copy(alpha = 0.6f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxSheetHeight)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .navigationBarsPadding()
        ) {
            // Track Preview Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(imageSource)
                        .decoderFactory(SvgDecoder.Factory())
                        .crossfade(true)
                        .build(),
                    contentDescription = song.title,
                    modifier = Modifier
                        .size(52.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF27272A)),
                    contentScale = ContentScale.Crop
                )

                Spacer(modifier = Modifier.width(14.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = song.title ?: "Untitled Track",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold,
                            lineHeight = 22.sp
                        ),
                        color = Color.White
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = artistName ?: albumTitle ?: "Unknown Artist",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.Gray,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(color = Color(0xFF27272A))
            Spacer(modifier = Modifier.height(6.dp))

            // 1. Action: Like / Unlike
            ListItem(
                headlineContent = {
                    Text(
                        text = if (isLiked) "Remove from Liked Songs" else "Add to Liked Songs",
                        color = if (isLiked) Color(0xFFC084FC) else Color.White,
                        fontWeight = FontWeight.Medium
                    )
                },
                leadingContent = {
                    SleekHeartIcon(isLiked = isLiked, size = 20.dp)
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.clickable {
                    LikeManager.toggleLike(song.id, context)
                    onDismiss()
                }
            )

            // 2. Action: Add to Queue
            ListItem(
                headlineContent = { Text("Add to Queue", color = Color.White, fontWeight = FontWeight.Medium) },
                leadingContent = {
                    SleekQueueIcon(tint = Color.White, size = 20.dp)
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.clickable {
                    val track = AudioTrack(
                        song = song,
                        artistName = artistName,
                        imageUrl = imageUrl,
                        artistId = artistId,
                        albumTitle = albumTitle
                    )
                    AudioPlayerManager.addToPriorityQueue(track)
                    Toast.makeText(context, "Added to Queue", Toast.LENGTH_SHORT).show()
                    onDismiss()
                }
            )

            // 3. Action: Add to Playlist...
            ListItem(
                headlineContent = { Text("Add to Playlist...", color = Color.White, fontWeight = FontWeight.Medium) },
                leadingContent = {
                    SleekPlusIcon(tint = Color.White, size = 20.dp)
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.clickable {
                    showAddToPlaylistSheet = true
                }
            )

            // 4. Action: Remove from Queue (Only shown when opened from the Queue)
            if (onRemoveFromQueue != null) {
                ListItem(
                    headlineContent = { Text("Remove from Queue", color = Color(0xFFEF4444), fontWeight = FontWeight.Medium) },
                    leadingContent = {
                        SleekTrashIcon(tint = Color(0xFFEF4444), size = 20.dp)
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable {
                        onRemoveFromQueue()
                        onDismiss()
                    }
                )
            }

            // 4. Action: Remove from this Playlist (Only if playlistId provided and user owns it)
            if (playlistId != null && isPlaylistOwner) {
                ListItem(
                    headlineContent = { Text("Remove from this Playlist", color = Color(0xFFEF4444), fontWeight = FontWeight.Medium) },
                    leadingContent = {
                        SleekTrashIcon(tint = Color(0xFFEF4444), size = 20.dp)
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable {
                        scope.launch {
                            val success = LibraryManager.removeSongFromPlaylist(
                                playlistId = playlistId,
                                songId = song.id,
                                context = context
                            )
                            if (success) {
                                onSongRemovedFromPlaylist?.invoke()
                                onDismiss()
                            }
                        }
                    }
                )
            }

            // 5. Action: Go to Artist
            if (!effectiveArtistId.isNullOrBlank() && onNavigateToArtist != null) {
                ListItem(
                    headlineContent = { Text("View Artist", color = Color.White, fontWeight = FontWeight.Medium) },
                    leadingContent = {
                        SleekUserIcon(tint = Color.White, size = 20.dp)
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable {
                        onDismiss()
                        onNavigateToArtist(effectiveArtistId!!)
                    }
                )
            }

            // 6. Action: Go to Album
            if (!albumId.isNullOrBlank() && onNavigateToAlbum != null) {
                ListItem(
                    headlineContent = { Text("View Album", color = Color.White, fontWeight = FontWeight.Medium) },
                    leadingContent = {
                        SleekDiscIcon(tint = Color.White, size = 20.dp)
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable {
                        onDismiss()
                        onNavigateToAlbum(albumId)
                    }
                )
            }

            // 7. Action: Share Track
            ListItem(
                headlineContent = { Text("Share Track", color = Color.White, fontWeight = FontWeight.Medium) },
                leadingContent = {
                    SleekShareIcon(tint = Color.White, size = 20.dp)
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.clickable {
                    onDismiss()
                    try {
                        val shareIntent = Intent().apply {
                            action = Intent.ACTION_SEND
                            putExtra(Intent.EXTRA_TEXT, "Listen to \"${song.title}\" on MuseBuzz!")
                            type = "text/plain"
                        }
                        context.startActivity(Intent.createChooser(shareIntent, "Share Track"))
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
            )

            Spacer(modifier = Modifier.height(24.dp))
        }
    }

    if (showAddToPlaylistSheet) {
        AddToPlaylistSheet(
            songId = song.id,
            songTitle = song.title,
            onDismiss = {
                showAddToPlaylistSheet = false
                onDismiss()
            }
        )
    }
}
