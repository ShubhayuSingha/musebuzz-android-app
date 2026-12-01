package com.musebuzz.app.service

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import coil.Coil
import coil.request.ImageRequest
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.musebuzz.app.data.local.ImageBucket
import com.musebuzz.app.data.local.LocalStorageManager
import com.musebuzz.app.data.local.PlaybackOutboxStore
import com.musebuzz.app.player.AudioPlayerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private val bitmapLoaderScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private inner class CoilBitmapLoader(
        private val context: Context
    ) : BitmapLoader {

        override fun supportsMimeType(mimeType: String): Boolean {
            return mimeType.startsWith("image/", ignoreCase = true)
        }

        override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> {
            val future = SettableFuture.create<Bitmap>()
            bitmapLoaderScope.launch {
                try {
                    val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size)
                    if (bitmap != null) {
                        future.set(bitmap)
                    } else {
                        val fallbackBytes = AudioPlayerManager.getOrLoadFallbackArtworkBytes(context)
                        val fallbackBitmap = fallbackBytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                        if (fallbackBitmap != null) {
                            future.set(fallbackBitmap)
                        } else {
                            future.setException(IllegalStateException("Failed to decode artwork bytes"))
                        }
                    }
                } catch (e: Exception) {
                    future.setException(e)
                }
            }
            return future
        }

        override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
            val future = SettableFuture.create<Bitmap>()
            bitmapLoaderScope.launch {
                try {
                    val uriStr = uri.toString()
                    val effectiveData: Any = if (uri.scheme == "http" || uri.scheme == "https") {
                        val inferredBucket = ImageBucket.inferFromPathOrUrl(uriStr)
                        val localFile = LocalStorageManager.findExistingDownloadedImageFile(inferredBucket, uriStr)
                            ?: if (inferredBucket != ImageBucket.ALBUMS) {
                                LocalStorageManager.findExistingDownloadedImageFile(ImageBucket.ALBUMS, uriStr)
                            } else null
                        if (localFile != null) Uri.fromFile(localFile) else uri
                    } else {
                        uri
                    }

                    val request = ImageRequest.Builder(context)
                        .data(effectiveData)
                        .allowHardware(false)
                        .size(512)
                        .build()

                    val result = Coil.imageLoader(context).execute(request)
                    val drawable = result.drawable
                    var bitmap: Bitmap? = when (drawable) {
                        is BitmapDrawable -> drawable.bitmap
                        else -> drawable?.let { d ->
                            val w = d.intrinsicWidth.takeIf { it > 0 } ?: 512
                            val h = d.intrinsicHeight.takeIf { it > 0 } ?: 512
                            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bmp ->
                                val canvas = Canvas(bmp)
                                d.setBounds(0, 0, w, h)
                                d.draw(canvas)
                            }
                        }
                    }

                    if (bitmap == null) {
                        val fallbackBytes = AudioPlayerManager.getOrLoadFallbackArtworkBytes(context)
                        bitmap = fallbackBytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                    }

                    if (bitmap != null) {
                        future.set(bitmap)
                    } else {
                        future.setException(IllegalStateException("Failed to load bitmap for $uri"))
                    }
                } catch (e: Exception) {
                    val fallbackBytes = AudioPlayerManager.getOrLoadFallbackArtworkBytes(context)
                    val fallbackBitmap = fallbackBytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                    if (fallbackBitmap != null) {
                        future.set(fallbackBitmap)
                    } else {
                        future.setException(e)
                    }
                }
            }
            return future
        }
    }

    override fun onCreate() {
        super.onCreate()
        val audioAttributes = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .setUsage(C.USAGE_MEDIA)
            .build()

        val exoPlayer = ExoPlayer.Builder(this)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .build()

        val forwardingPlayer = object : ForwardingPlayer(exoPlayer) {
            override fun hasNextMediaItem(): Boolean {
                return AudioPlayerManager.hasNext()
            }

            override fun hasPreviousMediaItem(): Boolean {
                return AudioPlayerManager.hasPrevious()
            }

            override fun seekToNext() {
                AudioPlayerManager.skipToNext()
            }

            override fun seekToPrevious() {
                AudioPlayerManager.skipToPrevious()
            }

            override fun isCommandAvailable(command: Int): Boolean {
                if (command == Player.COMMAND_SEEK_TO_NEXT) return AudioPlayerManager.hasNext()
                if (command == Player.COMMAND_SEEK_TO_PREVIOUS) return AudioPlayerManager.hasPrevious()
                return super.isCommandAvailable(command)
            }

            override fun getAvailableCommands(): Player.Commands {
                return super.getAvailableCommands().buildUpon()
                    .addIf(Player.COMMAND_SEEK_TO_NEXT, AudioPlayerManager.hasNext())
                    .addIf(Player.COMMAND_SEEK_TO_PREVIOUS, AudioPlayerManager.hasPrevious())
                    .build()
            }
        }

        val sessionCallback = object : MediaSession.Callback {
            override fun onConnect(
                session: MediaSession,
                controller: MediaSession.ControllerInfo
            ): MediaSession.ConnectionResult {
                val connectionResult = super.onConnect(session, controller)
                val playerCommands = connectionResult.availablePlayerCommands.buildUpon()
                    .add(Player.COMMAND_SEEK_TO_NEXT)
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                    .add(Player.COMMAND_PLAY_PAUSE)
                    .build()
                return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                    .setAvailablePlayerCommands(playerCommands)
                    .build()
            }
        }

        val sessionActivityIntent = Intent(this, com.musebuzz.app.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val sessionActivityPendingIntent = android.app.PendingIntent.getActivity(
            this,
            1001,
            sessionActivityIntent,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
        )

        mediaSession = MediaSession.Builder(this, forwardingPlayer)
            .setSessionActivity(sessionActivityPendingIntent)
            .setCallback(sessionCallback)
            .setBitmapLoader(CoilBitmapLoader(this))
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        handledTaskRemoval = false
        return mediaSession
    }

    @Volatile
    private var handledTaskRemoval = false

    override fun onTaskRemoved(rootIntent: Intent?) {
        Log.i("PlaybackSync", "PlaybackService: onTaskRemoved called")
        handledTaskRemoval = true
        try {
            val currentPos = mediaSession?.player?.currentPosition
            AudioPlayerManager.flushFinalSessionSync(currentPos, applicationContext)
            pauseAllPlayersAndStopSelf()
        } catch (e: Exception) {
            Log.w("PlaybackSync", "Error handling onTaskRemoved: ${e.message}")
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        Log.i("PlaybackSync", "PlaybackService: onDestroy called")
        try {
            if (!handledTaskRemoval &&
                (AudioPlayerManager.hasActiveSession() || PlaybackOutboxStore.hasPendingEntries(applicationContext))
            ) {
                val currentPos = mediaSession?.player?.currentPosition
                AudioPlayerManager.flushFinalSessionSync(currentPos, applicationContext)
            }
            mediaSession?.run {
                player.release()
                release()
                mediaSession = null
            }
        } catch (e: Exception) {
            Log.w("PlaybackSync", "Error destroying PlaybackService: ${e.message}")
        } finally {
            bitmapLoaderScope.cancel()
        }
        super.onDestroy()
    }
}
