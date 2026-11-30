package com.musebuzz.app.viewmodels

import android.content.Context
import android.widget.Toast
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.musebuzz.app.BuildConfig
import com.musebuzz.app.data.Supabase
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.providers.Google
import io.github.jan.supabase.auth.providers.builtin.IDToken
import io.github.jan.supabase.auth.providers.builtin.Email
import io.github.jan.supabase.auth.status.SessionStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AuthViewModel : ViewModel() {

    val sessionStatus: StateFlow<SessionStatus> = Supabase.client.auth.sessionStatus

    var webClientId: String = BuildConfig.GOOGLE_WEB_CLIENT_ID

    fun loginWithGoogleNative(context: Context) {
        viewModelScope.launch {
            if (!com.musebuzz.app.data.local.NetworkMonitor.isConnected(context)) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        context,
                        "No internet connection. Please connect to the internet to sign in.",
                        Toast.LENGTH_LONG
                    ).show()
                }
                return@launch
            }

            try {
                // Simplified Google ID Option without custom nonce constraint
                val googleIdOption = GetGoogleIdOption.Builder()
                    .setFilterByAuthorizedAccounts(false)
                    .setServerClientId(webClientId)
                    .setAutoSelectEnabled(false)
                    .build()

                val request = GetCredentialRequest.Builder()
                    .addCredentialOption(googleIdOption)
                    .build()

                val credentialManager = CredentialManager.create(context)
                val result = credentialManager.getCredential(context, request)
                val credential = result.credential

                if (credential is CustomCredential && credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                    val googleIdTokenCredential = GoogleIdTokenCredential.createFrom(credential.data)
                    val token = googleIdTokenCredential.idToken

                    // Pass ID token to Supabase Auth directly
                    Supabase.client.auth.signInWith(IDToken) {
                        idToken = token
                        provider = Google
                    }
                }
            } catch (e: GetCredentialException) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    if (e is NoCredentialException || e.message?.contains("No credentials", ignoreCase = true) == true) {
                        Toast.makeText(
                            context,
                            "No Google account found on this device. Opening account setup...",
                            Toast.LENGTH_LONG
                        ).show()
                        try {
                            val intent = android.content.Intent(android.provider.Settings.ACTION_ADD_ACCOUNT).apply {
                                putExtra(android.provider.Settings.EXTRA_ACCOUNT_TYPES, arrayOf("com.google"))
                                flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                            }
                            context.startActivity(intent)
                        } catch (_: Exception) {
                            try {
                                val fallbackIntent = android.content.Intent("android.settings.SYNC_SETTINGS").apply {
                                    flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                                }
                                context.startActivity(fallbackIntent)
                            } catch (_: Exception) {
                                Toast.makeText(
                                    context,
                                    "Please add a Google account in Android Settings -> Accounts to sign in.",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    } else {
                        Toast.makeText(context, "Google Sign-In: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    val errorMsg = e.message ?: ""
                    val displayMsg = when {
                        errorMsg.contains("Unable to resolve host", ignoreCase = true) ||
                        errorMsg.contains("No address associated with hostname", ignoreCase = true) ||
                        errorMsg.contains("Network is unreachable", ignoreCase = true) ||
                        errorMsg.contains("Failed to connect", ignoreCase = true) ||
                        errorMsg.contains("ConnectException", ignoreCase = true) ||
                        errorMsg.contains("SocketTimeout", ignoreCase = true) -> {
                            "Unable to reach server. Please check your internet connection and try again."
                        }
                        errorMsg.contains("invalid_grant", ignoreCase = true) ||
                        errorMsg.contains("unregistered redirect_uri", ignoreCase = true) -> {
                            "Sign-in failed: Google account authorization rejected by server."
                        }
                        else -> "Sign-In Error: ${e.localizedMessage ?: errorMsg.ifBlank { "Authentication failed" }}"
                    }
                    Toast.makeText(context, displayMsg, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    fun loginWithEmail(emailInput: String, passwordInput: String) {
        viewModelScope.launch {
            try {
                Supabase.client.auth.signInWith(Email) {
                    email = emailInput
                    password = passwordInput
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun signUpWithEmail(emailInput: String, passwordInput: String) {
        viewModelScope.launch {
            try {
                Supabase.client.auth.signUpWith(Email) {
                    email = emailInput
                    password = passwordInput
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun logout(context: android.content.Context, onLoggedOut: () -> Unit = {}) {
        if (!com.musebuzz.app.data.local.NetworkMonitor.isCurrentlyOnline()) {
            android.widget.Toast.makeText(context, "Please connect to the internet to sync changes and log out.", android.widget.Toast.LENGTH_LONG).show()
            return
        }

        viewModelScope.launch {
            try {
                // 1. Immediately stop playback & clear media session
                com.musebuzz.app.player.AudioPlayerManager.resetPlaybackOnLogout()

                // 2. Flush any pending offline changes up to Supabase before wiping local DB
                try {
                    com.musebuzz.app.data.local.SyncManager.flushAll()
                } catch (e: Exception) {
                    android.util.Log.w("AuthViewModel", "Sync flush before logout error: ${e.message}")
                }

                // 3. Cancel any queued background sync/download workers before signing out
                com.musebuzz.app.data.local.PlaybackSyncWorker.cancel(context)
                com.musebuzz.app.data.local.DownloadManager.resetOnLogout()

                // 4. Revoke cloud session
                Supabase.client.auth.signOut()

                // 5. Complete Clean Slate: wipe local database, downloads, image cache, WAL outbox, and all shared prefs
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    try {
                        com.musebuzz.app.data.local.MuseBuzzDatabase.getInstance(context).clearAllTables()
                        com.musebuzz.app.data.local.LocalStorageManager.clearAllDownloads()
                        com.musebuzz.app.data.local.LocalStorageManager.clearImageCache(context)
                        com.musebuzz.app.data.local.LocalStorageManager.clearAuthPrefs(context)
                        com.musebuzz.app.data.local.PlaybackOutboxStore.clearAll(context)
                        context.getSharedPreferences("musebuzz_network_prefs", android.content.Context.MODE_PRIVATE).edit().clear().commit()
                        context.getSharedPreferences("musebuzz_player_ui", android.content.Context.MODE_PRIVATE).edit().clear().commit()
                        context.getSharedPreferences("playback_snapshot_pref", android.content.Context.MODE_PRIVATE).edit().clear().commit()
                        context.getSharedPreferences("musebuzz_lyrics_prefs", android.content.Context.MODE_PRIVATE).edit().clear().commit()
                    } catch (e: Exception) {
                        android.util.Log.e("AuthViewModel", "Error clearing local data on logout: ${e.message}", e)
                    }
                }

                android.widget.Toast.makeText(context, "Signed out successfully", android.widget.Toast.LENGTH_SHORT).show()
                onLoggedOut()
            } catch (e: Exception) {
                e.printStackTrace()
                android.widget.Toast.makeText(context, "Sign out error: ${e.message}", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }
}
