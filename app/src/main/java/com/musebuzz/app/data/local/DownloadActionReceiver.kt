package com.musebuzz.app.data.local

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

class DownloadActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val parentType = intent.getStringExtra(EXTRA_PARENT_TYPE)
        val parentId = intent.getStringExtra(EXTRA_PARENT_ID)

        Log.i(TAG, "Received download notification action: $action for $parentType:$parentId")

        when (action) {
            ACTION_PAUSE -> {
                if (!parentType.isNullOrBlank() && !parentId.isNullOrBlank()) {
                    DownloadManager.pauseCollectionDownload(parentType, parentId)
                } else {
                    DownloadManager.pauseAllDownloads()
                }
            }
            ACTION_RESUME -> {
                if (!parentType.isNullOrBlank() && !parentId.isNullOrBlank()) {
                    DownloadManager.resumeCollectionDownload(parentType, parentId)
                } else {
                    DownloadManager.resumeAllDownloads()
                }
            }
            ACTION_CANCEL -> {
                if (!parentType.isNullOrBlank() && !parentId.isNullOrBlank()) {
                    DownloadManager.cancelCollectionDownload(parentType, parentId)
                }
            }
        }
    }

    companion object {
        private const val TAG = "DownloadActionReceiver"
        const val ACTION_PAUSE = "com.musebuzz.app.ACTION_PAUSE_DOWNLOAD"
        const val ACTION_RESUME = "com.musebuzz.app.ACTION_RESUME_DOWNLOAD"
        const val ACTION_CANCEL = "com.musebuzz.app.ACTION_CANCEL_DOWNLOAD"

        const val EXTRA_PARENT_TYPE = "extra_parent_type"
        const val EXTRA_PARENT_ID = "extra_parent_id"
    }
}
