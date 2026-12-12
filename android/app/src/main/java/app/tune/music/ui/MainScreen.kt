package app.tune.music.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.Close
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.drawBehind
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.outlined.Home as OutlinedHome
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import app.tune.music.ui.artist.ArtistScreen
import app.tune.music.ui.collection.CollectionScreen
import app.tune.music.ui.genre.GenreScreen
import app.tune.music.ui.home.HomeScreen
import app.tune.music.ui.library.LibraryScreen
import app.tune.music.ui.player.MiniPlayer
import app.tune.music.ui.player.NowPlayingScreen
import app.tune.music.ui.player.PlayerViewModel
import app.tune.music.ui.create.CreateCard
import app.tune.music.ui.common.TuneIcons
import app.tune.music.ui.search.SearchScreen
import app.tune.music.ui.profile.ProfileScreen
import app.tune.music.ui.theme.TuneColors

private data class Tab(val route: String, val label: String, val icon: @Composable (selected: Boolean) -> ImageVector)

// Spotify's bar: Home, Search, Your Library, Create. Profile and settings open from the picture at the top.
private val tabs = listOf(
    Tab(Routes.HOME, "Home") { if (it) Icons.Rounded.Home else Icons.Outlined.OutlinedHome },
    Tab(Routes.SEARCH, "Search") { Icons.Rounded.Search },
    Tab(Routes.LIBRARY, "Your Library") { TuneIcons.library(bold = it) },
)
private val TAB_ROUTES = tabs.map { it.route }.toSet()

// Spotify's page motion: a new page slides in from the right over the old one (which drifts a little left),
// going back reverses it, and switching tabs is instant.
private const val SLIDE_MS = 280
private fun isTabSwitch(from: String?, to: String?) = from in TAB_ROUTES && to in TAB_ROUTES

@Composable
fun MainScreen() {
    val nav = rememberNavController()
    val appNav = remember(nav) { AppNav(nav) }
    val player: PlayerViewModel = hiltViewModel()
    val playerState by player.state.collectAsStateWithLifecycle()
    val reach by player.reach.collectAsStateWithLifecycle()
    val slow by player.slow.collectAsStateWithLifecycle()
    var expanded by rememberSaveable { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(Unit) { player.messages.collect { snackbar.showSnackbar(it) } }
    BackHandler(enabled = expanded) { expanded = false }
    BackHandler(enabled = creating) { creating = false }

    CompositionLocalProvider(LocalAppNav provides appNav) {
        Box(Modifier.fillMaxSize().background(TuneColors.Background)) {
            Scaffold(
                containerColor = TuneColors.Background,
                // each screen pads itself for the status bar (with the default, the gap was there twice)
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                snackbarHost = { SnackbarHost(snackbar) },
                bottomBar = {
                    // Spotify's bar is see-through: the page scrolls on underneath, fading into black
                    Column(Modifier.drawBehind {
                        // a short fade, then nearly black behind the tabs (text underneath only just shows)
                        val fade = BAR_FADE.toPx()
                        drawRect(Brush.verticalGradient(listOf(Color.Transparent, TuneColors.Background.copy(alpha = 0.88f)),
                            startY = 0f, endY = fade))
                        drawRect(Brush.verticalGradient(listOf(TuneColors.Background.copy(alpha = 0.88f), TuneColors.Background),
                            startY = fade, endY = size.height), topLeft = androidx.compose.ui.geometry.Offset(0f, fade))
                    }) {
                        Spacer(Modifier.height(BAR_FADE))
                        if (playerState.current != null && !creating) MiniPlayer(player, onExpand = { expanded = true })
                        BottomBar(nav, creating, onCreate = { creating = !creating })
                        // under the tabs, like Spotify: offline, or a slow connection
                        when {
                            reach != app.tune.music.data.Reach.OK -> OfflineBanner(reach) { appNav.downloads() }
                            slow -> SlowConnectionLine()
                        }
                        Spacer(Modifier.navigationBarsPadding())
                    }
                },
            ) { padding ->
                // pages fill the screen (under the bar) and keep this much room at their end
                CompositionLocalProvider(LocalBottomBarPadding provides padding.calculateBottomPadding(),
                    app.tune.music.ui.common.LocalIsPlaying provides playerState.isPlaying) {
                Box(Modifier.fillMaxSize()) {
                    NavHost(nav, startDestination = Routes.HOME, modifier = Modifier.fillMaxSize(),
                        enterTransition = {
                            if (isTabSwitch(initialState.destination.route, targetState.destination.route)) EnterTransition.None
                            else slideInHorizontally(tween(SLIDE_MS, easing = FastOutSlowInEasing)) { it }
                        },
                        exitTransition = {
                            if (isTabSwitch(initialState.destination.route, targetState.destination.route)) ExitTransition.None
                            else slideOutHorizontally(tween(SLIDE_MS, easing = FastOutSlowInEasing)) { -it / 4 }
                        },
                        popEnterTransition = {
                            if (isTabSwitch(initialState.destination.route, targetState.destination.route)) EnterTransition.None
                            else slideInHorizontally(tween(SLIDE_MS, easing = FastOutSlowInEasing)) { -it / 4 }
                        },
                        popExitTransition = {
                            if (isTabSwitch(initialState.destination.route, targetState.destination.route)) ExitTransition.None
                            else slideOutHorizontally(tween(SLIDE_MS, easing = FastOutSlowInEasing)) { it }
                        },
                    ) {
                        composable(Routes.HOME) { HomeScreen() }
                        composable(Routes.SEARCH) { SearchScreen() }
                        composable(Routes.LIBRARY) { LibraryScreen() }
                        composable(Routes.PROFILE) { ProfileScreen() }
                        composable(Routes.MIX) { CollectionScreen() }
                        composable(Routes.DOWNLOADS, arguments = listOf(navArgument("downloads") {
                            type = NavType.BoolType; defaultValue = true
                        })) { CollectionScreen() }
                        composable(Routes.ALBUM) { CollectionScreen() }
                        composable(Routes.PLAYLIST) { CollectionScreen() }
                        composable(Routes.LIKED) { CollectionScreen() }
                        composable(Routes.ARTIST) { ArtistScreen() }
                        composable(Routes.GENRE) { GenreScreen() }
                        composable(Routes.SPOTIFY) { app.tune.music.ui.spotify.SpotifyScreen() }
                        composable(Routes.SPOTIFY_PAGE) { app.tune.music.ui.spotify.SpotifyPageScreen() }
                        composable(Routes.SPOTIFY_TRACKS) { app.tune.music.ui.spotify.SpotifyTracksScreen() }
                        composable(Routes.ACQUISITION) { app.tune.music.ui.acquisition.AcquisitionScreen() }
                        composable(Routes.MISSING) { app.tune.music.ui.missing.MissingScreen() }
                        composable(Routes.PLAYLIST_IMPORT) { app.tune.music.ui.imports.PlaylistImportScreen() }
                        composable(Routes.STATS) { app.tune.music.ui.stats.StatsScreen() }
                        composable(Routes.PROMPT) { app.tune.music.ui.prompt.PromptScreen() }
                        composable(Routes.WHATS_NEW) { app.tune.music.ui.whatsnew.WhatsNewScreen() }
                    }
                    // Create: the screen dims and a card rises above the bar
                    Box(Modifier.fillMaxSize().padding(bottom = padding.calculateBottomPadding())) {
                        CreateOverlay(visible = creating, onDismiss = { creating = false })
                    }
                }
                }
            }

            AnimatedVisibility(
                visible = expanded && playerState.current != null,
                enter = slideInVertically(tween(300)) { it },
                exit = slideOutVertically(tween(250)) { it },
            ) {
                NowPlayingScreen(player, onCollapse = { expanded = false })
            }
        }
    }
}

/** Spotify's compact bottom bar: small labels, the open tab in white with a filled icon. */
@Composable
private fun BottomBar(nav: androidx.navigation.NavHostController, creating: Boolean, onCreate: () -> Unit) {
    val entry by nav.currentBackStackEntryAsState()
    // The tab the open screen belongs to (an album opened from Home is still Home): only one other tab is
    // ever on the back stack, above Home.
    val currentTab = remember(entry) { currentTab(nav) }
    Row(Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        tabs.forEach { tab ->
            val selected = tab.route == currentTab && !creating
            BarItem(tab.label, tab.icon(selected), selected, Modifier.weight(1f)) {
                if (tab.route == currentTab) {
                    // like Spotify: tapping the tab you're in goes back to its first screen
                    nav.popBackStack(tab.route, inclusive = false)
                } else {
                    // another tab: open it where you left it
                    nav.navigate(tab.route) {
                        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                }
            }
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            if (creating) {
                // while Create is open its button is a white circle with a cross
                Box(Modifier.size(52.dp).clip(CircleShape).background(Color.White).clickable(onClickLabel = "Close", onClick = onCreate),
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Close, "Close", tint = Color.Black, modifier = Modifier.size(28.dp))
                }
            } else {
                BarItem("Create", Icons.Rounded.Add, false, Modifier.fillMaxWidth(), onClick = onCreate)
            }
        }
    }
}

@Composable
private fun BarItem(label: String, icon: ImageVector, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val color = if (selected) TuneColors.Text else TuneColors.TextMuted
    Column(modifier.fillMaxHeight().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null,
        role = Role.Tab, onClick = onClick).semantics { this.selected = selected },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Icon(icon, null, tint = color, modifier = Modifier.size(26.dp))
        Spacer(Modifier.height(3.dp))
        Text(label, fontSize = 10.sp, color = color, maxLines = 1,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
    }
}

/** Spotify's Create menu: the screen dims, a rounded card with what can be made rises above the bar. */
@Composable
private fun CreateOverlay(visible: Boolean, onDismiss: () -> Unit) {
    AnimatedVisibility(visible, enter = fadeIn(tween(180)), exit = fadeOut(tween(150))) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss))
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        AnimatedVisibility(visible, enter = slideInVertically(tween(220)) { it / 3 } + fadeIn(tween(180)),
            exit = slideOutVertically(tween(150)) { it / 3 } + fadeOut(tween(150))) {
            CreateCard(onDone = onDismiss)
        }
    }
}

private fun currentTab(nav: androidx.navigation.NavHostController): String =
    listOf(Routes.SEARCH, Routes.LIBRARY).firstOrNull { route ->
        runCatching { nav.getBackStackEntry(route) }.isSuccess
    } ?: Routes.HOME

private val BAR_FADE = 28.dp

/** Room a page keeps at its end for the see-through bar (and mini player) over it. */
val LocalBottomBarPadding = androidx.compose.runtime.staticCompositionLocalOf { 0.dp }

/** Spotify's "Slow connection", under the tabs. */
@Composable
private fun SlowConnectionLine() {
    Box(Modifier.fillMaxWidth().background(TuneColors.Background).padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
        Text("Slow connection", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = TuneColors.Text)
    }
}

@Composable
private fun OfflineBanner(reach: app.tune.music.data.Reach, onDownloads: () -> Unit) {
    Row(Modifier.fillMaxWidth().background(TuneColors.Background).clickable(onClick = onDownloads)
        .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.CloudOff, null, Modifier.size(16.dp), tint = TuneColors.TextMuted)
        Spacer(Modifier.width(8.dp))
        Text(if (reach == app.tune.music.data.Reach.NO_INTERNET) "You're offline. Your downloads still play."
             else "Can't reach your server. Your downloads still play.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        Text("Downloads", style = MaterialTheme.typography.labelLarge, color = TuneColors.Accent)
    }
}
