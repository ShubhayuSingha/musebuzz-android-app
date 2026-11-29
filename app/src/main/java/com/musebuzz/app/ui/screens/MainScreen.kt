package com.musebuzz.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.musebuzz.app.data.local.NetworkMonitor
import com.musebuzz.app.data.models.MediaType
import com.musebuzz.app.player.AudioPlayerManager
import com.musebuzz.app.ui.components.FullPlayerSheet
import com.musebuzz.app.ui.components.MiniPlayer
import com.musebuzz.app.ui.theme.TestTheme

@Composable
fun MainScreen() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val isInitialOnline = remember { NetworkMonitor.isCurrentlyOnline() }
    val startDestinationRoute = remember { if (isInitialOnline) "home" else "library" }

    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route

    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val keyboardController = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current

    var showFullPlayer by androidx.compose.runtime.saveable.rememberSaveable {
        mutableStateOf(AudioPlayerManager.isPlayerExpanded(context))
    }

    LaunchedEffect(showFullPlayer) {
        if (showFullPlayer) {
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
        }
        AudioPlayerManager.setPlayerExpanded(showFullPlayer, context)
    }

    val deepLink by com.musebuzz.app.MainActivity.pendingDeepLink
    LaunchedEffect(deepLink) {
        deepLink?.let { (type, id) ->
            val route = when (type.lowercase()) {
                "album" -> "album/$id"
                "playlist" -> "playlist/$id"
                "liked" -> "liked"
                "mix" -> "mix/$id"
                "artist" -> "artist/$id"
                else -> "library"
            }
            try {
                navController.navigate(route) {
                    launchSingleTop = true
                }
            } catch (_: Exception) {}
            com.musebuzz.app.MainActivity.pendingDeepLink.value = null
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF2B0A4A),
                        MaterialTheme.colorScheme.background,
                        MaterialTheme.colorScheme.background
                    ),
                    startY = 0f,
                    endY = 1200f
                )
            )
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = Color.Transparent,
            bottomBar = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.Transparent)
                ) {
                    MiniPlayer(onExpandPlayer = { showFullPlayer = true })
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
                        contentColor = MaterialTheme.colorScheme.onSurface
                    ) {
                        val isHomeSelected = currentRoute == "home" || (currentRoute == null && startDestinationRoute == "home")
                        val isSearchSelected = currentRoute == "search"
                        val isSemanticSelected = currentRoute == "semantic"
                        val isLibrarySelected = currentRoute == "library" || (currentRoute == null && startDestinationRoute == "library")
                        val isSettingsSelected = currentRoute == "settings"

                        val navigateToTab: (String) -> Unit = { route ->
                            navController.navigate(route) {
                                popUpTo(navController.graph.findStartDestination().id) {
                                    saveState = true
                                }
                                launchSingleTop = true
                                restoreState = true
                            }
                        }

                        NavigationBarItem(
                            icon = {
                                com.musebuzz.app.ui.components.SleekHomeIcon(
                                    tint = if (isHomeSelected) MaterialTheme.colorScheme.primary else Color.Gray,
                                    size = 22.dp
                                )
                            },
                            label = { Text("Home") },
                            selected = isHomeSelected,
                            onClick = { navigateToTab("home") },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                indicatorColor = MaterialTheme.colorScheme.surfaceVariant
                            )
                        )
                        /*
                        NavigationBarItem(
                            icon = {
                                com.musebuzz.app.ui.components.SleekSearchIcon(
                                    tint = if (isSearchSelected) MaterialTheme.colorScheme.primary else Color.Gray,
                                    size = 22.dp
                                )
                            },
                            label = { Text("Search") },
                            selected = isSearchSelected,
                            onClick = { navigateToTab("search") },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                indicatorColor = MaterialTheme.colorScheme.surfaceVariant
                            )
                        )
                        */
                        NavigationBarItem(
                            icon = {
                                com.musebuzz.app.ui.components.SleekSearchIcon(
                                    tint = if (isSemanticSelected) MaterialTheme.colorScheme.primary else Color.Gray,
                                    size = 22.dp
                                )
                            },
                            label = { Text("Search") },
                            selected = isSemanticSelected,
                            onClick = { navigateToTab("semantic") },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                indicatorColor = MaterialTheme.colorScheme.surfaceVariant
                            )
                        )
                        NavigationBarItem(
                            icon = {
                                com.musebuzz.app.ui.components.SleekLibraryIcon(
                                    tint = if (isLibrarySelected) MaterialTheme.colorScheme.primary else Color.Gray,
                                    size = 22.dp
                                )
                            },
                            label = { Text("Library") },
                            selected = isLibrarySelected,
                            onClick = { navigateToTab("library") },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                indicatorColor = MaterialTheme.colorScheme.surfaceVariant
                            )
                        )
                        NavigationBarItem(
                            icon = {
                                com.musebuzz.app.ui.components.SleekSettingsIcon(
                                    tint = if (isSettingsSelected) MaterialTheme.colorScheme.primary else Color.Gray,
                                    size = 22.dp
                                )
                            },
                            label = { Text("Settings") },
                            selected = isSettingsSelected,
                            onClick = { navigateToTab("settings") },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                indicatorColor = MaterialTheme.colorScheme.surfaceVariant
                            )
                        )
                    }
                }
            }
        ) { innerPadding ->
            val topLevelRoutes = remember { setOf("home", "search", "semantic", "library", "settings") }

            // Allow content to scroll underneath the floating MiniPlayer!
            NavHost(
                navController = navController,
                startDestination = startDestinationRoute,
                enterTransition = {
                    val targetRoute = targetState.destination.route ?: ""
                    val initialRoute = initialState.destination.route ?: ""
                    if (targetRoute in topLevelRoutes && initialRoute in topLevelRoutes) {
                        fadeIn(animationSpec = tween(180)) + scaleIn(initialScale = 0.96f, animationSpec = tween(180))
                    } else {
                        slideIntoContainer(
                            AnimatedContentTransitionScope.SlideDirection.Start,
                            animationSpec = tween(260, easing = FastOutSlowInEasing)
                        ) + fadeIn(animationSpec = tween(200))
                    }
                },
                exitTransition = {
                    val targetRoute = targetState.destination.route ?: ""
                    val initialRoute = initialState.destination.route ?: ""
                    if (targetRoute in topLevelRoutes && initialRoute in topLevelRoutes) {
                        fadeOut(animationSpec = tween(140))
                    } else {
                        slideOutOfContainer(
                            AnimatedContentTransitionScope.SlideDirection.Start,
                            animationSpec = tween(260, easing = FastOutSlowInEasing)
                        ) + fadeOut(animationSpec = tween(200))
                    }
                },
                popEnterTransition = {
                    val targetRoute = targetState.destination.route ?: ""
                    val initialRoute = initialState.destination.route ?: ""
                    if (targetRoute in topLevelRoutes && initialRoute in topLevelRoutes) {
                        fadeIn(animationSpec = tween(180)) + scaleIn(initialScale = 0.96f, animationSpec = tween(180))
                    } else {
                        slideIntoContainer(
                            AnimatedContentTransitionScope.SlideDirection.End,
                            animationSpec = tween(260, easing = FastOutSlowInEasing)
                        ) + fadeIn(animationSpec = tween(200))
                    }
                },
                popExitTransition = {
                    val targetRoute = targetState.destination.route ?: ""
                    val initialRoute = initialState.destination.route ?: ""
                    if (targetRoute in topLevelRoutes && initialRoute in topLevelRoutes) {
                        fadeOut(animationSpec = tween(140))
                    } else {
                        slideOutOfContainer(
                            AnimatedContentTransitionScope.SlideDirection.End,
                            animationSpec = tween(260, easing = FastOutSlowInEasing)
                        ) + fadeOut(animationSpec = tween(200))
                    }
                },
                modifier = Modifier
                    .padding(top = innerPadding.calculateTopPadding())
                    .consumeWindowInsets(innerPadding)
                    .imePadding()
                    .padding(bottom = 80.dp) // Height of NavigationBar only
            ) {
                composable("home") {
                    HomeScreen(
                        onNavigateToDetail = { item ->
                            when (item.type) {
                                MediaType.ALBUM -> navController.navigate("album/${item.id}")
                                MediaType.PLAYLIST -> navController.navigate("playlist/${item.id}")
                                MediaType.LIKED -> navController.navigate("liked")
                                MediaType.ARTIST -> navController.navigate("artist/${item.id}")
                                MediaType.MIX -> navController.navigate("mix/${item.id}")
                            }
                        }
                    )
                }
                composable("search") {
                    SearchScreen(
                        onNavigate = { route ->
                            navController.navigate(route)
                        }
                    )
                }
                composable("semantic") {
                    SemanticSearchScreen(
                        onNavigate = { route ->
                            navController.navigate(route)
                        }
                    )
                }
                composable("library") {
                    LibraryScreen(
                        onNavigateToDetail = { item ->
                            when (item.type) {
                                MediaType.ALBUM -> navController.navigate("album/${item.id}")
                                MediaType.PLAYLIST -> navController.navigate("playlist/${item.id}")
                                MediaType.LIKED -> navController.navigate("liked")
                                MediaType.ARTIST -> navController.navigate("artist/${item.id}")
                                MediaType.MIX -> navController.navigate("mix/${item.id}")
                            }
                        }
                    )
                }
                composable("settings") {
                    SettingsScreen()
                }
                composable("album/{albumId}") { backStackEntry ->
                    val albumId = backStackEntry.arguments?.getString("albumId") ?: ""
                    AlbumScreen(
                        albumId = albumId,
                        onBackClick = { navController.popBackStack() },
                        onNavigateToArtist = { artistId -> navController.navigate("artist/$artistId") }
                    )
                }
                composable("playlist/{playlistId}") { backStackEntry ->
                    val playlistId = backStackEntry.arguments?.getString("playlistId") ?: ""
                    PlaylistScreen(
                        playlistId = playlistId,
                        onBackClick = { navController.popBackStack() },
                        onNavigateToArtist = { artistId -> navController.navigate("artist/$artistId") },
                        onNavigateToAlbum = { targetAlbumId -> navController.navigate("album/$targetAlbumId") }
                    )
                }
                composable("liked") {
                    LikedSongsScreen(
                        onBackClick = { navController.popBackStack() },
                        onNavigateToArtist = { artistId -> navController.navigate("artist/$artistId") },
                        onNavigateToAlbum = { targetAlbumId -> navController.navigate("album/$targetAlbumId") }
                    )
                }
                composable("artist/{artistId}") { backStackEntry ->
                    val artistId = backStackEntry.arguments?.getString("artistId") ?: ""
                    ArtistScreen(
                        artistId = artistId,
                        onBackClick = { navController.popBackStack() },
                        onAlbumClick = { albumItem ->
                            navController.navigate("album/${albumItem.id}")
                        }
                    )
                }
                composable("mix/{mixId}") { backStackEntry ->
                    val mixId = backStackEntry.arguments?.getString("mixId") ?: ""
                    MixScreen(
                        mixId = mixId,
                        onBackClick = { navController.popBackStack() },
                        onNavigateToArtist = { artistId -> navController.navigate("artist/$artistId") },
                        onNavigateToAlbum = { targetAlbumId -> navController.navigate("album/$targetAlbumId") }
                    )
                }
            }
        }

        // Expandable Full Player Overlay with Smooth Physics-Based Spring Slide-Up/Slide-Down Animation
        AnimatedVisibility(
            visible = showFullPlayer,
            enter = slideInVertically(
                initialOffsetY = { fullHeight -> fullHeight },
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioLowBouncy,
                    stiffness = Spring.StiffnessMediumLow
                )
            ) + fadeIn(animationSpec = tween(250)),
            exit = slideOutVertically(
                targetOffsetY = { fullHeight -> fullHeight },
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMedium
                )
            ) + fadeOut(animationSpec = tween(200))
        ) {
            BackHandler {
                showFullPlayer = false
            }

            FullPlayerSheet(
                onDismiss = { showFullPlayer = false },
                onNavigateToArtist = { artistId ->
                    showFullPlayer = false
                    navController.navigate("artist/$artistId")
                },
                onNavigateToAlbum = { albumId ->
                    showFullPlayer = false
                    navController.navigate("album/$albumId")
                }
            )
        }
    }
}

@Composable
fun CenterText(text: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, color = MaterialTheme.colorScheme.onBackground)
    }
}

@androidx.compose.ui.tooling.preview.Preview
@Composable
fun MainScreenPreview() {
    TestTheme {
        MainScreen()
    }
}
