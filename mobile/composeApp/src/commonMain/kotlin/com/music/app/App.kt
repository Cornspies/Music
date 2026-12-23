package com.music.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import coil3.ImageLoader
import coil3.compose.setSingletonImageLoaderFactory
import coil3.network.ktor3.KtorNetworkFetcherFactory
import com.music.app.state.AppModel
import com.music.app.ui.components.BackHandler
import com.music.app.ui.components.NowPlayingBar
import com.music.app.ui.components.OfflineBanner
import com.music.app.ui.components.SelectionBar
import com.music.app.ui.components.SheetHost
import com.music.app.ui.screens.AlbumScreen
import com.music.app.ui.screens.ArtistScreen
import com.music.app.ui.screens.DownloadsScreen
import com.music.app.ui.screens.DuplicatesScreen
import com.music.app.ui.screens.FavoritesScreen
import com.music.app.ui.screens.HistoryScreen
import com.music.app.ui.screens.HomeScreen
import com.music.app.ui.screens.LibraryScreen
import com.music.app.ui.screens.ListenInviteDialog
import com.music.app.ui.screens.ListenScreen
import com.music.app.ui.screens.LoginScreen
import com.music.app.ui.screens.MixScreen
import com.music.app.ui.screens.NowPlayingScreen
import com.music.app.ui.screens.PlaylistDetailScreen
import com.music.app.ui.screens.PlaylistsScreen
import com.music.app.ui.screens.ProfileScreen
import com.music.app.ui.screens.QueueScreen
import com.music.app.ui.screens.SearchScreen
import com.music.app.ui.screens.UploadScreen
import com.music.app.ui.theme.MusicTheme
import kotlinx.coroutines.flow.collectLatest

sealed interface Screen {
    // Lies over the whole app, and closes back to the screen below it.
    val overlay: Boolean get() = false

    data object Home : Screen
    data object Library : Screen
    data object Search : Screen
    data object Playlists : Screen
    data object Favorites : Screen
    data object Upload : Screen
    data object Downloads : Screen
    data object Profile : Screen
    data object History : Screen
    data object Duplicates : Screen
    data object NowPlaying : Screen {
        override val overlay get() = true
    }
    data object Queue : Screen {
        override val overlay get() = true
    }
    data object Listen : Screen
    data class PlaylistDetail(val id: String) : Screen
    data class Mix(val id: String) : Screen
    data class Artist(val name: String) : Screen
    data class Album(val name: String, val artist: String) : Screen
}

val LocalAppModel = staticCompositionLocalOf<AppModel> { error("AppModel is not provided") }

private var processModel: AppModel? = null

// The one AppModel of the process. The screens below use it, and so does
// CarPlay, which can start the app without them.
internal fun appModel(): AppModel = processModel ?: AppModel().also { processModel = it }

@Composable
fun App() {
    val model = remember { appModel() }

    setSingletonImageLoaderFactory { context ->
        ImageLoader.Builder(context)
            .components { add(KtorNetworkFetcherFactory(httpClient = { model.api.httpClient })) }
            .build()
    }

    val pendingLink = DeepLinks.pendingPlaylistId
    val pendingShare = DeepLinks.pendingShareToken
    val pendingListen = DeepLinks.pendingListenCode
    val pendingInvite = DeepLinks.pendingInviteCode
    LaunchedEffect(pendingLink, pendingShare, pendingListen, pendingInvite, model.user) {
        if (model.user == null) return@LaunchedEffect
        // One app, many self-hosted servers: a link from another server
        // can't be opened with this account.
        DeepLinks.rejectForeign(model.api.baseUrl)?.let { host ->
            val current = model.api.baseUrl.substringAfter("://").substringBefore('/')
            model.notify("That link is for $host. You're signed in to $current.")
            return@LaunchedEffect
        }
        DeepLinks.consume()?.let { model.openSharedPlaylist(it) }
        DeepLinks.consumeShareToken()?.let { model.openSharedTrack(it) }
        DeepLinks.consumeListenCode()?.let { model.listenInvite = it }
    }

    LifecycleResumeEffect(model) {
        model.onForeground()
        onPauseOrDispose {}
    }
    LifecycleStartEffect(model) {
        onStopOrDispose { model.onBackground() }
    }

    CompositionLocalProvider(LocalAppModel provides model) {
        MusicTheme {
            Root()
        }
    }
}

@Composable
private fun Root() {
    val model = LocalAppModel.current
    if (model.bootstrapping) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }
    if (model.user == null) {
        LoginScreen()
    } else {
        MainScreen()
    }
    val update = model.availableUpdate
    if (update != null && update.version != model.dismissedUpdateVersion && model.user != null) {
        val uriHandler = LocalUriHandler.current
        AlertDialog(
            onDismissRequest = { model.dismissUpdate() },
            title = { Text("Update available") },
            text = { Text("Music ${update.version} is on your server.") },
            confirmButton = {
                TextButton(onClick = {
                    model.updateDownloadUrl()?.let { uriHandler.openUri(it) }
                    model.dismissUpdate()
                }) { Text("Download") }
            },
            dismissButton = { TextButton(onClick = { model.dismissUpdate() }) { Text("Later") } },
        )
    }
    val news = model.whatsNew
    if (news != null && model.user != null) {
        AlertDialog(
            onDismissRequest = { model.dismissWhatsNew() },
            title = { Text("What's new in Music ${appVersionName().orEmpty()}") },
            text = { Text(news.joinToString("\n") { "• $it" }) },
            confirmButton = { TextButton(onClick = { model.dismissWhatsNew() }) { Text("OK") } },
        )
    }
    val invite = model.listenInvite
    if (invite != null && model.user != null) {
        ListenInviteDialog(invite, onDismiss = { model.listenInvite = null })
    }
    model.shareLinkError?.let { message ->
        AlertDialog(
            onDismissRequest = { model.shareLinkError = null },
            title = { Text("Couldn't open the link") },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { model.shareLinkError = null }) { Text("OK") } },
        )
    }
}

private class Tab(
    val screen: Screen,
    val label: String,
    val icon: ImageVector,
    val selectedIcon: ImageVector = icon,
)

private val TABS = listOf(
    Tab(Screen.Home, "Home", Icons.Filled.Home),
    Tab(Screen.Library, "Library", Icons.Filled.LibraryMusic),
    Tab(Screen.Search, "Search", Icons.Filled.Search),
    Tab(Screen.Playlists, "Playlists", Icons.AutoMirrored.Filled.QueueMusic),
    Tab(Screen.Favorites, "Favorites", Icons.Filled.FavoriteBorder, Icons.Filled.Favorite),
)

@Composable
private fun MainScreen() {
    val model = LocalAppModel.current
    val overlays = model.backStack.takeLastWhile { it.overlay }
    val shown = model.backStack.lastOrNull { !it.overlay } ?: Screen.Home

    BackHandler(enabled = model.backStack.size > 1) { model.pop() }

    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(model) {
        // The newest message is the one that matters: it doesn't wait for the last one to go.
        model.notices.collectLatest { notice ->
            val result = snackbar.showSnackbar(notice.text, notice.action, duration = SnackbarDuration.Short)
            if (result == SnackbarResult.ActionPerformed) notice.onAction()
        }
    }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            // Out of reach for a screen reader while something lies over it.
            modifier = if (overlays.isEmpty()) Modifier else Modifier.clearAndSetSemantics {},
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { if (overlays.isEmpty()) SnackbarHost(snackbar) },
            bottomBar = {
                Column {
                    SelectionBar()
                    if (model.currentTrack != null) {
                        NowPlayingBar()
                    }
                    BottomTabs()
                }
            },
        ) { padding ->
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                OfflineBanner()
                Box(Modifier.fillMaxSize()) { ScreenContent(shown) }
            }
        }

        OverlayTransition(Screen.NowPlaying, overlays) { NowPlayingScreen() }
        OverlayTransition(Screen.Queue, overlays) { QueueScreen() }

        if (overlays.isNotEmpty()) {
            // Clear of what the hand is on: the buttons of the player are at
            // the bottom, what plays in the queue is at the top.
            val place = if (overlays.last() == Screen.Queue) {
                Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
            } else {
                Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 48.dp)
            }
            SnackbarHost(snackbar, place)
        }
    }

    SheetHost()
}

@Composable
private fun OverlayTransition(screen: Screen, overlays: List<Screen>, content: @Composable () -> Unit) {
    AnimatedVisibility(
        visible = screen in overlays,
        modifier = if (overlays.lastOrNull() == screen) Modifier else Modifier.clearAndSetSemantics {},
        enter = slideInVertically(tween(260)) { it },
        exit = slideOutVertically(tween(220)) { it },
    ) { content() }
}

// Each screen keeps its state, such as how far it is scrolled, for as long as
// it is open or a tab.
@Composable
private fun ScreenContent(shown: Screen) {
    val model = LocalAppModel.current
    val states = rememberSaveableStateHolder()
    val kept = remember { mutableSetOf<String>() }
    val open = model.backStack.mapTo(HashSet()) { it.toString() }
    LaunchedEffect(open) {
        val closed = kept.filter { key -> key !in open && TABS.none { it.screen.toString() == key } }
        closed.forEach(states::removeState)
        kept -= closed.toSet()
        kept += open
    }
    states.SaveableStateProvider(shown.toString()) {
        when (shown) {
            Screen.Home, Screen.NowPlaying, Screen.Queue -> HomeScreen()
            Screen.Library -> LibraryScreen()
            Screen.Search -> SearchScreen()
            Screen.Playlists -> PlaylistsScreen()
            Screen.Favorites -> FavoritesScreen()
            Screen.Upload -> UploadScreen()
            Screen.Downloads -> DownloadsScreen()
            Screen.Profile -> ProfileScreen()
            Screen.History -> HistoryScreen()
            Screen.Duplicates -> DuplicatesScreen()
            Screen.Listen -> ListenScreen()
            is Screen.PlaylistDetail -> PlaylistDetailScreen(shown)
            is Screen.Mix -> MixScreen(shown)
            is Screen.Artist -> ArtistScreen(shown)
            is Screen.Album -> AlbumScreen(shown)
        }
    }
}

@Composable
private fun BottomTabs() {
    val model = LocalAppModel.current
    // Whatever was opened from a tab belongs to it.
    val open = model.backStack.first()
    ShortNavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
        TABS.forEach { tab ->
            val selected = open == tab.screen
            ShortNavigationBarItem(
                selected = selected,
                onClick = { model.selectTab(tab.screen) },
                icon = { Icon(if (selected) tab.selectedIcon else tab.icon, contentDescription = null) },
                label = { Text(tab.label) },
            )
        }
    }
}
