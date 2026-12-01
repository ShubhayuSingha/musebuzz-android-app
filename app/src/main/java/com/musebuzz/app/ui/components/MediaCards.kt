package com.musebuzz.app.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.compose.SubcomposeAsyncImage
import coil.decode.SvgDecoder
import coil.request.ImageRequest
import com.musebuzz.app.data.models.MediaItem
import com.musebuzz.app.data.models.MediaType

fun getFallbackSvg(type: MediaType): String {
    return when (type) {
        MediaType.ALBUM -> "file:///android_asset/album_placeholder.svg"
        MediaType.ARTIST -> "file:///android_asset/artist_placeholder.svg"
        MediaType.PLAYLIST -> "file:///android_asset/playlist_placeholder.svg"
        MediaType.MIX -> "file:///android_asset/mix_placeholder.svg"
        MediaType.LIKED -> "file:///android_asset/liked_placeholder.svg"
    }
}

@Composable
fun AlbumPlaylistCard(item: MediaItem, onClick: (MediaItem) -> Unit) {
    val context = LocalContext.current
    val fallbackAsset = getFallbackSvg(item.type)
    val imageSource = if (!item.imageUrl.isNullOrBlank()) item.imageUrl else fallbackAsset

    val downloadedParents by com.musebuzz.app.data.local.DownloadManager.downloadedParents.collectAsState()
    val isDownloaded = remember(downloadedParents, item.type, item.id) {
        com.musebuzz.app.data.local.DownloadManager.isParentDownloaded(item.type.name.lowercase(), item.id)
    }

    Column(
        modifier = Modifier
            .width(140.dp)
            .clickable { onClick(item) }
            .padding(bottom = 8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(140.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            SubcomposeAsyncImage(
                model = ImageRequest.Builder(context)
                    .data(imageSource)
                    .decoderFactory(SvgDecoder.Factory())
                    .crossfade(true)
                    .build(),
                contentDescription = item.title,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                error = {
                    AsyncImage(
                        model = ImageRequest.Builder(context)
                            .data(fallbackAsset)
                            .decoderFactory(SvgDecoder.Factory())
                            .build(),
                        contentDescription = item.title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                }
            )

            if (isDownloaded) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.65f))
                        .padding(4.dp)
                ) {
                    SleekDownloadedIcon(size = 12.dp, tint = Color(0xFF10B981))
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = item.title,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = item.subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun ArtistCard(item: MediaItem, onClick: (MediaItem) -> Unit) {
    val context = LocalContext.current
    val fallbackAsset = getFallbackSvg(MediaType.ARTIST)
    val imageSource = if (!item.imageUrl.isNullOrBlank()) item.imageUrl else fallbackAsset

    Column(
        modifier = Modifier
            .width(140.dp)
            .clickable { onClick(item) }
            .padding(bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        SubcomposeAsyncImage(
            model = ImageRequest.Builder(context)
                .data(imageSource)
                .decoderFactory(SvgDecoder.Factory())
                .crossfade(true)
                .build(),
            contentDescription = item.title,
            modifier = Modifier
                .size(140.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentScale = ContentScale.Crop,
            error = {
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(fallbackAsset)
                        .decoderFactory(SvgDecoder.Factory())
                        .build(),
                    contentDescription = item.title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            }
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = item.title,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = item.subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LibraryMediaCard(
    item: MediaItem,
    isDownloaded: Boolean = false,
    onClick: (MediaItem) -> Unit,
    onLongClick: (MediaItem) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val fallbackAsset = getFallbackSvg(item.type)
    val imageSource = if (!item.imageUrl.isNullOrBlank()) item.imageUrl else fallbackAsset

    val downloadedParents by com.musebuzz.app.data.local.DownloadManager.downloadedParents.collectAsState()
    val effectiveDownloaded = isDownloaded || remember(downloadedParents, item.type, item.id) {
        com.musebuzz.app.data.local.DownloadManager.isParentDownloaded(item.type.name.lowercase(), item.id)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF18181B).copy(alpha = 0.6f))
            .border(
                1.dp,
                Color(0xFF27272A).copy(alpha = 0.8f),
                RoundedCornerShape(12.dp)
            )
            .combinedClickable(
                onClick = { onClick(item) },
                onLongClick = { onLongClick(item) }
            )
            .padding(10.dp),
        horizontalAlignment = if (item.type == MediaType.ARTIST) Alignment.CenterHorizontally else Alignment.Start
    ) {
        Box(modifier = Modifier.fillMaxWidth().aspectRatio(1f)) {
            SubcomposeAsyncImage(
                model = ImageRequest.Builder(context)
                    .data(imageSource)
                    .decoderFactory(SvgDecoder.Factory())
                    .crossfade(true)
                    .build(),
                contentDescription = item.title,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(if (item.type == MediaType.ARTIST) CircleShape else RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentScale = ContentScale.Crop,
                error = {
                    AsyncImage(
                        model = ImageRequest.Builder(context)
                            .data(fallbackAsset)
                            .decoderFactory(SvgDecoder.Factory())
                            .build(),
                        contentDescription = item.title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                }
            )

            if (effectiveDownloaded) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.65f))
                        .padding(4.dp)
                ) {
                    SleekDownloadedIcon(size = 12.dp, tint = Color(0xFF10B981))
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Text(
            text = item.title,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = if (item.type == MediaType.ARTIST) Modifier.fillMaxWidth() else Modifier,
            textAlign = if (item.type == MediaType.ARTIST) TextAlign.Center else TextAlign.Start
        )

        Spacer(modifier = Modifier.height(2.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            if (effectiveDownloaded && item.type != MediaType.ARTIST) {
                SleekDownloadedIcon(size = 11.dp, tint = Color(0xFF10B981))
                Spacer(modifier = Modifier.width(4.dp))
            }
            Text(
                text = item.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFFA1A1AA),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = if (item.type == MediaType.ARTIST) Modifier.fillMaxWidth() else Modifier,
                textAlign = if (item.type == MediaType.ARTIST) TextAlign.Center else TextAlign.Start
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LibraryCompactCard(
    item: MediaItem,
    isDownloaded: Boolean = false,
    onClick: (MediaItem) -> Unit,
    onLongClick: (MediaItem) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val fallbackAsset = getFallbackSvg(item.type)
    val imageSource = if (!item.imageUrl.isNullOrBlank()) item.imageUrl else fallbackAsset

    val downloadedParents by com.musebuzz.app.data.local.DownloadManager.downloadedParents.collectAsState()
    val effectiveDownloaded = isDownloaded || remember(downloadedParents, item.type, item.id) {
        com.musebuzz.app.data.local.DownloadManager.isParentDownloaded(item.type.name.lowercase(), item.id)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .combinedClickable(
                onClick = { onClick(item) },
                onLongClick = { onLongClick(item) }
            )
            .padding(4.dp),
        horizontalAlignment = if (item.type == MediaType.ARTIST) Alignment.CenterHorizontally else Alignment.Start
    ) {
        Box(modifier = Modifier.fillMaxWidth().aspectRatio(1f)) {
            AsyncImage(
                model = ImageRequest.Builder(context)
                    .data(imageSource)
                    .decoderFactory(SvgDecoder.Factory())
                    .crossfade(true)
                    .build(),
                contentDescription = item.title,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(if (item.type == MediaType.ARTIST) CircleShape else RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentScale = ContentScale.Crop
            )

            if (effectiveDownloaded) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.65f))
                        .padding(3.dp)
                ) {
                    SleekDownloadedIcon(size = 10.dp, tint = Color(0xFF10B981))
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = item.title,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 11.sp),
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = if (item.type == MediaType.ARTIST) Modifier.fillMaxWidth() else Modifier,
            textAlign = if (item.type == MediaType.ARTIST) TextAlign.Center else TextAlign.Start
        )

        Spacer(modifier = Modifier.height(1.dp))

        val badgeText = when (item.type) {
            MediaType.ALBUM -> "Album"
            MediaType.PLAYLIST -> "Playlist"
            MediaType.MIX -> "Mix"
            MediaType.ARTIST -> "Artist"
            MediaType.LIKED -> "Playlist"
        }
        Text(
            text = badgeText,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
            color = Color(0xFFA1A1AA),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = if (item.type == MediaType.ARTIST) Modifier.fillMaxWidth() else Modifier,
            textAlign = if (item.type == MediaType.ARTIST) TextAlign.Center else TextAlign.Start
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LibraryListItem(
    item: MediaItem,
    isDownloaded: Boolean = false,
    onClick: (MediaItem) -> Unit,
    onLongClick: (MediaItem) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val fallbackAsset = getFallbackSvg(item.type)
    val imageSource = if (!item.imageUrl.isNullOrBlank()) item.imageUrl else fallbackAsset

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .combinedClickable(
                onClick = { onClick(item) },
                onLongClick = { onLongClick(item) }
            )
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AsyncImage(
            model = ImageRequest.Builder(context)
                .data(imageSource)
                .decoderFactory(SvgDecoder.Factory())
                .crossfade(true)
                .build(),
            contentDescription = item.title,
            modifier = Modifier
                .size(52.dp)
                .clip(if (item.type == MediaType.ARTIST) CircleShape else RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentScale = ContentScale.Crop
        )

        Spacer(modifier = Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 15.sp),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(2.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isDownloaded) {
                    SleekDownloadedIcon(size = 13.dp, tint = Color(0xFF10B981))
                    Spacer(modifier = Modifier.width(5.dp))
                }
                Text(
                    text = item.subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = Color(0xFFA1A1AA),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

