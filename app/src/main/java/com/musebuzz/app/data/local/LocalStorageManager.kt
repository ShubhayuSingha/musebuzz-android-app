package com.musebuzz.app.data.local

import android.content.Context
import android.net.Uri
import android.util.Log
import coil.decode.SvgDecoder
import coil.intercept.Interceptor
import coil.request.CachePolicy
import coil.request.ImageResult
import com.musebuzz.app.data.Supabase
import com.musebuzz.app.player.AudioPlayerManager
import io.github.jan.supabase.storage.storage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.io.InputStream

enum class ImageBucket(val bucketName: String, val folderName: String) {
    ALBUMS("images", "albums"),
    ARTISTS("artist_images", "artists"),
    PLAYLISTS("playlist_images", "playlists");

    companion object {
        fun fromBucketName(bucket: String): ImageBucket {
            return when (bucket.trim().lowercase()) {
                "artist_images", "artists" -> ARTISTS
                "playlist_images", "playlists" -> PLAYLISTS
                else -> ALBUMS
            }
        }

        fun inferFromPathOrUrl(pathOrUrl: String?): ImageBucket {
            if (pathOrUrl.isNullOrBlank()) return ALBUMS
            return when {
                pathOrUrl.contains("/artist_images/", ignoreCase = true) ||
                    pathOrUrl.startsWith("artist_images/", ignoreCase = true) -> ARTISTS
                pathOrUrl.contains("/playlist_images/", ignoreCase = true) ||
                    pathOrUrl.startsWith("playlist_images/", ignoreCase = true) -> PLAYLISTS
                else -> ALBUMS
            }
        }
    }
}

object LocalStorageManager {

    private const val TAG = "LocalStorageManager"
    private const val DOWNLOADS_DIR = "downloads"
    private const val AUDIO_DIR = "audio"
    private const val IMAGES_DIR = "images"
    private const val PERMANENT_IMAGE_CACHE_DIR = "image_cache"
    private const val AUTH_PREFS = "musebuzz_auth_prefs"
    private const val KEY_ACTIVE_USER_ID = "active_local_user_id"

    private var appContext: Context? = null
    @Volatile
    private var isInitialized = false
    private var audioDirectory: File? = null
    private var imagesDirectory: File? = null

    private class DownloadedImageBypassCacheInterceptor(
        private val downloadsImagesDir: File
    ) : Interceptor {
        override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
            val request = chain.request
            val path = when (val data = request.data) {
                is File -> data.absolutePath
                is Uri -> if (data.scheme == "file") data.path else null
                is String -> when {
                    data.startsWith("file://") -> Uri.parse(data).path
                    data.startsWith("/") -> data
                    else -> null
                }
                else -> null
            }
            val isDownloadedImage = path != null && path.startsWith(downloadsImagesDir.absolutePath)
            return if (isDownloadedImage) {
                val updatedRequest = request.newBuilder()
                    .diskCachePolicy(CachePolicy.DISABLED)
                    .build()
                chain.proceed(updatedRequest)
            } else {
                chain.proceed(request)
            }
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

        val baseDir = File(app.filesDir, DOWNLOADS_DIR)
        val audioDir = File(baseDir, AUDIO_DIR)
        val imageDir = File(baseDir, IMAGES_DIR)

        if (!audioDir.exists()) audioDir.mkdirs()
        if (!imageDir.exists()) imageDir.mkdirs()
        ImageBucket.entries.forEach { bucket ->
            val subDir = File(imageDir, bucket.folderName)
            if (!subDir.exists()) subDir.mkdirs()
        }

        audioDirectory = audioDir
        imagesDirectory = imageDir

        // Configure Coil's persistent disk cache in filesDir so phone cleaners never evict images
        try {
            val persistentCacheDir = getPermanentImageCacheDir(app)

            val customImageLoader = coil.ImageLoader.Builder(app)
                .components {
                    add(DownloadedImageBypassCacheInterceptor(imageDir))
                    add(SvgDecoder.Factory())
                }
                .diskCache {
                    coil.disk.DiskCache.Builder()
                        .directory(persistentCacheDir)
                        .maxSizeBytes(250L * 1024L * 1024L) // 250 MB permanent cache in filesDir
                        .build()
                }
                .memoryCache {
                    coil.memory.MemoryCache.Builder(app)
                        .maxSizePercent(0.25)
                        .build()
                }
                .respectCacheHeaders(false) // Cache indefinitely for offline playback
                .build()

            coil.Coil.setImageLoader(customImageLoader)
            Log.i(TAG, "Configured permanent image cache in ${persistentCacheDir.absolutePath}")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to configure custom Coil ImageLoader: ${e.message}")
        }

        // Initialize the Room database on a background thread so SQLite opens
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val db = MuseBuzzDatabase.getInstance(app)
                db.openHelper.writableDatabase
                Log.i(TAG, "MuseBuzzDatabase initialized successfully at startup")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to initialize MuseBuzzDatabase: ${e.message}", e)
            }
        }
    }

    fun getPermanentImageCacheDir(context: Context): File {
        val dir = File(context.applicationContext.filesDir, PERMANENT_IMAGE_CACHE_DIR)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    fun clearImageCache(context: Context) {
        val app = context.applicationContext
        try {
            val loader = coil.Coil.imageLoader(app)
            loader.memoryCache?.clear()
            loader.diskCache?.clear()
        } catch (e: Exception) {
            Log.w(TAG, "Failed clearing Coil caches: ${e.message}")
        }
        try {
            val cacheDir = File(app.filesDir, PERMANENT_IMAGE_CACHE_DIR)
            if (cacheDir.exists()) {
                cacheDir.deleteRecursively()
            }
            cacheDir.mkdirs()
        } catch (e: Exception) {
            Log.w(TAG, "Failed deleting image_cache directory: ${e.message}")
        }
    }

    fun getActiveLocalUserId(context: Context): String? {
        return context.applicationContext
            .getSharedPreferences(AUTH_PREFS, Context.MODE_PRIVATE)
            .getString(KEY_ACTIVE_USER_ID, null)
            ?.takeIf { it.isNotBlank() }
    }

    fun setActiveLocalUserId(context: Context, userId: String?) {
        val editor = context.applicationContext
            .getSharedPreferences(AUTH_PREFS, Context.MODE_PRIVATE)
            .edit()
        if (userId.isNullOrBlank()) {
            editor.remove(KEY_ACTIVE_USER_ID)
        } else {
            editor.putString(KEY_ACTIVE_USER_ID, userId)
        }
        editor.apply()
    }

    fun clearAuthPrefs(context: Context) {
        context.applicationContext
            .getSharedPreferences(AUTH_PREFS, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
    }

    private fun getImagesRootDir(): File {
        return imagesDirectory ?: run {
            val ctx = appContext ?: throw IllegalStateException("LocalStorageManager not initialized")
            File(File(ctx.filesDir, DOWNLOADS_DIR), IMAGES_DIR).also { it.mkdirs() }
        }
    }

    fun getAudioFile(songId: String): File {
        val dir = audioDirectory ?: run {
            val ctx = appContext ?: throw IllegalStateException("LocalStorageManager not initialized")
            File(File(ctx.filesDir, DOWNLOADS_DIR), AUDIO_DIR).also { it.mkdirs() }
        }
        return File(dir, "$songId.mp3")
    }

    fun getAllDownloadedAudioSongIds(): List<String> {
        val dir = audioDirectory ?: run {
            val ctx = appContext ?: return emptyList()
            File(File(ctx.filesDir, DOWNLOADS_DIR), AUDIO_DIR)
        }
        if (!dir.exists()) return emptyList()
        return dir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".mp3") }
            ?.map { it.name.removeSuffix(".mp3") }
            ?: emptyList()
    }

    fun isAudioDownloaded(songId: String): Boolean {
        val file = getAudioFile(songId)
        return file.exists() && file.length() > 0
    }

    fun getAudioUri(songId: String, songPathOrUrl: String?): String {
        val localFile = getAudioFile(songId)
        if (localFile.exists() && localFile.length() > 0) {
            Log.i(TAG, "Playing from local offline storage: ${localFile.absolutePath} (${localFile.length()} bytes)")
            return Uri.fromFile(localFile).toString()
        }

        if (songPathOrUrl.isNullOrBlank()) return ""
        return if (songPathOrUrl.startsWith("http://") || songPathOrUrl.startsWith("https://")) {
            songPathOrUrl
        } else {
            Supabase.client.storage.from("songs").publicUrl(songPathOrUrl)
        }
    }

    fun extractRelativeKey(bucket: ImageBucket, imageKeyOrUrl: String): String {
        var cleaned = imageKeyOrUrl.trim()
            .substringBefore('?')
            .substringBefore('#')

        val publicPrefix = "/storage/v1/object/public/${bucket.bucketName}/"
        if (cleaned.contains(publicPrefix)) {
            cleaned = cleaned.substringAfter(publicPrefix)
        } else if (cleaned.contains("/storage/v1/object/public/")) {
            val afterPublic = cleaned.substringAfter("/storage/v1/object/public/")
            cleaned = afterPublic.substringAfter('/', afterPublic)
        } else if (cleaned.contains("/${bucket.bucketName}/")) {
            cleaned = cleaned.substringAfter("/${bucket.bucketName}/")
        } else if (cleaned.startsWith("${bucket.bucketName}/")) {
            cleaned = cleaned.removePrefix("${bucket.bucketName}/")
        }

        cleaned = runCatching { Uri.decode(cleaned) }.getOrDefault(cleaned)
        return cleaned.trimStart('/')
    }

    private fun toScopedFileName(relativeKey: String): String {
        val safe = relativeKey.replace("[^a-zA-Z0-9._-]".toRegex(), "_")
        val lower = safe.lowercase()
        val hasKnownExt = lower.endsWith(".jpg") ||
            lower.endsWith(".jpeg") ||
            lower.endsWith(".png") ||
            lower.endsWith(".webp") ||
            lower.endsWith(".svg")
        return if (hasKnownExt) safe else "$safe.jpg"
    }

    fun getScopedImageFile(bucket: ImageBucket, imageKeyOrUrl: String): File {
        val rootDir = getImagesRootDir()
        val bucketDir = File(rootDir, bucket.folderName).apply { if (!exists()) mkdirs() }
        val relativeKey = extractRelativeKey(bucket, imageKeyOrUrl)
        return File(bucketDir, toScopedFileName(relativeKey))
    }

    fun findExistingDownloadedImageFile(bucket: ImageBucket, imageKeyOrUrl: String?): File? {
        if (imageKeyOrUrl.isNullOrBlank()) return null

        // 1. New bucket-scoped location: downloads/images/{albums,artists,playlists}/...
        val scopedFile = getScopedImageFile(bucket, imageKeyOrUrl)
        if (scopedFile.exists() && scopedFile.length() > 0) {
            return scopedFile
        }

        // 2. Legacy flat location fallback: downloads/images/<safe>.jpg
        val legacyDir = getImagesRootDir()
        val extracted = extractRelativeKey(bucket, imageKeyOrUrl)
        val decodedRaw = runCatching { Uri.decode(imageKeyOrUrl) }.getOrDefault(imageKeyOrUrl)
        val lastSeg = extracted.substringAfterLast('/')

        val legacyCandidates = linkedSetOf(
            "${imageKeyOrUrl.replace("[^a-zA-Z0-9._-]".toRegex(), "_")}.jpg",
            "${extracted.replace("[^a-zA-Z0-9._-]".toRegex(), "_")}.jpg",
            extracted.replace("[^a-zA-Z0-9._-]".toRegex(), "_"),
            "${decodedRaw.replace("[^a-zA-Z0-9._-]".toRegex(), "_")}.jpg",
            "${lastSeg.replace("[^a-zA-Z0-9._-]".toRegex(), "_")}.jpg",
            lastSeg.replace("[^a-zA-Z0-9._-]".toRegex(), "_")
        )

        for (candidateName in legacyCandidates) {
            val legacyFile = File(legacyDir, candidateName)
            if (legacyFile.exists() && legacyFile.length() > 0) {
                return legacyFile
            }
        }

        return null
    }

    fun getImageFile(bucket: ImageBucket, imageKey: String): File {
        return getScopedImageFile(bucket, imageKey)
    }

    fun getImageFile(imageKey: String): File {
        return getScopedImageFile(ImageBucket.ALBUMS, imageKey)
    }

    fun isImageDownloaded(bucket: ImageBucket, imageKey: String): Boolean {
        return findExistingDownloadedImageFile(bucket, imageKey) != null
    }

    fun isImageDownloaded(imageKey: String): Boolean {
        return findExistingDownloadedImageFile(ImageBucket.ALBUMS, imageKey) != null
    }

    fun resolveImageUri(bucket: ImageBucket, imagePathOrUrl: String?): String? {
        if (imagePathOrUrl.isNullOrBlank()) return null
        val trimmed = imagePathOrUrl.trim()

        if (trimmed.startsWith("file://") || trimmed.startsWith("content://")) {
            return trimmed
        }

        val downloadedFile = findExistingDownloadedImageFile(bucket, trimmed)
        if (downloadedFile != null) {
            return Uri.fromFile(downloadedFile).toString()
        }

        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return trimmed
        }

        return Supabase.client.storage.from(bucket.bucketName).publicUrl(trimmed)
    }

    fun getImageUri(imageKey: String?, remoteUrl: String?): String? {
        val bucket = ImageBucket.inferFromPathOrUrl(remoteUrl ?: imageKey)
        val keyOrUrl = imageKey?.takeIf { it.isNotBlank() } ?: remoteUrl
        return resolveImageUri(bucket, keyOrUrl) ?: remoteUrl
    }

    fun saveAudioFile(songId: String, inputStream: InputStream): File {
        val targetFile = getAudioFile(songId)
        val tempFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        tempFile.outputStream().use { output ->
            inputStream.copyTo(output)
        }
        if (targetFile.exists()) targetFile.delete()
        tempFile.renameTo(targetFile)
        Log.i(TAG, "Saved audio file for songId=$songId: ${targetFile.absolutePath} (${targetFile.length()} bytes)")
        return targetFile
    }

    fun resolveRemoteImageUrl(bucket: ImageBucket, imageKey: String): String {
        val trimmed = imageKey.trim()
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            val relativeKey = extractRelativeKey(bucket, trimmed)
            Supabase.client.storage.from(bucket.bucketName).publicUrl(relativeKey)
        }
    }

    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    fun moveCachedImageToDownloads(bucket: ImageBucket, imageKey: String): File? {
        if (imageKey.isBlank()) return null
        val existing = findExistingDownloadedImageFile(bucket, imageKey)
        if (existing != null) return existing

        val ctx = appContext ?: return null
        return try {
            val diskCache = coil.Coil.imageLoader(ctx).diskCache ?: return null
            val trimmed = imageKey.trim()
            val candidateKeys = linkedSetOf(
                resolveRemoteImageUrl(bucket, trimmed),
                if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed
                else Supabase.client.storage.from(bucket.bucketName).publicUrl(trimmed)
            )

            for (cacheKey in candidateKeys) {
                var movedFile: File? = null
                diskCache.openSnapshot(cacheKey)?.use { snapshot ->
                    val cachedDataFile = snapshot.data.toFile()
                    if (cachedDataFile.exists() && cachedDataFile.length() > 0) {
                        movedFile = cachedDataFile.inputStream().use { input ->
                            saveImageFile(bucket, imageKey, input)
                        }
                    }
                }
                val resultFile = movedFile
                if (resultFile != null && resultFile.exists() && resultFile.length() > 0) {
                    runCatching { diskCache.remove(cacheKey) }
                    Log.i(TAG, "Moved cached image from Coil diskCache to downloads: ${resultFile.absolutePath}")
                    return resultFile
                }
            }
            null
        } catch (e: Exception) {
            Log.w(TAG, "Failed moving cached image to downloads for $imageKey: ${e.message}")
            null
        }
    }

    fun saveImageFile(bucket: ImageBucket, imageKey: String, inputStream: InputStream): File {
        val targetFile = getScopedImageFile(bucket, imageKey)
        val tempFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        tempFile.outputStream().use { output ->
            inputStream.copyTo(output)
        }
        if (targetFile.exists()) targetFile.delete()
        tempFile.renameTo(targetFile)
        Log.i(TAG, "Saved image file for bucket=${bucket.folderName}, key=$imageKey: ${targetFile.absolutePath} (${targetFile.length()} bytes)")
        return targetFile
    }

    fun saveImageFile(imageKey: String, inputStream: InputStream): File {
        return saveImageFile(ImageBucket.ALBUMS, imageKey, inputStream)
    }

    fun deleteAudioFile(songId: String, force: Boolean = false): Boolean {
        if (!force && AudioPlayerManager.playerState.value.currentTrack?.song?.id == songId) {
            Log.i(TAG, "Preserving active playback audio file for songId=$songId")
            return false
        }
        val file = getAudioFile(songId)
        val deleted = file.delete()
        Log.i(TAG, "Deleted audio file for songId=$songId: $deleted")
        return deleted
    }

    fun deleteImageFile(bucket: ImageBucket, imageKey: String): Boolean {
        var deleted = false
        val scoped = getScopedImageFile(bucket, imageKey)
        if (scoped.exists()) deleted = scoped.delete() || deleted
        val legacy = findExistingDownloadedImageFile(bucket, imageKey)
        if (legacy != null && legacy.exists()) deleted = legacy.delete() || deleted
        Log.i(TAG, "Deleted image file for bucket=${bucket.folderName}, imageKey=$imageKey: $deleted")
        return deleted
    }

    fun deleteImageFile(imageKey: String): Boolean {
        return deleteImageFile(ImageBucket.ALBUMS, imageKey)
    }

    fun getDownloadedStorageBytes(): Long {
        return getAudioStorageBytes() + getImageStorageBytes()
    }

    fun getAudioStorageBytes(): Long {
        var total = 0L
        audioDirectory?.walkTopDown()?.forEach { if (it.isFile) total += it.length() }
        return total
    }

    fun getImageStorageBytes(): Long {
        var total = 0L
        imagesDirectory?.walkTopDown()?.forEach { if (it.isFile) total += it.length() }
        return total
    }

    fun clearAudioDownloads() {
        audioDirectory?.walkTopDown()?.forEach { if (it.isFile) it.delete() }
        Log.i(TAG, "Cleared all downloaded audio files")
    }

    fun clearAllDownloads() {
        audioDirectory?.walkTopDown()?.forEach { if (it.isFile) it.delete() }
        imagesDirectory?.walkTopDown()?.forEach { if (it.isFile) it.delete() }
        Log.i(TAG, "Cleared all downloaded files")
    }
}

