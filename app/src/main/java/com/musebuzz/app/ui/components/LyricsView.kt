package com.musebuzz.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.musebuzz.app.data.Supabase
import com.musebuzz.app.data.local.MuseBuzzDatabase
import com.musebuzz.app.data.local.NetworkMonitor
import com.musebuzz.app.data.models.LyricLine
import com.musebuzz.app.player.AudioPlayerManager
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class SongLyricsDto(
    @SerialName("lyrics_snippet") val lyricsSnippet: String? = null
)

private enum class ScriptMode {
    NATIVE,
    ROMANIZED
}

@Composable
fun LyricsView(
    songId: String?,
    isPlaying: Boolean,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    var lyrics by remember(songId) { mutableStateOf<List<LyricLine>>(emptyList()) }
    var isLoading by remember(songId) { mutableStateOf(true) }
    var activeLineIndex by remember(songId) { mutableIntStateOf(-1) }
    var isAutoSyncing by remember(songId) { mutableStateOf(true) }

    val appContext = LocalContext.current.applicationContext

    val prefs = remember(appContext) {
        appContext.getSharedPreferences("musebuzz_lyrics_prefs", android.content.Context.MODE_PRIVATE)
    }

    var scriptMode by remember {
        val saved = prefs.getString("musebuzz-script-mode", ScriptMode.ROMANIZED.name)
        mutableStateOf(if (saved == ScriptMode.NATIVE.name) ScriptMode.NATIVE else ScriptMode.ROMANIZED)
    }
    var showTranslation by remember {
        mutableStateOf(prefs.getBoolean("musebuzz-show-translation", false))
    }

    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val isDragged by listState.interactionSource.collectIsDraggedAsState()

    // When the user drags the list, pause auto-sync so the user can read freely
    LaunchedEffect(isDragged) {
        if (isDragged && isAutoSyncing) {
            isAutoSyncing = false
        }
    }

    // 1. ON-DEMAND FETCH ONLY FOR ACTIVE SONG (Zero background overhead)
    LaunchedEffect(songId) {
        if (songId.isNullOrBlank()) {
            lyrics = emptyList()
            isLoading = false
            return@LaunchedEffect
        }
        isLoading = true
        activeLineIndex = -1
        isAutoSyncing = true
        coroutineScope.launch {
            listState.scrollToItem(0, 0)
        }

        try {
            val parsed = withContext(Dispatchers.IO) {
                try {
                    var rawSnippet: String? = null
                    try {
                        val localSong = MuseBuzzDatabase.getInstance(appContext).songDao().getSongById(songId)
                        rawSnippet = localSong?.lyrics_snippet
                    } catch (e: Exception) {
                        // ignore local read failure
                    }

                    if (rawSnippet.isNullOrBlank() && NetworkMonitor.isCurrentlyOnline()) {
                        val row = Supabase.client.from("songs")
                            .select(columns = Columns.raw("lyrics_snippet")) {
                                filter { eq("id", songId) }
                                limit(1)
                            }
                            .decodeSingleOrNull<SongLyricsDto>()

                        rawSnippet = row?.lyricsSnippet
                        if (!rawSnippet.isNullOrBlank()) {
                            try {
                                val localSong = MuseBuzzDatabase.getInstance(appContext).songDao().getSongById(songId)
                                if (localSong != null) {
                                    MuseBuzzDatabase.getInstance(appContext).songDao().insertSong(
                                        localSong.copy(lyrics_snippet = rawSnippet)
                                    )
                                }
                            } catch (_: Exception) {}
                        }
                    }

                    if (!rawSnippet.isNullOrBlank()) {
                        val jsonParser = Json {
                            ignoreUnknownKeys = true
                            isLenient = true
                        }
                        jsonParser.decodeFromString<List<LyricLine>>(rawSnippet)
                    } else {
                        emptyList()
                    }
                } catch (e: Exception) {
                    android.util.Log.e("LyricsView", "Error fetching lyrics for song $songId: ${e.message}", e)
                    emptyList()
                }
            }

            lyrics = parsed

            // Immediate catch-up to current playback position when lyrics finish loading
            if (parsed.isNotEmpty()) {
                val initialMs = AudioPlayerManager.getCurrentPositionMs()
                val initialSec = initialMs / 1000.0
                val targetIdx = findActiveLineIndex(initialSec, parsed)
                activeLineIndex = targetIdx
                coroutineScope.launch {
                    if (targetIdx >= 0) {
                        val targetOffsetPx = 150
                        listState.scrollToItem(targetIdx, scrollOffset = -targetOffsetPx)
                    } else {
                        listState.scrollToItem(0, 0)
                    }
                }
            }
        } finally {
            isLoading = false
        }
    }

    // 2. ACTIVE LIFECYCLE TICKER (Runs ONLY while lyrics composable is mounted)
    LaunchedEffect(songId, isPlaying, lyrics) {
        if (lyrics.isEmpty()) return@LaunchedEffect

        while (isActive) {
            val currentMs = AudioPlayerManager.getCurrentPositionMs()
            val currentSec = currentMs / 1000.0
            val newIndex = findActiveLineIndex(currentSec, lyrics)

            if (newIndex != activeLineIndex) {
                activeLineIndex = newIndex
                if (isAutoSyncing) {
                    coroutineScope.launch {
                        if (newIndex >= 0) {
                            val targetOffsetPx = 150
                            listState.animateScrollToItem(newIndex, scrollOffset = -targetOffsetPx)
                        } else {
                            listState.animateScrollToItem(0, 0)
                        }
                    }
                }
            }
            delay(100) // Fast 100ms sync while looking at lyrics
        }
    }

    val hasNative = remember(lyrics) { lyrics.any { !it.textNative.isNullOrBlank() } }
    val hasTranslation = remember(lyrics) { lyrics.any { !it.textTranslation.isNullOrBlank() } }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Transparent)
    ) {
        when {
            isLoading -> {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(
                            color = Color(0xFFC084FC),
                            modifier = Modifier.size(32.dp),
                            strokeWidth = 3.dp
                        )
                        Text(
                            text = "Loading lyrics...",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.Gray
                        )
                    }
                }
            }

            lyrics.isEmpty() -> {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier.padding(24.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(64.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(Color(0xFF27272A).copy(alpha = 0.6f)),
                            contentAlignment = Alignment.Center
                        ) {
                            SleekMicIcon(tint = Color(0xFFC084FC), size = 28.dp)
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        Text(
                            text = "No Lyrics Available",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = Color.White
                        )

                        Spacer(modifier = Modifier.height(6.dp))

                        Text(
                            text = "Looks like we don't have lyrics for this song yet.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.Gray
                        )
                    }
                }
            }

            else -> {
                Column(modifier = Modifier.fillMaxSize()) {
                    // TOP BAR TOGGLE BUTTONS (NATIVE / ENGLISH & TRANSLATIONS)
                    if (hasNative || hasTranslation) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (hasNative) {
                                Row(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(Color(0xFF18181B).copy(alpha = 0.85f))
                                        .padding(3.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    val isNativeSelected = scriptMode == ScriptMode.NATIVE
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(if (isNativeSelected) Color(0xFF9333EA) else Color.Transparent)
                                            .clickable {
                                                scriptMode = ScriptMode.NATIVE
                                                prefs.edit().putString("musebuzz-script-mode", ScriptMode.NATIVE.name).apply()
                                            }
                                            .padding(horizontal = 12.dp, vertical = 5.dp)
                                    ) {
                                        Text(
                                            text = "Native",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                            color = if (isNativeSelected) Color.White else Color.Gray
                                        )
                                    }

                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(if (!isNativeSelected) Color(0xFF9333EA) else Color.Transparent)
                                            .clickable {
                                                scriptMode = ScriptMode.ROMANIZED
                                                prefs.edit().putString("musebuzz-script-mode", ScriptMode.ROMANIZED.name).apply()
                                            }
                                            .padding(horizontal = 12.dp, vertical = 5.dp)
                                    ) {
                                        Text(
                                            text = "English",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                            color = if (!isNativeSelected) Color.White else Color.Gray
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.size(10.dp))
                            }

                            if (hasTranslation) {
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(if (showTranslation) Color(0xFF9333EA) else Color(0xFF18181B).copy(alpha = 0.85f))
                                        .clickable {
                                            val next = !showTranslation
                                            showTranslation = next
                                            prefs.edit().putBoolean("musebuzz-show-translation", next).apply()
                                        }
                                        .padding(horizontal = 14.dp, vertical = 7.dp)
                                ) {
                                    Text(
                                        text = "A/अ/অ",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = if (showTranslation) Color.White else Color.Gray
                                    )
                                }
                            }
                        }
                    }

                    // SYNCHRONIZED LYRICS LIST
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .weight(1f),
                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 40.dp),
                        verticalArrangement = Arrangement.spacedBy(28.dp)
                    ) {
                        itemsIndexed(lyrics) { index, line ->
                            val isActiveLine = index == activeLineIndex
                            val isPassed = activeLineIndex >= 0 && index < activeLineIndex

                            val targetAlpha = when {
                                isActiveLine -> 1.0f
                                isPassed -> 0.40f
                                else -> 0.70f
                            }
                            val animatedAlpha by animateFloatAsState(
                                targetValue = targetAlpha,
                                animationSpec = tween(durationMillis = 250),
                                label = "lyricAlpha"
                            )

                            val displayText = when {
                                scriptMode == ScriptMode.NATIVE && !line.textNative.isNullOrBlank() -> line.textNative.trim()
                                scriptMode == ScriptMode.ROMANIZED && !line.textRomanized.isNullOrBlank() -> line.textRomanized.trim()
                                else -> (line.text ?: line.textRomanized ?: line.textNative ?: "• • •").trim()
                            }

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .graphicsLayer {
                                        alpha = animatedAlpha
                                        scaleX = if (isActiveLine) 1.02f else 1.0f
                                        scaleY = if (isActiveLine) 1.02f else 1.0f
                                    }
                                    .clickable {
                                        if (line.start != null) {
                                            val seekMs = (line.start * 1000).toLong()
                                            onSeek(seekMs)
                                            isAutoSyncing = true
                                            activeLineIndex = index
                                            coroutineScope.launch {
                                                val targetOffsetPx = 150
                                                listState.animateScrollToItem(index, scrollOffset = -targetOffsetPx)
                                            }
                                        }
                                    }
                                    .padding(vertical = 4.dp)
                            ) {
                                Text(
                                    text = displayText,
                                    style = MaterialTheme.typography.headlineSmall.copy(
                                        fontWeight = if (isActiveLine) FontWeight.ExtraBold else FontWeight.Bold,
                                        fontSize = 24.sp,
                                        lineHeight = 32.sp
                                    ),
                                    color = if (isActiveLine) Color(0xFFC084FC) else Color.White
                                )

                                if (showTranslation && !line.textTranslation.isNullOrBlank()) {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = line.textTranslation.trim(),
                                        style = MaterialTheme.typography.bodyLarge.copy(
                                            fontStyle = FontStyle.Italic,
                                            fontSize = 16.sp,
                                            lineHeight = 22.sp
                                        ),
                                        color = if (isActiveLine) Color(0xFFE9D5FF) else Color(0xFFD4D4D8)
                                    )
                                }
                            }
                        }
                    }
                }

                // FLOATING "↓ SYNC" BUTTON (Shown when user manually scrolls)
                AnimatedVisibility(
                    visible = !isAutoSyncing && activeLineIndex >= 0,
                    enter = fadeIn(tween(200)) + scaleIn(initialScale = 0.85f),
                    exit = fadeOut(tween(150)) + scaleOut(targetScale = 0.85f),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(bottom = 20.dp, end = 20.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color(0xFF27272A).copy(alpha = 0.95f))
                            .clickable {
                                isAutoSyncing = true
                                coroutineScope.launch {
                                    if (activeLineIndex in lyrics.indices) {
                                        val targetOffsetPx = 150
                                        listState.animateScrollToItem(activeLineIndex, scrollOffset = -targetOffsetPx)
                                    }
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "↓ Sync",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = Color.White
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun findActiveLineIndex(timeSeconds: Double, lines: List<LyricLine>): Int {
    if (lines.isEmpty()) return -1
    val firstStart = lines[0].start
    if (firstStart != null && timeSeconds < firstStart) {
        return -1 // Instrumental intro music before first line begins
    }
    for (i in lines.indices.reversed()) {
        val s = lines[i].start
        if (s != null && timeSeconds >= s) {
            return i
        }
    }
    return -1
}
