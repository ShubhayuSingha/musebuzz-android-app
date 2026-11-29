package com.musebuzz.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.musebuzz.app.data.Supabase
import com.musebuzz.app.data.local.DownloadManager
import com.musebuzz.app.data.local.LocalStorageManager
import com.musebuzz.app.data.local.MuseBuzzDatabase
import com.musebuzz.app.data.local.NetworkMonitor
import com.musebuzz.app.viewmodels.AuthViewModel
import io.github.jan.supabase.auth.auth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(
    authViewModel: AuthViewModel = viewModel()
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val user = remember { Supabase.client.auth.currentUserOrNull() }
    val userMetadata = user?.userMetadata

    val fullName = userMetadata?.get("full_name")?.toString()?.replace("\"", "")
        ?: userMetadata?.get("name")?.toString()?.replace("\"", "")
        ?: "MuseBuzz User"
    val email = user?.email ?: "Signed in with Google"
    val avatarUrl = userMetadata?.get("avatar_url")?.toString()?.replace("\"", "")
        ?: userMetadata?.get("picture")?.toString()?.replace("\"", "")

    var isCellularAllowed by remember {
        mutableStateOf(NetworkMonitor.isCellularDownloadsAllowed(context))
    }

    var audioStorageText by remember { mutableStateOf("Calculating...") }
    var imageStorageText by remember { mutableStateOf("Calculating...") }
    var showClearAudioDialog by remember { mutableStateOf(false) }
    var showSignOutDialog by remember { mutableStateOf(false) }

    fun refreshStorageUsage() {
        scope.launch(Dispatchers.IO) {
            val audioBytes = LocalStorageManager.getAudioStorageBytes()
            val imageBytes = LocalStorageManager.getImageStorageBytes()

            val audioMb = String.format(java.util.Locale.US, "%.1f MB", audioBytes / (1024.0 * 1024.0))
            val imageMb = String.format(java.util.Locale.US, "%.1f MB", imageBytes / (1024.0 * 1024.0))
            withContext(Dispatchers.Main) {
                audioStorageText = audioMb
                imageStorageText = imageMb
            }
        }
    }

    LaunchedEffect(Unit) {
        refreshStorageUsage()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 24.dp)
    ) {
        // 1. Header
        Text(
            text = "Settings",
            style = MaterialTheme.typography.headlineMedium.copy(
                fontWeight = FontWeight.Bold
            ),
            color = Color.White,
            modifier = Modifier.padding(bottom = 20.dp)
        )

        // 2. User Account Card
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 24.dp),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1B24))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (!avatarUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = avatarUrl,
                        contentDescription = "Profile Photo",
                        modifier = Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .border(1.dp, Color(0xFF3F3F46), CircleShape),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF27272A)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = fullName.take(1).uppercase(),
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 20.sp
                        )
                    }
                }

                Spacer(modifier = Modifier.width(16.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = fullName,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = email,
                        color = Color(0xFFA1A1AA),
                        fontSize = 13.sp
                    )
                }
            }
        }

        // 3. Downloads & Data Section
        Text(
            text = "DOWNLOADS & DATA",
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.2.sp
            ),
            color = Color(0xFFA1A1AA),
            modifier = Modifier.padding(bottom = 8.dp, start = 4.dp)
        )

        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 24.dp),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1B24))
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = "Download over cellular",
                            color = Color.White,
                            fontWeight = FontWeight.Medium,
                            fontSize = 15.sp
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Allow automatic syncing and collection downloads over mobile data.",
                            color = Color(0xFFA1A1AA),
                            fontSize = 12.sp,
                            lineHeight = 16.sp
                        )
                    }

                    Switch(
                        checked = isCellularAllowed,
                        onCheckedChange = { checked ->
                            isCellularAllowed = checked
                            NetworkMonitor.setCellularDownloadsAllowed(checked, context)
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = Color(0xFF10B981),
                            uncheckedThumbColor = Color.LightGray,
                            uncheckedTrackColor = Color(0xFF27272A)
                        )
                    )
                }
            }
        }

        // 4. Storage Section
        Text(
            text = "STORAGE",
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.2.sp
            ),
            color = Color(0xFFA1A1AA),
            modifier = Modifier.padding(bottom = 8.dp, start = 4.dp)
        )

        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 24.dp),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1B24))
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "Downloaded Music",
                            color = Color.White,
                            fontWeight = FontWeight.Medium,
                            fontSize = 15.sp
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "Audio tracks stored for offline playback",
                            color = Color(0xFFA1A1AA),
                            fontSize = 12.sp
                        )
                    }
                    Text(
                        text = audioStorageText,
                        color = Color(0xFF10B981),
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))
                HorizontalDivider(color = Color(0xFF27272A), thickness = 1.dp)
                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "Artwork Cache",
                            color = Color.White,
                            fontWeight = FontWeight.Medium,
                            fontSize = 15.sp
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "Album & playlist covers cached while browsing",
                            color = Color(0xFFA1A1AA),
                            fontSize = 12.sp
                        )
                    }
                    Text(
                        text = imageStorageText,
                        color = Color(0xFFA1A1AA),
                        fontWeight = FontWeight.Medium,
                        fontSize = 14.sp
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                OutlinedButton(
                    onClick = { showClearAudioDialog = true },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, Color(0xFFEF4444).copy(alpha = 0.5f)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = Color(0xFFEF4444)
                    )
                ) {
                    Text(
                        text = "Clear Downloaded Music",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // 5. Account Actions (Sign Out)
        Text(
            text = "ACCOUNT ACTIONS",
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.2.sp
            ),
            color = Color(0xFFA1A1AA),
            modifier = Modifier.padding(bottom = 8.dp, start = 4.dp)
        )

        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 32.dp),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1B24))
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "Sign Out",
                    color = Color.White,
                    fontWeight = FontWeight.Medium,
                    fontSize = 15.sp
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Signing out will safely synchronize your offline changes with Supabase and clear downloaded media from this device for your privacy.",
                    color = Color(0xFFA1A1AA),
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )
                Spacer(modifier = Modifier.height(16.dp))

                Button(
                    onClick = {
                        if (!NetworkMonitor.isCurrentlyOnline()) {
                            Toast.makeText(context, "Please connect to the internet to sync changes and log out.", Toast.LENGTH_LONG).show()
                            return@Button
                        }
                        showSignOutDialog = true
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFEF4444).copy(alpha = 0.2f)
                    ),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Sign Out",
                        color = Color(0xFFEF4444),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }

    if (showClearAudioDialog) {
        AlertDialog(
            onDismissRequest = { showClearAudioDialog = false },
            title = {
                Text(text = "Clear Downloaded Music?", color = Color.White, fontWeight = FontWeight.Bold)
            },
            text = {
                Text(
                    text = "Are you sure you want to delete all downloaded audio files from this device? Your saved playlists and album artwork will remain.",
                    color = Color(0xFFA1A1AA),
                    fontSize = 14.sp
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearAudioDialog = false
                        scope.launch(Dispatchers.IO) {
                            try {
                                LocalStorageManager.clearAudioDownloads()
                                val db = MuseBuzzDatabase.getInstance(context)
                                db.songDao().markAllSongsUnDownloaded()
                                db.playlistDao().markAllPlaylistsUnDownloaded()
                                db.savedAlbumDao().markAllAlbumsUnDownloaded()
                                db.generatedPlaylistDao().markAllMixesUnDownloaded()
                                db.songDownloadDao().clearAllDownloads()
                                db.userContextSettingsDao().deleteContextSetting("downloaded:liked")
                                DownloadManager.resetOnLogout()
                                DownloadManager.refreshDownloadedParents()
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(context, "Downloaded songs cleared", Toast.LENGTH_SHORT).show()
                                }
                                refreshStorageUsage()
                            } catch (e: Exception) {
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(context, "Error clearing downloads: ${e.message}", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                ) {
                    Text("Clear", color = Color(0xFFEF4444), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearAudioDialog = false }) {
                    Text("Cancel", color = Color.White)
                }
            },
            containerColor = Color(0xFF1E1B24),
            shape = RoundedCornerShape(16.dp)
        )
    }

    if (showSignOutDialog) {
        AlertDialog(
            onDismissRequest = { showSignOutDialog = false },
            title = {
                Text(text = "Sign Out?", color = Color.White, fontWeight = FontWeight.Bold)
            },
            text = {
                Text(
                    text = "Are you sure you want to sign out? Your offline changes will be synced with Supabase and your downloaded media will be removed from this device.",
                    color = Color(0xFFA1A1AA),
                    fontSize = 14.sp
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showSignOutDialog = false
                        authViewModel.logout(context)
                    }
                ) {
                    Text("Sign Out", color = Color(0xFFEF4444), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showSignOutDialog = false }) {
                    Text("Cancel", color = Color.White)
                }
            },
            containerColor = Color(0xFF1E1B24),
            shape = RoundedCornerShape(16.dp)
        )
    }
}
