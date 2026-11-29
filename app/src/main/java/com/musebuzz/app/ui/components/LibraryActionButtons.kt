package com.musebuzz.app.ui.components

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.musebuzz.app.data.LibraryManager
import kotlinx.coroutines.launch

@Composable
fun FollowArtistButton(
    artistId: String,
    modifier: Modifier = Modifier,
    initialIsFollowing: Boolean = false,
    onFollowToggled: ((Boolean) -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isFollowing by remember { mutableStateOf(initialIsFollowing) }
    var isLoading by remember { mutableStateOf(false) }

    LaunchedEffect(artistId) {
        isFollowing = LibraryManager.isArtistSaved(artistId)
    }

    Button(
        onClick = {
            if (isLoading) return@Button
            val nextState = !isFollowing
            isFollowing = nextState // Optimistic UI update
            onFollowToggled?.invoke(nextState)
            isLoading = true

            scope.launch {
                val success = if (nextState) {
                    LibraryManager.followArtist(artistId, context)
                } else {
                    LibraryManager.unfollowArtist(artistId, context)
                }
                isLoading = false
                if (!success) {
                    isFollowing = !nextState // Revert on failure
                    onFollowToggled?.invoke(!nextState)
                }
            }
        },
        colors = ButtonDefaults.buttonColors(
            containerColor = if (isFollowing) Color(0xFF27272A) else Color(0xFF9333EA)
        ),
        shape = RoundedCornerShape(20.dp),
        modifier = modifier
    ) {
        Text(
            text = if (isFollowing) "✓ Following" else "+ Follow",
            color = Color.White,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
fun SaveAlbumButton(
    albumId: String,
    modifier: Modifier = Modifier,
    initialIsSaved: Boolean = false,
    onSaveToggled: ((Boolean) -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isSaved by remember { mutableStateOf(initialIsSaved) }
    var isLoading by remember { mutableStateOf(false) }

    LaunchedEffect(albumId) {
        isSaved = LibraryManager.isAlbumSaved(albumId)
    }

    Button(
        onClick = {
            if (isLoading) return@Button
            val nextState = !isSaved
            isSaved = nextState // Optimistic UI update
            onSaveToggled?.invoke(nextState)
            isLoading = true

            scope.launch {
                val success = if (nextState) {
                    LibraryManager.addAlbum(albumId, context)
                } else {
                    LibraryManager.removeAlbum(albumId, context)
                }
                isLoading = false
                if (!success) {
                    isSaved = !nextState // Revert on failure
                    onSaveToggled?.invoke(!nextState)
                }
            }
        },
        colors = ButtonDefaults.buttonColors(
            containerColor = if (isSaved) MaterialTheme.colorScheme.primary else Color(0xFF27272A)
        ),
        shape = RoundedCornerShape(20.dp),
        modifier = modifier
    ) {
        Text(
            text = if (isSaved) "✓ In Library" else "+ Add to Library",
            color = Color.White,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
fun SaveMixButton(
    mixId: String,
    modifier: Modifier = Modifier,
    initialIsSaved: Boolean = false,
    onSaveToggled: ((Boolean) -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isSaved by remember { mutableStateOf(initialIsSaved) }
    var isLoading by remember { mutableStateOf(false) }

    LaunchedEffect(mixId) {
        isSaved = LibraryManager.isMixSaved(mixId)
    }

    Button(
        onClick = {
            if (isLoading) return@Button
            val nextState = !isSaved
            isSaved = nextState // Optimistic UI update
            onSaveToggled?.invoke(nextState)
            isLoading = true

            scope.launch {
                val success = if (nextState) {
                    LibraryManager.addMix(mixId, context)
                } else {
                    LibraryManager.removeMix(mixId, context)
                }
                isLoading = false
                if (!success) {
                    isSaved = !nextState // Revert on failure
                    onSaveToggled?.invoke(!nextState)
                }
            }
        },
        colors = ButtonDefaults.buttonColors(
            containerColor = if (isSaved) MaterialTheme.colorScheme.primary else Color(0xFF27272A)
        ),
        shape = RoundedCornerShape(20.dp),
        modifier = modifier
    ) {
        Text(
            text = if (isSaved) "✓ In Library" else "+ Add to Library",
            color = Color.White,
            fontWeight = FontWeight.SemiBold
        )
    }
}
