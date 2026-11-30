package com.musebuzz.app.data.local

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object NetworkMonitor {

    private const val TAG = "NetworkMonitor"
    private const val PREFS_NAME = "musebuzz_network_prefs"
    private const val PREF_CELLULAR_DOWNLOADS = "download_over_cellular"

    private val _isOnline = MutableStateFlow(true)
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private val _isWifi = MutableStateFlow(false)
    val isWifi: StateFlow<Boolean> = _isWifi.asStateFlow()

    private val _isCellular = MutableStateFlow(false)
    val isCellular: StateFlow<Boolean> = _isCellular.asStateFlow()

    private var connectivityManager: ConnectivityManager? = null
    private var appContext: Context? = null
    @Volatile
    private var isInitialized = false

    fun isCellularDownloadsAllowed(context: Context? = appContext): Boolean {
        val ctx = context ?: appContext ?: return false
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(PREF_CELLULAR_DOWNLOADS, false)
    }

    fun setCellularDownloadsAllowed(allowed: Boolean, context: Context? = appContext) {
        val ctx = context ?: appContext ?: return
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(PREF_CELLULAR_DOWNLOADS, allowed).apply()
        if (allowed && isCurrentlyOnline()) {
            DownloadManager.resumeWifiDownloadsIfConnected()
            SyncManager.onNetworkAvailable()
        }
    }

    fun canDownloadNow(context: Context? = appContext): Boolean {
        if (!isCurrentlyOnline()) return false
        if (isCurrentlyWifi()) return true
        return isCellularDownloadsAllowed(context)
    }

    fun isConnected(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val activeNetwork = cm?.activeNetwork
            if (activeNetwork == null) {
                _isOnline.value = false
                _isWifi.value = false
                _isCellular.value = false
                false
            } else {
                val caps = cm.getNetworkCapabilities(activeNetwork)
                val connected = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
                _isOnline.value = connected
                updateNetworkTypes(caps)
                connected
            }
        } catch (_: Exception) {
            _isOnline.value
        }
    }

    fun init(context: Context) {
        if (isInitialized) return
        synchronized(this) {
            if (isInitialized) return
            isInitialized = true
        }
        val app = context.applicationContext
        appContext = app
        try {
            val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            connectivityManager = cm

            if (cm == null) {
                _isOnline.value = true
                return
            }

            // Determine initial network state safely without throwing SecurityException
            try {
                val activeNetwork = cm.activeNetwork
                if (activeNetwork == null) {
                    _isOnline.value = false
                    _isWifi.value = false
                    _isCellular.value = false
                } else {
                    val caps = cm.getNetworkCapabilities(activeNetwork)
                    val initialConnected = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
                            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    _isOnline.value = initialConnected
                    updateNetworkTypes(caps)
                }
                Log.i(TAG, "NetworkMonitor initialized. Initial connected=${_isOnline.value}, isWifi=${_isWifi.value}, isCellular=${_isCellular.value}")
            } catch (e: Exception) {
                Log.w(TAG, "Could not determine initial active network state: ${e.message}")
            }

            try {
                cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        Log.i(TAG, "Default network AVAILABLE")
                        val caps = cm.getNetworkCapabilities(network)
                        val isConnected = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
                        _isOnline.value = isConnected
                        updateNetworkTypes(caps)
                        SyncManager.onNetworkAvailable()
                    }

                    override fun onLost(network: Network) {
                        Log.i(TAG, "Default network LOST")
                        _isOnline.value = false
                        _isWifi.value = false
                        _isCellular.value = false
                    }

                    override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                        val hasInternet = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        val isValidated = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                        val isConnected = hasInternet && isValidated
                        val wasWifi = _isWifi.value
                        updateNetworkTypes(networkCapabilities)
                        val nowWifi = _isWifi.value
                        if (!wasWifi && nowWifi) {
                            Log.i(TAG, "Connected to Wi-Fi. Resuming pending Wi-Fi downloads.")
                            DownloadManager.resumeWifiDownloadsIfConnected()
                        }
                        if (_isOnline.value != isConnected) {
                            Log.i(TAG, "Network capabilities changed. isConnected=$isConnected")
                            _isOnline.value = isConnected
                            if (isConnected) {
                                SyncManager.onNetworkAvailable()
                            }
                        }
                    }
                })
            } catch (e: Exception) {
                Log.e(TAG, "Failed to register default network callback: ${e.message}", e)
                // Fallback to NetworkRequest registration if registerDefaultNetworkCallback fails
                try {
                    val request = NetworkRequest.Builder()
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .build()
                    cm.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
                        override fun onAvailable(network: Network) {
                            val caps = cm.getNetworkCapabilities(network)
                            _isOnline.value = true
                            updateNetworkTypes(caps)
                            SyncManager.onNetworkAvailable()
                        }
                        override fun onLost(network: Network) {
                            _isOnline.value = false
                            _isWifi.value = false
                            _isCellular.value = false
                        }
                    })
                } catch (fallbackEx: Exception) {
                    Log.e(TAG, "Fallback network callback registration failed: ${fallbackEx.message}")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "NetworkMonitor init failed completely: ${e.message}", e)
            _isOnline.value = true
        }
    }

    private fun updateNetworkTypes(caps: NetworkCapabilities?) {
        if (caps == null) {
            _isWifi.value = false
            _isCellular.value = false
            return
        }
        val wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        val cell = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        _isWifi.value = wifi
        _isCellular.value = cell && !wifi
    }

    fun isCurrentlyOnline(): Boolean {
        return try {
            val cm = connectivityManager ?: return _isOnline.value
            val activeNetwork = cm.activeNetwork ?: return _isOnline.value
            val caps = cm.getNetworkCapabilities(activeNetwork) ?: return _isOnline.value
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                   caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } catch (e: Exception) {
            _isOnline.value
        }
    }

    fun isCurrentlyWifi(): Boolean {
        return try {
            val cm = connectivityManager ?: return _isWifi.value
            val activeNetwork = cm.activeNetwork ?: return _isWifi.value
            val caps = cm.getNetworkCapabilities(activeNetwork) ?: return _isWifi.value
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        } catch (e: Exception) {
            _isWifi.value
        }
    }

    fun isCurrentlyCellular(): Boolean {
        return try {
            val cm = connectivityManager ?: return _isCellular.value
            val activeNetwork = cm.activeNetwork ?: return _isCellular.value
            val caps = cm.getNetworkCapabilities(activeNetwork) ?: return _isCellular.value
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) && !isCurrentlyWifi()
        } catch (e: Exception) {
            _isCellular.value
        }
    }
}
