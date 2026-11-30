package com.musebuzz.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.viewmodel.compose.viewModel
import com.musebuzz.app.data.Supabase
import com.musebuzz.app.data.local.DownloadManager
import com.musebuzz.app.data.local.LocalStorageManager
import com.musebuzz.app.data.local.NetworkMonitor
import com.musebuzz.app.data.local.PlaybackOutboxStore
import com.musebuzz.app.data.local.PlaybackSyncWorker
import com.musebuzz.app.data.local.SyncManager
import com.musebuzz.app.player.AudioPlayerManager
import com.musebuzz.app.ui.components.MusicLoader
import com.musebuzz.app.ui.screens.AuthScreen
import com.musebuzz.app.ui.screens.MainScreen
import com.musebuzz.app.ui.theme.TestTheme
import com.musebuzz.app.viewmodels.AuthViewModel
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.status.SessionStatus

class MainActivity : ComponentActivity() {
    companion object {
        val pendingDeepLink = mutableStateOf<Pair<String, String>?>(null)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDeepLinkIntent(intent)
    }

    private fun handleDeepLinkIntent(intent: android.content.Intent?) {
        val type = intent?.getStringExtra("deep_link_type")
        val id = intent?.getStringExtra("deep_link_id")
        if (!type.isNullOrBlank() && !id.isNullOrBlank()) {
            pendingDeepLink.value = type to id
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        LocalStorageManager.init(this)
        DownloadManager.init(this)
        SyncManager.init(this)
        NetworkMonitor.init(this)
        com.musebuzz.app.data.SearchManager.init(this)
        com.musebuzz.app.data.SemanticSearchManager.init(this)
        com.musebuzz.app.data.LikeManager.fetchLikedSongs(this)
        AudioPlayerManager.init(this)

        handleDeepLinkIntent(intent)

        // Request POST_NOTIFICATIONS runtime permission on Android 13+ (API 33+)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }

        setContent {
            TestTheme {
                val authViewModel: AuthViewModel = viewModel()
                val sessionStatus by authViewModel.sessionStatus.collectAsState()

                // Preserve authenticated state across background token refreshes and configuration changes
                var isAuthenticated by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
                var hasTriggeredSessionRestore by remember { mutableStateOf(false) }
                var hasTriggeredOnlineSync by remember { mutableStateOf(false) }

                LaunchedEffect(sessionStatus) {
                    val liveUser = Supabase.client.auth.currentUserOrNull()
                    val hasCachedSession = Supabase.client.auth.currentSessionOrNull() != null || liveUser != null

                    if (sessionStatus is SessionStatus.Authenticated && liveUser != null) {
                        val savedUserId = LocalStorageManager.getActiveLocalUserId(this@MainActivity)
                        if (savedUserId != null && savedUserId != liveUser.id) {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                PlaybackSyncWorker.cancel(this@MainActivity)
                                AudioPlayerManager.resetPlaybackOnLogout()
                                DownloadManager.resetOnLogout()
                                com.musebuzz.app.data.local.MuseBuzzDatabase.getInstance(this@MainActivity).clearAllTables()
                                LocalStorageManager.clearAllDownloads()
                                LocalStorageManager.clearImageCache(this@MainActivity)
                                PlaybackOutboxStore.clearAll(this@MainActivity)
                                getSharedPreferences("musebuzz_network_prefs", MODE_PRIVATE).edit().clear().commit()
                                getSharedPreferences("musebuzz_player_ui", MODE_PRIVATE).edit().clear().commit()
                                getSharedPreferences("playback_snapshot_pref", MODE_PRIVATE).edit().clear().commit()
                                getSharedPreferences("musebuzz_lyrics_prefs", MODE_PRIVATE).edit().clear().commit()
                            }
                            hasTriggeredSessionRestore = false
                            hasTriggeredOnlineSync = false
                        }
                        LocalStorageManager.setActiveLocalUserId(this@MainActivity, liveUser.id)
                    }

                    if (sessionStatus is SessionStatus.Authenticated || (hasCachedSession && !NetworkMonitor.isCurrentlyOnline())) {
                        if (!isAuthenticated) {
                            isAuthenticated = true
                        }
                        if (!hasTriggeredSessionRestore) {
                            hasTriggeredSessionRestore = true
                            DownloadManager.refreshDownloadedParents()
                            com.musebuzz.app.data.LikeManager.fetchLikedSongs(this@MainActivity)
                            AudioPlayerManager.restoreSession(this@MainActivity)
                        }
                        if (sessionStatus is SessionStatus.Authenticated && NetworkMonitor.isCurrentlyOnline() && !hasTriggeredOnlineSync) {
                            hasTriggeredOnlineSync = true
                            com.musebuzz.app.data.LikeManager.fetchLikedSongs(this@MainActivity)
                            SyncManager.triggerSync()
                        }
                    } else if (sessionStatus is SessionStatus.NotAuthenticated) {
                        if (NetworkMonitor.isCurrentlyOnline()) {
                            isAuthenticated = false
                            hasTriggeredSessionRestore = false
                            hasTriggeredOnlineSync = false
                        }
                    }
                }

                // Fallback for offline launch: If offline, proceed directly to MainScreen with cached local data
                LaunchedEffect(Unit) {
                    kotlinx.coroutines.delay(1000)
                    if (!isAuthenticated) {
                        val hasCachedSession = Supabase.client.auth.currentSessionOrNull() != null ||
                                Supabase.client.auth.currentUserOrNull() != null
                        if (hasCachedSession || !NetworkMonitor.isCurrentlyOnline()) {
                            isAuthenticated = true
                            if (!hasTriggeredSessionRestore) {
                                hasTriggeredSessionRestore = true
                                DownloadManager.refreshDownloadedParents()
                                com.musebuzz.app.data.LikeManager.fetchLikedSongs(this@MainActivity)
                                AudioPlayerManager.restoreSession(this@MainActivity)
                            }
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black)
                ) {
                    if (isAuthenticated) {
                        MainScreen()
                    } else if (sessionStatus is SessionStatus.NotAuthenticated) {
                        AuthScreen(viewModel = authViewModel)
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black),
                            contentAlignment = Alignment.Center
                        ) {
                            MusicLoader(label = "Connecting to MuseBuzz...")
                        }
                    }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        AudioPlayerManager.schedulePlaybackStateSync(immediate = true)
    }
}
