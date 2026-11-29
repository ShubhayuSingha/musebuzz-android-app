package com.musebuzz.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.musebuzz.app.data.local.CollectionDownloadState
import com.musebuzz.app.data.local.DownloadStatus

enum class CollectionDialogType {
    DOWNLOAD_CONFIRM,
    DOWNLOADING_ACTIONS,
    PAUSED_ACTIONS,
    REMOVE_CONFIRM,
    SYNC_ACTIONS
}

@Composable
fun CollectionDownloadButton(
    state: CollectionDownloadState,
    status: DownloadStatus,
    missingCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(
            containerColor = when (state) {
                CollectionDownloadState.DOWNLOADING -> Color(0xFFFBBF24).copy(alpha = 0.2f)
                CollectionDownloadState.PAUSED -> Color(0xFFF59E0B).copy(alpha = 0.2f)
                CollectionDownloadState.DOWNLOADED -> Color(0xFF10B981).copy(alpha = 0.2f)
                CollectionDownloadState.SYNC_NEEDED -> Color(0xFF3B82F6).copy(alpha = 0.2f)
                CollectionDownloadState.DEFAULT -> Color(0xFF18181B)
            }
        ),
        shape = RoundedCornerShape(20.dp),
        modifier = modifier
    ) {
        when (state) {
            CollectionDownloadState.DOWNLOADING -> {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    color = Color(0xFFFBBF24),
                    strokeWidth = 2.dp
                )
                Spacer(modifier = Modifier.width(8.dp))
                val label = if (status is DownloadStatus.Syncing && status.message.isNotBlank()) {
                    status.message
                } else if (status is DownloadStatus.Progress) {
                    val pct = (status.progress * 100).toInt()
                    "Downloading ($pct%)..."
                } else {
                    "Downloading..."
                }
                Text(
                    text = label,
                    color = Color(0xFFFBBF24),
                    fontWeight = FontWeight.SemiBold
                )
            }
            CollectionDownloadState.PAUSED -> {
                Text(
                    text = "▶ Resume Download",
                    color = Color(0xFFFBBF24),
                    fontWeight = FontWeight.SemiBold
                )
            }
            CollectionDownloadState.DOWNLOADED -> {
                SleekDownloadedIcon(size = 16.dp, tint = Color(0xFF10B981))
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Downloaded",
                    color = Color(0xFF10B981),
                    fontWeight = FontWeight.SemiBold
                )
            }
            CollectionDownloadState.SYNC_NEEDED -> {
                Text(
                    text = "↻ Sync (+$missingCount)",
                    color = Color(0xFF60A5FA),
                    fontWeight = FontWeight.SemiBold
                )
            }
            CollectionDownloadState.DEFAULT -> {
                Text(
                    text = "↓ Download",
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
fun CollectionDownloadDialog(
    dialogType: CollectionDialogType?,
    collectionTitle: String,
    totalSongsCount: Int,
    missingSongsCount: Int,
    onDismiss: () -> Unit,
    onDownloadConfirm: () -> Unit,
    onPauseDownload: () -> Unit,
    onResumeDownload: () -> Unit,
    onStopAndKeepDownloaded: () -> Unit,
    onCancelDownload: () -> Unit,
    onRemoveDownload: () -> Unit,
    onSyncDownload: () -> Unit
) {
    if (dialogType == null) return

    when (dialogType) {
        CollectionDialogType.DOWNLOAD_CONFIRM -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Download Collection?", color = Color.White, fontWeight = FontWeight.Bold) },
                text = {
                    Text(
                        "Are you sure you want to download $totalSongsCount ${if (totalSongsCount == 1) "song" else "songs"} from \"$collectionTitle\" for offline listening?",
                        color = Color.LightGray
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        onDismiss()
                        onDownloadConfirm()
                    }) {
                        Text("Download", color = Color(0xFF10B981), fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) {
                        Text("Cancel", color = Color.White)
                    }
                },
                containerColor = Color(0xFF1E1B24)
            )
        }

        CollectionDialogType.DOWNLOADING_ACTIONS -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Download in Progress", color = Color.White, fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Downloading songs in \"$collectionTitle\". What would you like to do?",
                            color = Color.LightGray
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Button(
                            onClick = {
                                onDismiss()
                                onPauseDownload()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF59E0B)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Pause Download", color = Color.Black, fontWeight = FontWeight.Bold)
                        }
                        Button(
                            onClick = {
                                onDismiss()
                                onStopAndKeepDownloaded()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3B82F6)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Stop & Keep Downloaded Songs", color = Color.White, fontWeight = FontWeight.Bold)
                        }
                        Button(
                            onClick = {
                                onDismiss()
                                onCancelDownload()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Cancel & Delete All", color = Color.White, fontWeight = FontWeight.Bold)
                        }
                    }
                },
                confirmButton = {},
                dismissButton = {},
                containerColor = Color(0xFF1E1B24)
            )
        }

        CollectionDialogType.PAUSED_ACTIONS -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Download Paused", color = Color.White, fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Download is paused. $missingSongsCount ${if (missingSongsCount == 1) "song" else "songs"} remaining.",
                            color = Color.LightGray
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Button(
                            onClick = {
                                onDismiss()
                                onResumeDownload()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Resume Download", color = Color.White, fontWeight = FontWeight.Bold)
                        }
                        Button(
                            onClick = {
                                onDismiss()
                                onStopAndKeepDownloaded()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3B82F6)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Stop & Keep Downloaded Songs", color = Color.White, fontWeight = FontWeight.Bold)
                        }
                        Button(
                            onClick = {
                                onDismiss()
                                onCancelDownload()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Cancel & Delete All", color = Color.White, fontWeight = FontWeight.Bold)
                        }
                    }
                },
                confirmButton = {},
                dismissButton = {},
                containerColor = Color(0xFF1E1B24)
            )
        }

        CollectionDialogType.REMOVE_CONFIRM -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Remove from Downloads?", color = Color.White, fontWeight = FontWeight.Bold) },
                text = {
                    Text(
                        "Are you sure you want to remove \"$collectionTitle\" from downloads? Audio files will be removed from device storage.",
                        color = Color.LightGray
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        onDismiss()
                        onRemoveDownload()
                    }) {
                        Text("Remove", color = Color(0xFFEF4444), fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) {
                        Text("Cancel", color = Color.White)
                    }
                },
                containerColor = Color(0xFF1E1B24)
            )
        }

        CollectionDialogType.SYNC_ACTIONS -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Collection Updated", color = Color.White, fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "$missingSongsCount new ${if (missingSongsCount == 1) "song was" else "songs were"} added to this collection. What would you like to do?",
                            color = Color.LightGray
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Button(
                            onClick = {
                                onDismiss()
                                onSyncDownload()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3B82F6)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Sync Downloads (+$missingSongsCount)", color = Color.White, fontWeight = FontWeight.Bold)
                        }
                        Button(
                            onClick = {
                                onDismiss()
                                onRemoveDownload()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Remove from Downloads", color = Color.White, fontWeight = FontWeight.Bold)
                        }
                    }
                },
                confirmButton = {},
                dismissButton = {},
                containerColor = Color(0xFF1E1B24)
            )
        }
    }
}

@Composable
fun EmptyDownloadsView(
    message: String = "No songs downloaded yet.",
    isPaused: Boolean = false,
    onResumeDownload: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        if (isPaused && onResumeDownload != null) {
            Spacer(modifier = Modifier.height(16.dp))
            Button(
                onClick = onResumeDownload,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981)),
                shape = RoundedCornerShape(20.dp)
            ) {
                Text("▶ Resume Download", color = Color.White, fontWeight = FontWeight.Bold)
            }
        }
    }
}


@Composable
fun EmptyDownloadsView(
    isPaused: Boolean,
    onResumeClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = "No songs downloaded yet.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 15.sp,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = if (isPaused) "Downloads were paused." else "Download in progress or offline.",
                color = Color.Gray,
                fontSize = 13.sp,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(16.dp))
            Button(
                onClick = onResumeClick,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981)),
                shape = RoundedCornerShape(20.dp)
            ) {
                Text(
                    text = "Resume Download",
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}
