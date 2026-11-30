package com.musebuzz.app

import android.app.Application
import com.musebuzz.app.data.local.DownloadManager
import com.musebuzz.app.data.local.LocalStorageManager
import com.musebuzz.app.data.local.NetworkMonitor
import com.musebuzz.app.data.local.SyncManager

class MuseBuzzApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        LocalStorageManager.init(this)
        DownloadManager.init(this)
        SyncManager.init(this)
        NetworkMonitor.init(this)
    }
}
