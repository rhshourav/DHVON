// DHVON — Every Sound. Every Frame.
// Created by rhshourav · https://github.com/rhshourav/DHVON · GPL-3.0-or-later
package com.rhshourav.dhvon.ui.nav

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.compose.ui.Alignment
import kotlinx.coroutines.launch
import com.rhshourav.dhvon.player.ResumeResult
import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.rhshourav.dhvon.VideoPlayerActivity
import com.rhshourav.dhvon.ui.RootViewModel
import com.rhshourav.dhvon.ui.components.DhvonWindowWidth
import com.rhshourav.dhvon.ui.components.DisclaimerPreferences
import com.rhshourav.dhvon.ui.components.FirstLaunchDisclaimerDialog
import com.rhshourav.dhvon.ui.components.LocalDhvonWindowWidth
import com.rhshourav.dhvon.ui.screens.*
import com.rhshourav.dhvon.ui.theme.LocalDhvon

object Routes {
    const val HOME = "home"
    const val LIBRARY = "library"
    const val PLAYLISTS = "playlists"
    const val MORE = "more"
    const val NOW_PLAYING = "nowplaying"
    const val EQUALIZER = "equalizer"
    const val SETTINGS = "settings"
    const val ABOUT = "about"
    const val SEARCH = "search"
    const val FOLDER = "folder/{path}"
    const val PLAYLIST = "playlist/{id}"

    // Pseudo-folders reuse the folder browser for "all videos", "all music" and favorites.
    const val ALL_VIDEOS = "@videos"
    const val ALL_MUSIC = "@music"
    const val FAVORITES = "@favorites"
    const val SHORT_MIX = "@shortmix"

    /** Folder paths contain '/', so they're sent URL-safe-base64 encoded (exact round-trip, no escaping surprises). */
    fun folder(path: String) = "folder/" + Base64.encodeToString(path.toByteArray(), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    fun decodePath(arg: String): String = String(Base64.decode(arg, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING))
    fun playlist(id: Long) = "playlist/$id"
}

fun mediaPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

fun hasMediaPermission(ctx: Context): Boolean {
    fun granted(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
    return if (Build.VERSION.SDK_INT >= 33) granted(Manifest.permission.READ_MEDIA_VIDEO) || granted(Manifest.permission.READ_MEDIA_AUDIO)
    else granted(Manifest.permission.READ_EXTERNAL_STORAGE)
}

@Composable
fun DhvonRoot(vm: RootViewModel) {
    val ctx = LocalContext.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    var splashDone by rememberSaveable { mutableStateOf(false) }
    var granted by remember { mutableStateOf(hasMediaPermission(ctx)) }
    val hasSaf = settings.safTrees.isNotEmpty()

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted = hasMediaPermission(ctx) }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val treeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
            vm.addSafTree(uri)
        }
    }

    // The responsibility notice has to be accepted once before anything else of the app opens. Read synchronously, so a returning user never sees a flash.
    var disclaimerAccepted by remember { mutableStateOf(DisclaimerPreferences.isAccepted(ctx)) }
    val access = (granted || hasSaf) && disclaimerAccepted      // no scanning, no playback services until it is accepted
    LaunchedEffect(access) { if (access) vm.onMediaAccess() }
    LaunchedEffect(access, splashDone) {
        if (access && splashDone && Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    when {
        !splashDone -> SplashScreen { splashDone = true }
        !disclaimerAccepted -> Box(Modifier.fillMaxSize().background(LocalDhvon.current.background)) { FirstLaunchDisclaimerDialog { disclaimerAccepted = true } }
        !access -> PermissionScreen(onGrant = { permLauncher.launch(mediaPermissions()) }, onPickFolder = { treeLauncher.launch(null) })
        else -> MainScaffold(vm, onPickFolder = { treeLauncher.launch(null) })
    }
}

private data class NavItem(val route: String, val label: String, val icon: ImageVector)

/**
 * Measures the window once and publishes it through [LocalDhvonWindowWidth]; every screen below reacts to resizes (rotation, split-screen,
 * freeform DeX / ChromeOS windows) without being handed a parameter.
 */
@Composable
private fun MainScaffold(vm: RootViewModel, onPickFolder: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = DhvonWindowWidth.fromWidth(maxWidth)
        CompositionLocalProvider(LocalDhvonWindowWidth provides width) { AdaptiveShell(vm, onPickFolder, width) }
    }
}

/**
 * COMPACT  — exactly the original phone shell: bottom NavigationBar + floating round button.
 * MEDIUM   — 76 dp navigation rail on the left (the emblem moves into its header).
 * EXPANDED — 240 dp glass sidebar with search and a docked mini-player.
 * The NavHost sits in the same place of the tree in every mode, so resizing across a breakpoint keeps the back stack and screen state.
 */
@Composable
private fun AdaptiveShell(vm: RootViewModel, onPickFolder: () -> Unit, width: DhvonWindowWidth) {
    val ctx = LocalContext.current
    val p = LocalDhvon.current
    val nav = rememberNavController()
    val route = nav.currentBackStackEntryAsState().value?.destination?.route
    val playback by vm.playback.state.collectAsStateWithLifecycle()
    val items = remember {
        listOf(
            NavItem(Routes.HOME, "Home", Icons.Rounded.Home),
            NavItem(Routes.LIBRARY, "Folders", Icons.Rounded.Folder),
            NavItem(Routes.PLAYLISTS, "Playlists", Icons.AutoMirrored.Rounded.PlaylistPlay),
            NavItem(Routes.MORE, "More", Icons.Rounded.MoreHoriz),
        )
    }
    val topLevel = route in items.map { it.route }

    fun go(r: String) = nav.navigate(r) { launchSingleTop = true }
    fun goTop(r: String) = nav.navigate(r) {
        popUpTo(Routes.HOME) { saveState = true }; launchSingleTop = true; restoreState = true
    }
    val openNowPlaying = { go(Routes.NOW_PLAYING) }

    // The browse screen the current queue was started from (playlist or folder / pseudo-folder), if the controller knows one.
    val sourceRoute: String? = playback.sourcePlaylistId?.let { Routes.playlist(it) }
        ?: playback.sourceFolderPath?.takeIf { it.isNotBlank() }?.let { Routes.folder(it) }
    // A bare stack: nothing but Home in the NavController (cold start from a notification, process recreated while the playback service lived on).
    // previousBackStackEntry skips the graph entry, so this is exactly "no real screen behind the current one".
    fun bareHomeStack() = nav.currentDestination?.route == Routes.HOME && nav.previousBackStackEntry == null

    /**
     * Closes Now Playing. Normally that is a pop; when nothing is behind it (popBackStack() on the last screen does NOT return false — it
     * leaves an empty NavHost, and the activity would never finish by itself) the stack is rebuilt as Home → source playlist / folder instead.
     */
    fun leaveNowPlaying() {
        if (nav.previousBackStackEntry != null) { nav.popBackStack(); return }
        nav.navigate(Routes.HOME) { popUpTo(Routes.NOW_PLAYING) { inclusive = true } }
        sourceRoute?.let { go(it) }
    }
    // The NavHost handles system Back only while two or more screens are stacked; with Now Playing alone, Back would finish the activity and leave the app.
    BackHandler(enabled = route == Routes.NOW_PLAYING && nav.previousBackStackEntry == null) { leaveNowPlaying() }

    val openNowPlayingRequested by vm.openNowPlaying.collectAsStateWithLifecycle()
    val rebuildBrowseRequested by vm.rebuildBrowse.collectAsStateWithLifecycle()
    LaunchedEffect(openNowPlayingRequested, rebuildBrowseRequested) {
        // Order matters and both run in one pass: Home (base) → playlist / folder the queue came from → Now Playing on top.
        if (rebuildBrowseRequested) {
            if (bareHomeStack()) sourceRoute?.let { go(it) }
            vm.consumeBrowseRebuild()
        }
        if (openNowPlayingRequested) {
            if (nav.currentDestination?.route != Routes.NOW_PLAYING) go(Routes.NOW_PLAYING)
            vm.consumeOpenNowPlaying()
        }
    }
    val scope = rememberCoroutineScope()
    val playLast: () -> Unit = {
        scope.launch {
            when (vm.playback.resumeLast()) {
                ResumeResult.AUDIO -> openNowPlaying()
                ResumeResult.VIDEO -> {}
                ResumeResult.NONE -> Toast.makeText(ctx, "Nothing played yet — play something and this button will resume it", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val compact = width == DhvonWindowWidth.COMPACT
    // Now Playing is a full-screen stage on every size, so the rail / sidebar step aside for it (like the bottom bar does on phones).
    val showSideNav = !compact && route != Routes.NOW_PLAYING
    val sideNavigate: (String) -> Unit = { r -> if (r == Routes.SEARCH) go(r) else goTop(r) }
    // Emblem / mini-player: music that is already loaded opens Now Playing; anything else goes through the same resume path as the phone FAB.
    val openPlayer: () -> Unit = { if (playback.hasMedia && !playback.isVideo) openNowPlaying() else playLast() }

    Row(
        Modifier.fillMaxSize().background(p.background)
            // DeX / ChromeOS title bars must never clip the top of the content.
            .then(if (compact) Modifier else Modifier.windowInsetsPadding(WindowInsets.captionBar)),
    ) {
        if (showSideNav && width == DhvonWindowWidth.MEDIUM) {
            DhvonNavRail(route, playback.isPlaying, sideNavigate, openPlayer)
        }
        if (showSideNav && width == DhvonWindowWidth.EXPANDED) {
            DhvonSidebar(
                route, playback, sideNavigate, onSearch = { go(Routes.SEARCH) }, onOpenPlayer = openPlayer, onPlayLast = playLast,
                onPrevious = vm.playback::previous, onNext = vm.playback::next, onTogglePlay = vm.playback::togglePlayPause,
            )
        }
        Box(Modifier.weight(1f).fillMaxHeight()) {
            Scaffold(
                containerColor = p.background,
                contentWindowInsets = WindowInsets(0),
                bottomBar = {
                    Column(Modifier.background(p.background)) {
                        if (compact && topLevel) {
                            NavigationBar(containerColor = p.background, tonalElevation = 0.dp) {
                                items.forEach { item ->
                                    NavigationBarItem(
                                        selected = route == item.route, onClick = { goTop(item.route) },
                                        icon = { Icon(item.icon, item.label) }, label = { Text(item.label) },
                                        colors = NavigationBarItemDefaults.colors(
                                            selectedIconColor = p.accent, selectedTextColor = p.accent, indicatorColor = Color.Transparent,
                                            unselectedIconColor = p.textSecondary, unselectedTextColor = p.textSecondary,
                                        ),
                                    )
                                }
                            }
                        } else Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
                    }
                },
            ) { padding ->
                Box(Modifier.padding(padding).fillMaxSize()) {
                NavHost(nav, startDestination = Routes.HOME, modifier = Modifier.fillMaxSize()) {
                    composable(Routes.HOME) {
                        HomeScreen(onNavigate = ::go, onOpenFolder = { go(Routes.folder(it)) }, onOpenNowPlaying = { openNowPlaying() }, onSwitchTab = ::goTop)
                    }
                    composable(Routes.LIBRARY) {
                        LibraryScreen(onOpenFolder = { go(Routes.folder(it)) }, onSearch = { go(Routes.SEARCH) }, onPickFolder = onPickFolder, onOpenNowPlaying = { openNowPlaying() })
                    }
                    composable(Routes.PLAYLISTS) {
                        PlaylistsScreen(onOpenPlaylist = { go(Routes.playlist(it)) }, onOpenFolder = { go(Routes.folder(it)) }, onOpenNowPlaying = { openNowPlaying() })
                    }
                    composable(Routes.MORE) { MoreScreen(onNavigate = ::go, onSwitchTab = ::goTop) }
                    composable(Routes.FOLDER, arguments = listOf(navArgument("path") { type = NavType.StringType })) {
                        FolderBrowserScreen(onBack = { nav.popBackStack() }, onOpenNowPlaying = { openNowPlaying() })
                    }
                    composable(Routes.PLAYLIST, arguments = listOf(navArgument("id") { type = NavType.LongType })) {
                        PlaylistDetailScreen(onBack = { nav.popBackStack() }, onOpenNowPlaying = { openNowPlaying() })
                    }
                    composable(
                        Routes.NOW_PLAYING,
                        enterTransition = { slideInVertically { it } },
                        exitTransition = { slideOutVertically { it } },
                        popEnterTransition = { slideInVertically { it } },
                        popExitTransition = { slideOutVertically { it } },
                    ) { NowPlayingScreen(onBack = { leaveNowPlaying() }) }
                    composable(Routes.EQUALIZER) { EqualizerScreen(onBack = { nav.popBackStack() }) }
                    composable(Routes.SETTINGS) { SettingsScreen(onBack = { nav.popBackStack() }, onPickFolder = onPickFolder, onAbout = { go(Routes.ABOUT) }) }
                    composable(Routes.ABOUT) { AboutScreen(onBack = { nav.popBackStack() }) }
                    composable(Routes.SEARCH) { SearchScreen(onBack = { nav.popBackStack() }, onOpenNowPlaying = { openNowPlaying() }) }
                }
                // Sticky round button on the phone's main tabs (hidden on full-screen / detail screens so it never covers content).
                // Tablets and desktops carry the same emblem in the rail / sidebar instead.
                if (compact && topLevel) NavFab(playing = playback.isPlaying, onPlayLast = playLast, modifier = Modifier.fillMaxSize())
                }
            }
        }
    }
}
