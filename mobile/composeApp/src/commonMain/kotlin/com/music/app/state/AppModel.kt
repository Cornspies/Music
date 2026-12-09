package com.music.app.state

import com.music.app.appVersionName
import com.music.app.whatsNew
import com.music.app.clearMediaCaches
import com.music.app.nowMs
import com.music.app.api.AppRelease
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.music.app.Screen
import com.music.app.DeepLinks
import com.music.app.api.ApiClient
import com.music.app.api.PlaybackPref
import com.music.app.api.HomeFeed
import com.music.app.api.HomeSuggestion
import com.music.app.api.AuthConfig
import com.music.app.api.ApiException
import com.music.app.api.DiscoverResult
import com.music.app.api.DiscoverSearch
import com.music.app.api.DiscoverSource
import com.music.app.api.Lyrics
import com.music.app.api.PlaybackState
import com.music.app.api.PlaylistImport
import com.music.app.api.Playlist
import com.music.app.api.PlaylistAddResult
import com.music.app.api.PlaylistDetail
import com.music.app.api.SearchResults
import com.music.app.api.Stats
import com.music.app.ui.components.AvatarCrop
import com.music.app.api.toPlaylist
import com.music.app.api.TokenStore
import com.music.app.api.Track
import com.music.app.api.User
import com.music.app.api.ServerDownException
import com.music.app.api.friendlyError
import com.music.app.offline.DownloadManager
import com.music.app.offline.DownloadState
import com.music.app.offline.OfflineStore
import com.music.app.offline.searchDownloads
import com.music.app.player.NowPlayingInfo
import com.music.app.player.PlayerController
import io.ktor.http.encodeURLPath
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.min
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlin.time.TimeMark
import kotlin.time.TimeSource

enum class RepeatMode { OFF, ALL, ONE }

enum class ShuffleMode { OFF, RANDOM, NO_REPEAT }

private const val KEY_SWIPE_TO_DELETE = "ui.swipeToDelete"
private const val KEY_SONGS_ONLY = "discover.songsOnly"
private const val HOME_RETRIES = 4
private const val HOME_RETRY_MS = 5_000L
private const val KEY_UPDATE_DISMISSED = "update.dismissed"
private const val KEY_VERSION_SEEN = "app.versionSeen"
private const val UPDATE_CHECK_INTERVAL_MS = 6L * 60 * 60 * 1000
private const val CHANGE_CHECK_INTERVAL_MS = 30_000L
private const val RECONNECT_CHECK_INTERVAL_MS = 60_000L
private const val PLAYBACK_SYNC_INTERVAL_MS = 5L * 60_000L
private const val SHUFFLE_HISTORY_MAX = 500
private const val SAVED_QUEUE_MAX = 500
private const val DEFAULT_LIBRARY_SORT = "created"
private val LIBRARY_SORTS = setOf("created", "title", "artist", "plays", "recent")
private const val PAUSE_SETTLE_MS = 2_000L

private const val SESSION_DRIFT_SEC = 1.5
private val SESSION_DRIFT_COOLDOWN = 5.seconds

private const val MEDIA_TOKEN_CHECK_INTERVAL_MS = 5L * 60_000L

class InsecureServerException(message: String) : Exception(message)

fun isPrivateHost(host: String): Boolean {
    val h = host.trim().trimStart('[').trimEnd(']').lowercase()
    if (h == "localhost" || h.endsWith(".local") || h == "::1") return true
    // Only an IPv6 address has a colon; names like "fdroid.org" start with "fd" too.
    if (':' in h && (h.startsWith("fc") || h.startsWith("fd") || h.startsWith("fe80:"))) return true
    val parts = h.split('.')
    if (parts.size != 4 || parts.any { it.toIntOrNull() == null }) return false
    val a = parts[0].toInt()
    val b = parts[1].toInt()
    return a == 10 || a == 127 || (a == 192 && b == 168) || (a == 172 && b in 16..31) || (a == 169 && b == 254)
}

fun insecureServerWarning(baseUrl: String): String? {
    val url = baseUrl.trim()
    if (!url.startsWith("http://", ignoreCase = true)) return null
    // The host of user:password@host:port; an IPv6 address comes in brackets.
    val authority = url.substring("http://".length).substringBefore('/').substringBefore('?').substringBefore('#')
        .substringAfterLast('@')
    val host = if (authority.startsWith("[")) authority.substringBefore(']') else authority.substringBefore(':')
    if (host.isBlank() || isPrivateHost(host)) return null
    return "Plain http:// outside your local network sends your password unencrypted. Use https://."
}

class AppModel(
    val store: TokenStore = TokenStore(),
    val player: PlayerController = PlayerController(),
) {
    val api = ApiClient(store)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val localStore = OfflineStore()

    val downloads = DownloadManager(api, localStore)

    private val _notices = MutableSharedFlow<String>(extraBufferCapacity = 8)

    val notices: SharedFlow<String> = _notices

    fun notify(message: String) {
        _notices.tryEmit(message)
    }

    val listen = ListenTogether(
        api = api,
        scope = scope,
        myId = { user?.id },
        follow = ::followSession,
        left = { message -> leftSession(message) },
        notify = ::notify,
    )

    var listenInvite by mutableStateOf<String?>(null)

    var swipeToDelete by mutableStateOf(localStore.loadMeta(KEY_SWIPE_TO_DELETE) == "1")
        private set

    fun updateSwipeToDelete(on: Boolean) {
        swipeToDelete = on
        localStore.saveMeta(KEY_SWIPE_TO_DELETE, if (on) "1" else null)
    }

    var whatsNew by mutableStateOf(
        whatsNew(localStore.loadMeta(KEY_VERSION_SEEN), appVersionName(), signedIn = store.loadToken() != null),
    )
        private set

    init {
        if (whatsNew == null) rememberVersion()
    }

    private fun rememberVersion() {
        appVersionName()?.let { localStore.saveMeta(KEY_VERSION_SEEN, it) }
    }

    fun dismissWhatsNew() {
        whatsNew = null
        rememberVersion()
    }

    var availableUpdate by mutableStateOf<AppRelease?>(null)
        private set
    var dismissedUpdateVersion by mutableStateOf(localStore.loadMeta(KEY_UPDATE_DISMISSED))
        private set
    private var lastUpdateCheckMs = 0L

    fun checkForUpdate() {
        if (offlineMode || user == null) return
        val current = appVersionName() ?: return
        lastUpdateCheckMs = nowMs()
        scope.launch {
            try {
                val check = api.appUpdate(current)
                availableUpdate = check.latest?.takeIf { check.updateAvailable }
            } catch (_: Exception) {}
        }
    }

    fun dismissUpdate() {
        val version = availableUpdate?.version ?: return
        localStore.saveMeta(KEY_UPDATE_DISMISSED, version)
        dismissedUpdateVersion = version
    }

    fun updateDownloadUrl(): String? = availableUpdate?.let { api.appDownloadUrl(it.fileName) }

    var offlineMode by mutableStateOf(false)
        private set

    // Why the server can't be reached, when the proxy said so: maintenance
    // (with a return time) or the server not responding. Only set in offline mode.
    var serverDown by mutableStateOf<ServerDownException?>(null)
        private set

    var reconnecting by mutableStateOf(false)
        private set

    var user by mutableStateOf<User?>(null)
        private set
    var bootstrapping by mutableStateOf(true)
        private set

    val backStack = mutableStateListOf<Screen>()

    var tracks by mutableStateOf<List<Track>?>(null)
        private set
    var tracksLoading by mutableStateOf(false)
        private set
    var tracksError by mutableStateOf<String?>(null)
        private set
    var tracksSort by mutableStateOf(DEFAULT_LIBRARY_SORT)
        private set

    var home by mutableStateOf<HomeFeed?>(null)
        private set
    private var homeJob: Job? = null
    var pendingDiscover by mutableStateOf<String?>(null)

    var stats by mutableStateOf<Stats?>(null)
        private set
    var statsLoading by mutableStateOf(false)
        private set
    var statsError by mutableStateOf<String?>(null)
        private set

    var favorites by mutableStateOf<List<Track>?>(null)
        private set
    var favoritesLoading by mutableStateOf(false)
        private set
    var favoritesError by mutableStateOf<String?>(null)
        private set

    var favoritesDownload by mutableStateOf<Pair<Int, Int>?>(null)
        private set
    var favoritesDownloadError by mutableStateOf<String?>(null)
        private set
    private var favoritesDownloadJob: Job? = null

    var playlists by mutableStateOf<List<Playlist>?>(null)
        private set
    var playlistsLoading by mutableStateOf(false)
        private set
    var playlistsError by mutableStateOf<String?>(null)
        private set

    var publicPlaylists by mutableStateOf<List<Playlist>>(emptyList())
        private set

    var playlistDetail by mutableStateOf<PlaylistDetail?>(null)
        private set
    var playlistDetailLoading by mutableStateOf(false)
        private set
    var playlistDetailError by mutableStateOf<String?>(null)
        private set

    var searchQuery by mutableStateOf("")
    var searchSource by mutableStateOf<String?>(null)
    var searchResults by mutableStateOf<SearchResults?>(null)
        private set
    var searchLoading by mutableStateOf(false)
        private set

    var currentTrack by mutableStateOf<Track?>(null)
        private set
    var queue by mutableStateOf<List<Track>>(emptyList())
        private set
    var queueIndex by mutableIntStateOf(0)
        private set

    private var shuffleOn by mutableStateOf(false)
    private var shuffleNoRepeatOn by mutableStateOf(false)
    val shuffle: Boolean get() = shuffleOn
    val shuffleMode: ShuffleMode
        get() = when {
            !shuffleOn -> ShuffleMode.OFF
            shuffleNoRepeatOn -> ShuffleMode.NO_REPEAT
            else -> ShuffleMode.RANDOM
        }
    private var repeatState by mutableStateOf(RepeatMode.OFF)
    var repeatMode: RepeatMode
        get() = repeatState
        set(value) {
            repeatState = value
            saveContextPref()
        }

    private val shuffleBack = ArrayDeque<String>()
    private val shuffleForward = ArrayDeque<String>()
    private val shufflePlayed = mutableSetOf<String>()
    private var playContext: String? = null
    private var contextPrefs: Map<String, PlaybackPref> = emptyMap()

    private val statsQueue = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init {
        backStack.add(Screen.Home)
        player.onEnded = { scope.launch { onTrackEnded() } }
        player.onNext = { scope.launch { next() } }
        player.onPrevious = { scope.launch { previous() } }

        scope.launch {
            while (true) {
                if (user != null && !offlineMode && api.mediaTokenNeedsRefresh) {
                    try { api.refreshMediaToken() } catch (_: Exception) {}
                }
                delay(MEDIA_TOKEN_CHECK_INTERVAL_MS.milliseconds)
            }
        }

        scope.launch {
            for (send in statsQueue) {
                try {
                    send()
                } catch (_: Exception) {}
            }
        }

        scope.launch {
            player.isPlaying.drop(1).collectLatest { playing ->
                if (listen.active) {
                    if (playing) {
                        listen.resumedHere()
                    } else if (!player.wantsToPlay() && !atEndOfTrack()) {
                        listen.stoppedHere()
                    }
                }
                if (playing) {
                    startListening()
                    while (true) {
                        delay(PLAYBACK_SYNC_INTERVAL_MS.milliseconds)
                        syncProgress()
                    }
                } else {
                    stopListening()
                    delay(PAUSE_SETTLE_MS.milliseconds)
                    flushListening()
                    savePlayback()
                }
            }
        }

        val token = store.loadToken()
        if (token.isNullOrBlank()) {
            bootstrapping = false
        } else {
            scope.launch {
                try {
                    val account = api.me()
                    downloads.signedIn(account)
                    user = account
                    offlineMode = false
                    onAuthenticated()
                } catch (e: Exception) {
                    // Only a refused token signs out: a server that's down or
                    // failing gets the downloads and a retry instead.
                    val signedOut = e is ApiException && e.status == 401
                    val cached = if (signedOut) null else downloads.cachedUser()
                    if (cached != null) {
                        user = cached
                        noteFailure(e as? ServerDownException ?: Exception(e))
                        onAuthenticated()
                    } else if (signedOut) {
                        store.saveToken(null)
                    }
                } finally {
                    bootstrapping = false
                }
            }
        }
    }

    suspend fun login(baseUrl: String, username: String, password: String, acceptInsecure: Boolean = false) {
        guardInsecure(baseUrl, acceptInsecure)
        api.baseUrl = baseUrl
        val response = api.login(username.trim(), password)
        downloads.signedIn(response.user)
        store.saveToken(response.token)
        user = response.user
        offlineMode = false
        onAuthenticated()
    }

    private fun guardInsecure(baseUrl: String, accepted: Boolean) {
        val warning = insecureServerWarning(baseUrl) ?: return
        if (!accepted) throw InsecureServerException(warning)
    }

    var authConfig by mutableStateOf(AuthConfig())
        private set

    fun loadAuthConfig(baseUrl: String) {
        scope.launch {
            api.baseUrl = baseUrl
            authConfig = runCatching { api.authConfig() }.getOrDefault(AuthConfig())
        }
    }

    suspend fun register(
        baseUrl: String,
        username: String,
        password: String,
        inviteCode: String? = null,
        acceptInsecure: Boolean = false,
    ) {
        guardInsecure(baseUrl, acceptInsecure)
        api.baseUrl = baseUrl
        val response = api.register(username.trim(), password, inviteCode?.takeIf { it.isNotBlank() })
        downloads.signedIn(response.user)
        store.saveToken(response.token)
        user = response.user
        offlineMode = false
        onAuthenticated()
    }

    suspend fun updateAvatar(
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
        crop: AvatarCrop? = null,
    ) {
        val updated = api.uploadAvatar(fileName, mimeType, bytes, crop)
        user = updated
        downloads.cacheUser(updated)
        loadLibrary()
    }

    suspend fun clearAvatar() {
        val updated = api.deleteAvatar()
        user = updated
        downloads.cacheUser(updated)
        loadLibrary()
    }

    suspend fun logoutEverywhere() {
        api.logoutEverywhere()
        logout()
    }

    suspend fun renameAccount(username: String, password: String) {
        user = api.renameAccount(username, password)
    }

    suspend fun deleteAccount(password: String) {
        api.deleteAccount(password)
        logout()
    }

    fun logout() = signOut(keepOfflineData = false)

    // A session that ended by itself keeps the offline data: it is there again
    // when the same account signs back in, and cleared if another one does.
    private fun signOut(keepOfflineData: Boolean) {
        listen.signedOut()
        listenInvite = null
        favoritesDownloadJob?.cancel()
        favoritesDownloadError = null
        store.saveToken(null)
        api.clearMediaToken()
        if (!keepOfflineData) {
            downloads.clearForLogout()
            scope.launch { try { clearMediaCaches() } catch (_: Exception) {} }
        }
        offlineMode = false
        serverDown = null
        user = null
        player.pause()
        listening = null
        unreportedListening = 0.0
        currentTrack = null
        queue = emptyList()
        queueIndex = 0
        lastSavedQueueIds = emptyList()
        lastSavedTrackId = null
        backStack.clear()
        backStack.add(Screen.Home)
        tracks = null
        stats = null
        favorites = null
        playlists = null
        publicPlaylists = emptyList()
        playlistDetail = null
        searchQuery = ""
        searchSource = null
        searchResults = null
    }

    private fun onAuthenticated() {
        backStack.clear()
        backStack.add(Screen.Home)
        scope.launch {
            if (!offlineMode) try { api.refreshMediaToken() } catch (_: Exception) {}
            refreshAll()
            if (offlineMode || !listen.restore()) restorePlayback()
            if (!offlineMode) downloads.syncAll()
        }
        checkForUpdate()
    }

    fun refreshAll() {
        scope.launch {
            runCatching { api.playbackPrefs() }.onSuccess { list -> contextPrefs = list.associateBy { it.context } }
        }
        scope.launch {
            runCatching { api.userPrefs() }.onSuccess { prefs ->
                tracksSort = prefs["librarySort"]?.takeIf { it in LIBRARY_SORTS } ?: DEFAULT_LIBRARY_SORT
            }
            loadLibraryInternal(tracksSort)
        }
        scope.launch { loadStatsInternal() }
        scope.launch { loadFavoritesInternal() }
        scope.launch { loadPlaylistsInternal() }
    }

    fun loadHome() {
        homeJob?.cancel()
        homeJob = scope.launch {
            var tries = 0
            while (true) {
                val feed = runCatching { api.home() }.getOrNull() ?: break
                home = feed
                if (!feed.pending || tries++ >= HOME_RETRIES) break
                delay(HOME_RETRY_MS)
            }
        }
    }

    fun openArtist(name: String) {
        if (backStack.lastOrNull() == Screen.NowPlaying) pop()
        push(Screen.Artist(name))
    }

    fun openAlbum(name: String, artist: String) {
        if (backStack.lastOrNull() == Screen.NowPlaying) pop()
        push(Screen.Album(name, artist))
    }

    fun openSuggestion(suggestion: HomeSuggestion) {
        if (suggestion.trackCount > 0) return openArtist(suggestion.name)
        loadDiscoverSources()
        pendingDiscover = suggestion.name
        selectTab(Screen.Search)
    }

    fun push(screen: Screen) {
        if (backStack.lastOrNull() != screen) {
            if (screen != Screen.NowPlaying) clearSelection()
            backStack.add(screen)
        }
    }

    fun pop() {
        if (backStack.size > 1) {
            if (backStack.last() != Screen.NowPlaying) clearSelection()
            backStack.removeAt(backStack.size - 1)
        }
    }

    fun selectTab(screen: Screen) {
        if (backStack.size == 1 && backStack[0] == screen) return
        clearSelection()
        backStack.clear()
        backStack.add(screen)
    }

    fun loadLibrary(sort: String = tracksSort) {
        tracksSort = sort
        scope.launch { loadLibraryInternal(sort) }
    }

    fun setLibrarySort(sort: String) {
        if (sort !in LIBRARY_SORTS) return
        loadLibrary(sort)
        scope.launch { try { api.saveUserPref("librarySort", sort) } catch (_: Exception) {} }
    }

    private suspend fun loadLibraryInternal(sort: String) {
        tracksLoading = true
        tracksError = null
        try {
            val loaded = api.tracks(sort = sort)
            tracks = loaded
            downloads.refreshFrom(loaded)
            noteOnline()
        } catch (e: Exception) {
            if (noteFailure(e)) {
                tracks = downloads.tracks
                tracksError = null
            } else {
                tracksError = friendlyError(e)
            }
        } finally {
            tracksLoading = false
        }
    }

    private fun noteOnline() {
        if (!offlineMode) return
        offlineMode = false
        serverDown = null
        refreshMediaTokenIfDue()
    }

    private fun refreshMediaTokenIfDue() {
        if (user == null || offlineMode || !api.mediaTokenNeedsRefresh) return
        scope.launch { try { api.refreshMediaToken() } catch (_: Exception) {} }
    }

    private fun noteFailure(e: Exception): Boolean {
        if (e is ApiException) return false
        offlineMode = true
        serverDown = e as? ServerDownException
        watchForReconnect()
        return true
    }

    private var foreground = true
    private var reconnectWatch: Job? = null

    // Checks back every minute while offline and on screen, so the app is
    // online again by itself once maintenance is over.
    private fun watchForReconnect() {
        if (reconnectWatch?.isActive == true) return
        reconnectWatch = scope.launch {
            while (offlineMode && user != null) {
                delay(RECONNECT_CHECK_INTERVAL_MS.milliseconds)
                if (foreground && offlineMode && user != null && !reconnecting) reconnectNow()
            }
        }
    }

    fun reconnect() {
        scope.launch { reconnectNow() }
    }

    private suspend fun reconnectNow() {
        if (reconnecting) return
        reconnecting = true
        try {
            user = api.me()
            downloads.cacheUser(user!!)
            offlineMode = false
            serverDown = null
            try { api.refreshMediaToken() } catch (_: Exception) {}
            refreshAll()
        } catch (e: Exception) {
            if (e is ApiException && e.status == 401) {
                signOut(keepOfflineData = true)
            } else {
                noteFailure(e)
            }
        } finally {
            reconnecting = false
        }
    }

    fun loadStats() {
        scope.launch { loadStatsInternal() }
    }

    private suspend fun loadStatsInternal() {
        statsLoading = true
        statsError = null
        try {
            stats = api.stats()
            noteOnline()
        } catch (e: Exception) {
            if (noteFailure(e)) {
                val offline = downloads.tracks
                stats = Stats(
                    trackCount = offline.size,
                    totalDuration = offline.sumOf { it.duration },
                    artistCount = offline.map { it.artist }.filter { it.isNotBlank() }.distinct().size,
                    albumCount = offline.map { it.album }.filter { it.isNotBlank() }.distinct().size,
                    favoriteCount = offline.count { it.isFavorite },
                    playlistCount = downloads.downloadedPlaylists.size,
                    mostPlayed = offline.sortedByDescending { it.plays }.take(10),
                )
                statsError = null
            } else {
                statsError = friendlyError(e)
            }
        } finally {
            statsLoading = false
        }
    }

    fun loadFavorites() {
        scope.launch { loadFavoritesInternal() }
    }

    private suspend fun loadFavoritesInternal() {
        favoritesLoading = true
        favoritesError = null
        try {
            val loaded = api.favorites()
            favorites = loaded
            downloads.refreshFrom(loaded)
            noteOnline()
        } catch (e: Exception) {
            if (noteFailure(e)) {
                favorites = downloads.tracks.filter { it.isFavorite }
                favoritesError = null
            } else {
                favoritesError = friendlyError(e)
            }
        } finally {
            favoritesLoading = false
        }
    }

    fun downloadAllFavorites() {
        val tracks = favorites ?: return
        if (favoritesDownloadJob?.isActive == true) return
        favoritesDownloadError = null
        favoritesDownloadJob = scope.launch {
            try {
                downloads.downloadTracks(tracks) { done, total -> favoritesDownload = done to total }
            } finally {
                favoritesDownload = null
            }
            val failed = tracks.count { downloads.stateOf(it.id) == DownloadState.FAILED }
            favoritesDownloadError = when {
                downloads.waitingForWifi -> "Waiting for Wi-Fi."
                failed == 1 -> "1 track couldn't be downloaded."
                failed > 1 -> "$failed tracks couldn't be downloaded."
                else -> null
            }
        }
    }

    fun stopFavoritesDownload() {
        favoritesDownloadJob?.cancel()
    }

    fun removeFavoriteDownloads() {
        val tracks = favorites ?: return
        downloads.removeTracks(tracks.map { it.id })
        favoritesDownloadError = null
    }

    fun loadPlaylists() {
        scope.launch { loadPlaylistsInternal() }
    }

    private suspend fun loadPlaylistsInternal() {
        playlistsLoading = true
        playlistsError = null
        try {
            playlists = api.playlists()
            publicPlaylists = runCatching { api.publicPlaylists() }.getOrDefault(emptyList())
            downloads.cachePlaylists(playlists ?: emptyList())
            noteOnline()
        } catch (e: Exception) {
            if (noteFailure(e)) {
                playlists = downloads.offlinePlaylists()
                publicPlaylists = emptyList()
                playlistsError = null
            } else {
                playlistsError = friendlyError(e)
            }
        } finally {
            playlistsLoading = false
        }
    }

    suspend fun setPlaylistPinned(id: String, pinned: Boolean) {
        if (pinned) api.pinPlaylist(id) else api.unpinPlaylist(id)
        loadPlaylistsInternal()
        if (playlistDetail?.id == id) loadPlaylistInternal(id)
    }

    suspend fun setPlaylistCover(
        id: String,
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
        crop: AvatarCrop,
    ) {
        api.uploadPlaylistCover(id, fileName, mimeType, bytes, crop)
        loadPlaylistsInternal()
        if (playlistDetail?.id == id) loadPlaylistInternal(id)
    }

    suspend fun clearPlaylistCover(id: String) {
        api.deletePlaylistCover(id)
        loadPlaylistsInternal()
        if (playlistDetail?.id == id) loadPlaylistInternal(id)
    }

    suspend fun setPlaylistPublic(id: String, isPublic: Boolean) {
        api.setPlaylistPublic(id, isPublic)
        loadPlaylistsInternal()
        if (playlistDetail?.id == id) loadPlaylistInternal(id)
    }

    fun loadPlaylist(id: String) {
        scope.launch { loadPlaylistInternal(id) }
    }

    private suspend fun loadPlaylistInternal(id: String) {
        playlistDetailLoading = true
        playlistDetailError = null
        try {
            playlistDetail = api.playlist(id)
            noteOnline()
        } catch (e: Exception) {
            val cached = if (noteFailure(e)) downloads.offlinePlaylistDetail(id) else null
            if (cached != null) {
                playlistDetail = cached
                playlistDetailError = null
            } else {
                playlistDetailError = if (offlineMode) {
                    "This playlist isn't downloaded"
                } else {
                    friendlyError(e)
                }
            }
        } finally {
            playlistDetailLoading = false
        }
    }

    suspend fun downloadPlaylistById(
        playlist: Playlist,
        progress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ) {
        val detail = api.playlist(playlist.id)
        downloads.downloadPlaylist(detail.toPlaylist(), detail.tracks, progress)
    }

    suspend fun trackCopies(track: Track): List<Track> = api.trackCopies(track.id)

    suspend fun deleteTrack(track: Track, into: Track? = null) {
        api.deleteTrack(track.id, into?.id)
        tracks = tracks?.filterNot { it.id == track.id }
        favorites = favorites?.filterNot { it.id == track.id }
        playlistDetail = playlistDetail?.let { d ->
            d.copy(tracks = d.tracks.filterNot { it.id == track.id })
        }
        searchResults = searchResults?.let { r ->
            r.copy(tracks = r.tracks.filterNot { it.id == track.id })
        }
        downloads.remove(track.id)
        if (into == null) return loadStats()
        refreshAll()
        playlistDetail?.id?.let(::loadPlaylist)
    }

    suspend fun shareLinkFor(track: Track): Pair<String, String?> {
        val share = api.trackShare(track.id) ?: api.createTrackShare(track.id)
        return DeepLinks.trackShareUrl(api.baseUrl, share.token) to share.expiresAt
    }

    suspend fun stopSharing(track: Track) {
        api.deleteTrackShare(track.id)
    }

    var shareLinkError by mutableStateOf<String?>(null)

    fun openSharedTrack(token: String) {
        scope.launch {
            try {
                val track = api.sharedTrack(token)
                playTrack(track, listOf(track))
            } catch (e: Exception) {
                shareLinkError = friendlyError(e)
            }
        }
    }

    fun openSharedPlaylist(id: String) {
        backStack.clear()
        backStack.add(Screen.Home)
        backStack.add(Screen.PlaylistDetail(id))
        loadPlaylist(id)
    }

    private var lastSearchQuery = ""

    fun search(query: String) {
        val q = query.trim()
        lastSearchQuery = q
        if (offlineMode) {
            searchResults = searchOffline(q)
            return
        }
        scope.launch {
            searchLoading = true
            try {
                val found = api.search(q)
                if (q == lastSearchQuery) searchResults = found
            } catch (e: Exception) {
                if (noteFailure(e) && q == lastSearchQuery) searchResults = searchOffline(q)
            } finally {
                searchLoading = false
            }
        }
    }

    fun searchAllTracks() {
        val query = lastSearchQuery
        if (query.isEmpty()) return
        scope.launch {
            searchLoading = true
            try {
                val all = api.search(query, allTracks = true)
                if (query == lastSearchQuery) searchResults = all
            } catch (e: Exception) {
                if (noteFailure(e) && query == lastSearchQuery) searchResults = searchOffline(query)
            } finally {
                searchLoading = false
            }
        }
    }

    private fun searchOffline(query: String): SearchResults =
        searchDownloads(query, downloads.tracks, downloads.downloadedPlaylists)

    fun clearSearch() {
        searchResults = null
    }

    var discoverSources by mutableStateOf<List<DiscoverSource>?>(null)
        private set
    var discoverResults by mutableStateOf<DiscoverSearch?>(null)
        private set
    var discoverLoading by mutableStateOf(false)
        private set
    var discoverError by mutableStateOf<String?>(null)
        private set
    private var discoverQuery: Triple<String, String, Boolean>? = null

    private var songsOnlyState by mutableStateOf(localStore.loadMeta(KEY_SONGS_ONLY) == "1")
    var discoverSongsOnly: Boolean
        get() = songsOnlyState
        set(value) {
            songsOnlyState = value
            localStore.saveMeta(KEY_SONGS_ONLY, if (value) "1" else null)
        }

    private fun songsOnlyFor(source: String): Boolean =
        discoverSongsOnly && discoverSources?.firstOrNull { it.key == source }?.songs == true

    fun loadDiscoverSources() {
        if (discoverSources != null) return
        scope.launch {
            discoverSources = runCatching { api.discoverSources() }.getOrDefault(emptyList())
        }
    }

    fun discoverSearch(source: String, query: String) {
        val q = query.trim()
        val songs = songsOnlyFor(source)
        val key = Triple(source, q, songs)
        discoverQuery = key
        scope.launch {
            discoverLoading = true
            discoverError = null
            try {
                val r = api.discoverSearch(source, q, songsOnly = songs)
                if (discoverQuery == key) discoverResults = r
            } catch (e: Exception) {
                if (discoverQuery == key) discoverError = friendlyError(e)
            } finally {
                discoverLoading = false
            }
        }
    }

    fun discoverLoadMore() {
        val key = discoverQuery ?: return
        val (source, q, songs) = key
        val current = discoverResults ?: return
        if (discoverLoading || !current.hasMore) return
        scope.launch {
            discoverLoading = true
            try {
                val next = api.discoverSearch(source, q, current.page + 1, songs)
                if (discoverQuery == key) {
                    discoverResults = next.copy(results = current.results + next.results)
                }
            } catch (_: Exception) {} finally {
                discoverLoading = false
            }
        }
    }

    fun clearDiscover() {
        discoverQuery = null
        discoverResults = null
        discoverError = null
    }

    suspend fun discoverAdd(result: DiscoverResult): Track {
        val track = api.discoverAdd(result.source, result.id)
        discoverResults = discoverResults?.let { r ->
            r.copy(results = r.results.map { if (it.id == result.id) it.copy(trackId = track.id) else it })
        }
        loadLibrary()
        return track
    }

    var playlistImports by mutableStateOf<List<PlaylistImport>>(emptyList())
        private set
    private var dismissedImports by mutableStateOf<Set<String>>(emptySet())
    private var importsFinishedSeen = mutableSetOf<String>()
    private var importPolling = false

    val shownImports: List<PlaylistImport> get() = playlistImports.filter { it.id !in dismissedImports }

    fun loadImports() {
        if (importPolling) return
        importPolling = true
        scope.launch {
            try {
                while (true) {
                    val list = try {
                        api.discoverImports()
                    } catch (_: Exception) {
                        delay(10.seconds)
                        continue
                    }
                    playlistImports = list
                    for (job in list) {
                        if (!job.active && importsFinishedSeen.add(job.id)) loadPlaylists()
                    }
                    if (list.none { it.active }) break
                    delay(2.seconds)
                }
            } finally {
                importPolling = false
            }
        }
    }

    suspend fun startImport(source: String, url: String): PlaylistImport {
        val job = api.discoverImport(source, url)
        if (playlistImports.none { it.id == job.id }) playlistImports = listOf(job) + playlistImports
        dismissedImports = dismissedImports - job.id
        loadImports()
        return job
    }

    fun cancelImport(id: String) {
        scope.launch {
            try { api.cancelImport(id) } catch (_: Exception) {}
            loadImports()
        }
    }

    fun dismissImport(id: String) {
        dismissedImports = dismissedImports + id
    }

    suspend fun createPlaylist(name: String): Playlist {
        val created = api.createPlaylist(name.trim())
        loadPlaylists()
        return created
    }

    fun deletePlaylist(id: String) {
        scope.launch {
            try {
                api.deletePlaylist(id)
                if (playlistDetail?.id == id) {
                    playlistDetail = null
                    if (backStack.lastOrNull() == Screen.PlaylistDetail(id)) pop()
                }
                loadPlaylists()
            } catch (e: Exception) {
                playlistsError = friendlyError(e)
            }
        }
    }

    var selectedIds by mutableStateOf<Set<String>>(emptySet())
        private set
    var selectionContext by mutableStateOf<List<Track>>(emptyList())
        private set
    var selectionRemove by mutableStateOf<((String) -> Unit)?>(null)
        private set
    val selecting: Boolean get() = selectedIds.isNotEmpty()

    fun toggleSelected(track: Track, context: List<Track>, remove: ((String) -> Unit)? = null) {
        val sameList = selectionContext === context ||
            selectedIds.all { id -> context.any { it.id == id } }
        val base = if (sameList) selectedIds else emptySet()
        selectedIds = if (track.id in base) base - track.id else base + track.id
        selectionContext = context
        selectionRemove = remove
    }

    fun selectAll() {
        selectedIds = selectionContext.map { it.id }.toSet()
    }

    fun clearSelection() {
        if (selectedIds.isEmpty() && selectionContext.isEmpty()) return
        selectedIds = emptySet()
        selectionContext = emptyList()
        selectionRemove = null
    }

    fun selectedTracks(): List<Track> =
        selectionContext.filter { it.id in selectedIds }.distinctBy { it.id }

    suspend fun addTracksToPlaylist(playlistId: String, tracks: List<Track>): PlaylistAddResult {
        val result = api.addPlaylistTracks(playlistId, tracks.map { it.id })
        if (playlistDetail?.id == playlistId) loadPlaylistInternal(playlistId)
        loadPlaylistsInternal()
        return result
    }

    fun removeTrackFromPlaylist(playlistId: String, trackId: String) {
        scope.launch {
            try {
                api.removePlaylistTrack(playlistId, trackId)
                val detail = playlistDetail
                if (detail?.id == playlistId) {
                    playlistDetail = api.playlist(playlistId)
                }
                loadPlaylists()
            } catch (e: Exception) {
                playlistDetailError = friendlyError(e)
            }
        }
    }

    fun playTrack(track: Track, context: List<Track>, playContext: String? = null) {
        if (listen.active) return listen.add(listOf(track), "now")
        resetShuffleHistory()
        applyContext(playContext)
        val idx = context.indexOfFirst { it.id == track.id }
        queue = if (idx >= 0) context else listOf(track)
        queueIndex = if (idx >= 0) idx else 0
        startCurrent()
    }

    fun playAll(context: List<Track>, index: Int = 0, playContext: String? = null, shuffled: Boolean = false) {
        if (context.isEmpty()) return
        if (listen.active) {
            val list = if (shuffled) context.shuffled() else context.drop(index.coerceIn(0, context.lastIndex))
            return listen.add(list, "now")
        }
        resetShuffleHistory()
        applyContext(playContext)
        queue = context
        queueIndex = if (shuffled) Random.nextInt(context.size) else index.coerceIn(0, context.lastIndex)
        startCurrent()
        if (shuffled && !shuffleOn) setShuffleMode(ShuffleMode.RANDOM)
    }

    fun playNext(tracks: List<Track>) = enqueue(tracks, next = true)

    fun addToQueue(tracks: List<Track>) = enqueue(tracks, next = false)

    private fun enqueue(tracks: List<Track>, next: Boolean) {
        if (tracks.isEmpty()) return
        if (listen.active) return listen.add(tracks, if (next) "next" else "end")
        if (currentTrack == null || queue.isEmpty()) return playAll(tracks)
        val at = if (next) (queueIndex + 1).coerceIn(0, queue.size) else queue.size
        queue = queue.take(at) + tracks + queue.drop(at)
        if (next) {
            // Shuffle picks at random, so these go on top of what it plays first.
            if (shuffle) tracks.asReversed().forEach { shuffleForward.addLast(it.id) }
            prefetchNeighbours()
        }
        savePlayback()
        val what = if (tracks.size == 1) "“${tracks[0].title}”" else "${tracks.size} songs"
        notify(if (next) "Playing $what next" else "Added $what to the queue")
    }

    fun cycleShuffle() {
        setShuffleMode(
            when (shuffleMode) {
                ShuffleMode.OFF -> ShuffleMode.RANDOM
                ShuffleMode.RANDOM -> ShuffleMode.NO_REPEAT
                ShuffleMode.NO_REPEAT -> ShuffleMode.OFF
            },
        )
    }

    fun setShuffleMode(mode: ShuffleMode) {
        resetShuffleHistory()
        shuffleOn = mode != ShuffleMode.OFF
        shuffleNoRepeatOn = mode == ShuffleMode.NO_REPEAT
        queue.getOrNull(queueIndex)?.let { notePlayed(it.id) }
        saveContextPref()
    }

    private fun applyContext(context: String?) {
        playContext = context
        val pref = context?.let { contextPrefs[it] } ?: return
        shuffleOn = pref.shuffle != "off"
        shuffleNoRepeatOn = pref.shuffle == "norepeat"
        repeatState = when (pref.repeat) {
            "all" -> RepeatMode.ALL
            "one" -> RepeatMode.ONE
            else -> RepeatMode.OFF
        }
    }

    private fun saveContextPref() {
        val context = playContext ?: return
        if (listen.active) return
        val pref = PlaybackPref(
            context = context,
            shuffle = when (shuffleMode) {
                ShuffleMode.OFF -> "off"
                ShuffleMode.RANDOM -> "random"
                ShuffleMode.NO_REPEAT -> "norepeat"
            },
            repeat = when (repeatState) {
                RepeatMode.OFF -> "off"
                RepeatMode.ALL -> "all"
                RepeatMode.ONE -> "one"
            },
        )
        contextPrefs = contextPrefs + (context to pref)
        scope.launch { try { api.savePlaybackPref(pref) } catch (_: Exception) {} }
    }

    private fun startCurrent() {
        queue.getOrNull(queueIndex)?.let { notePlayed(it.id) }
        val track = loadCurrent(autoplay = true) ?: return
        countPlay(track)
        savePlayback(position = 0.0)
    }

    private fun countPlay(track: Track) {
        statsQueue.trySend {
            api.reportPlay(track.id)
            bumpPlays(track.id)
        }
    }

    private fun loadCurrent(autoplay: Boolean): Track? {
        val track = queue.getOrNull(queueIndex) ?: return null
        stopListening()
        flushListening()
        currentTrack = track
        prefetchNeighbours()
        val source = downloads.localPathFor(track.id) ?: api.trackStreamUrl(track)
        player.load(
            source,
            autoplay = autoplay,
            info = NowPlayingInfo(
                id = track.id,
                title = track.title,
                artist = track.artist.ifBlank { "Unknown artist" },
                album = track.album,
                durationSec = track.duration,
                artworkUrl = downloads.coverPath(track.id)?.takeIf { track.hasCover }?.let { "file://" + it.encodeURLPath() }
                    ?: if (track.hasCover && !offlineMode) api.coverUrl(track.id) else null,
            ),
        )
        if (autoplay) startListening(fromSec = 0.0)
        return track
    }

    private val waveforms = mutableStateMapOf<String, List<Int>>()

    private val waveformRequests = mutableSetOf<String>()

    private fun waveformKey(track: Track) = "${track.id}:${track.updatedAt}"

    fun waveformFor(track: Track): List<Int>? = waveforms[waveformKey(track)]

    fun loadWaveform(track: Track) {
        if (!track.hasWaveform || offlineMode) return
        val key = waveformKey(track)
        if (key in waveforms || !waveformRequests.add(key)) return
        scope.launch {
            try {
                runCatching { api.waveform(track.id) }.getOrNull()?.let { waveforms[key] = it }
            } finally {
                waveformRequests.remove(key)
            }
        }
    }

    private val lyrics = mutableStateMapOf<String, Lyrics>()
    private val lyricsRequests = mutableSetOf<String>()

    fun lyricsFor(track: Track): Lyrics? = lyrics[track.id]

    private val lyricsMissAt = mutableMapOf<String, Long>()

    fun loadLyrics(track: Track) {
        if (offlineMode) {
            if (lyrics[track.id] == null) downloads.savedLyrics(track.id)?.let { lyrics[track.id] = it }
            return
        }
        val cached = lyrics[track.id]
        val missFresh = (lyricsMissAt[track.id] ?: 0L) > nowMs() - 5 * 60_000
        if (cached != null && (cached.found || missFresh)) return
        if (!lyricsRequests.add(track.id)) return
        scope.launch {
            try {
                val fetched = runCatching { api.lyrics(track.id) }.getOrNull()
                fetched?.let { downloads.rememberLyrics(track.id, it) }
                (fetched ?: downloads.savedLyrics(track.id))?.let {
                    lyrics[track.id] = it
                    if (!it.found) lyricsMissAt[track.id] = nowMs()
                }
            } finally {
                lyricsRequests.remove(track.id)
            }
        }
    }

    private fun prefetchNeighbours() {
        if (queue.isEmpty()) return
        listOf(queueIndex, queueIndex + 1, queueIndex - 1)
            .map { (it + queue.size) % queue.size }
            .distinct()
            .mapNotNull { queue.getOrNull(it) }
            .forEach {
                loadWaveform(it)
                loadLyrics(it)
            }
    }


    fun togglePlayPause() {
        if (listen.active) return listen.togglePlay(playingHere = player.isPlaying.value)
        if (player.isPlaying.value) player.pause() else player.play()
    }

    fun next() = if (listen.active) listen.next() else advance(auto = false)

    private fun advance(auto: Boolean) {
        if (queue.isEmpty()) return
        val i = if (shuffle && queue.size > 1) {
            forwardIndex().takeIf { it >= 0 } ?: pickShuffled(wrap = !auto || repeatMode == RepeatMode.ALL)
        } else {
            queueIndex + 1
        }
        when {
            i < 0 -> {
                player.pause()
                player.seekTo(0.0)
            }
            i < queue.size -> {
                noteShuffleMove(queue.getOrNull(queueIndex)?.id, queue[i].id)
                queueIndex = i
                startCurrent()
            }
            !auto -> {
                queueIndex = 0
                startCurrent()
            }
            repeatMode == RepeatMode.ALL -> {
                queueIndex = 0
                startCurrent()
            }
            else -> {
                player.pause()
                player.seekTo(0.0)
            }
        }
    }

    private fun resetShuffleHistory() {
        shuffleBack.clear()
        shuffleForward.clear()
        shufflePlayed.clear()
    }

    private fun notePlayed(id: String) {
        if (shuffleOn && shuffleNoRepeatOn) shufflePlayed.add(id)
    }

    private fun pickShuffled(wrap: Boolean): Int {
        if (!shuffleNoRepeatOn) return randomOtherIndex()
        var fresh = queue.indices.filter { it != queueIndex && queue[it].id !in shufflePlayed }
        if (fresh.isEmpty()) {
            if (!wrap) return -1
            val current = queue.getOrNull(queueIndex)?.id
            shufflePlayed.clear()
            current?.let { shufflePlayed.add(it) }
            fresh = queue.indices.filter { it != queueIndex && queue[it].id != current }
            if (fresh.isEmpty()) return -1
        }
        return fresh[Random.nextInt(fresh.size)]
    }

    private fun noteShuffleMove(fromId: String?, toId: String) {
        if (!shuffle || fromId == null) return
        // Before the check below: the song playing now can be queued to play next too.
        if (shuffleForward.lastOrNull() == toId) shuffleForward.removeLast()
        else if (fromId != toId) shuffleForward.clear()
        if (fromId == toId) return
        shuffleBack.addLast(fromId)
        if (shuffleBack.size > SHUFFLE_HISTORY_MAX) shuffleBack.removeFirst()
    }

    private fun forwardIndex(): Int {
        while (shuffleForward.isNotEmpty()) {
            val id = shuffleForward.last()
            // The queue can hold a song twice: the copy after the current one first.
            val idx = (queueIndex + 1 until queue.size).firstOrNull { queue[it].id == id }
                ?: (0 until queueIndex).firstOrNull { queue[it].id == id }
            if (idx != null) return idx
            shuffleForward.removeLast()
        }
        return -1
    }

    private fun randomOtherIndex(): Int {
        var candidate = queueIndex
        while (candidate == queueIndex) candidate = Random.nextInt(queue.size)
        return candidate
    }

    fun previous(restartFirst: Boolean = true) {
        if (listen.active) return listen.previous()
        if (queue.isEmpty()) return
        if (restartFirst && player.currentPositionSec() > 3.0) {
            seekTo(0.0)
            return
        }
        if (shuffle) {
            val currentId = queue.getOrNull(queueIndex)?.id
            while (shuffleBack.isNotEmpty()) {
                val id = shuffleBack.removeLast()
                val idx = queue.indexOfFirst { it.id == id }
                if (idx >= 0 && idx != queueIndex) {
                    if (currentId != null) shuffleForward.addLast(currentId)
                    queueIndex = idx
                    startCurrent()
                    return
                }
            }
            seekTo(0.0)
            return
        }
        queueIndex = if (queueIndex > 0) queueIndex - 1 else queue.lastIndex
        startCurrent()
    }

    fun seekTo(seconds: Double) {
        if (listen.active) return listen.seek(seconds)
        seekHere(seconds)
        savePlayback(position = seconds)
    }

    private fun seekHere(seconds: Double) {
        val wasListening = listening != null
        stopListening()
        player.seekTo(seconds)
        if (wasListening) startListening(fromSec = seconds)
    }

    private var sessionEntryId: String? = null
    private var sessionCountedEntry: String? = null
    private var lastDriftSeek: TimeMark? = null

    private fun followSession(how: Follow) {
        val st = listen.session ?: return
        val entries = listen.entries
        if (queue !== listen.queueTracks) queue = listen.queueTracks
        val index = entries.indexOfFirst { it.id == st.current }
        if (index < 0) {
            sessionEntryId = null
            queueIndex = 0
            if (currentTrack != null) {
                stopListening()
                flushListening()
                player.pause()
                currentTrack = null
            }
            return
        }
        queueIndex = index
        val entry = entries[index]
        val expected = listen.expectedPosition()
        val playing = st.playing && !listen.localPaused
        if (how == Follow.JUMP) lastDriftSeek = null
        if (how == Follow.ADOPT && entry.id != sessionEntryId && currentTrack?.id == entry.track.id) {
            sessionEntryId = entry.id
            sessionCountedEntry = entry.id
        }
        if (entry.id != sessionEntryId) {
            sessionEntryId = entry.id
            loadCurrent(autoplay = playing)
            if (expected > SESSION_DRIFT_SEC) seekHere(expected)
            if (playing) countSessionPlay(entry.id, entry.track)
            return
        }
        if (currentTrack != entry.track) currentTrack = entry.track
        val position = player.currentPositionSec()
        when {
            playing -> {
                val due = lastDriftSeek?.let { it.elapsedNow() > SESSION_DRIFT_COOLDOWN } ?: true
                if (abs(position - expected) > SESSION_DRIFT_SEC && due) {
                    lastDriftSeek = TimeSource.Monotonic.markNow()
                    seekHere(expected)
                }
                if (!player.wantsToPlay() && how != Follow.TICK) player.play()
                countSessionPlay(entry.id, entry.track)
            }
            !st.playing -> {
                if (player.wantsToPlay()) player.pause()
                if (abs(position - expected) > SESSION_DRIFT_SEC) seekHere(expected)
            }
            player.wantsToPlay() -> player.pause()
        }
    }

    private fun atEndOfTrack(): Boolean {
        val duration = currentTrack?.duration ?: return false
        return duration > 0 && player.currentPositionSec() >= duration - SESSION_DRIFT_SEC
    }

    private fun countSessionPlay(entryId: String, track: Track) {
        if (sessionCountedEntry == entryId) return
        sessionCountedEntry = entryId
        countPlay(track)
    }

    private fun leftSession(message: String?) {
        sessionEntryId = null
        player.pause()
        message?.let(::notify)
    }

    suspend fun startListening(capacity: Int, everyoneCanControl: Boolean) {
        val track = currentTrack
        listen.start(
            capacity = capacity,
            everyoneCanControl = everyoneCanControl,
            current = track,
            position = if (track != null) player.currentPositionSec() else 0.0,
            upcoming = queue.drop(queueIndex + 1).map { it.id },
        )
    }

    private var lastSavedQueueIds: List<String> = emptyList()

    // The part of the queue that gets saved. The server keeps at most 500 songs,
    // those around the current one, and refuses a much longer list outright.
    private fun savedQueueIds(): List<String> {
        if (queue.size <= SAVED_QUEUE_MAX) return queue.map { it.id }
        val end = minOf(queue.size, maxOf(0, queueIndex - 50) + SAVED_QUEUE_MAX)
        return queue.subList(maxOf(0, end - SAVED_QUEUE_MAX), end).map { it.id }
    }

    private var knownPlaybackUpdatedAt = ""
    private var syncingPlayback = false

    private fun notePlaybackStamp(stamp: String) {
        if (stamp > knownPlaybackUpdatedAt) knownPlaybackUpdatedAt = stamp
    }

    private class Listening(val trackId: String, val fromSec: Double, val since: TimeMark)

    private var listening: Listening? = null
    private var listenedTrackId: String? = null
    private var unreportedListening = 0.0

    private fun startListening(fromSec: Double = player.currentPositionSec()) {
        if (listening != null) return
        val track = currentTrack ?: return
        listening = Listening(track.id, fromSec, TimeSource.Monotonic.markNow())
    }

    private fun stopListening() {
        val stretch = listening ?: return
        listening = null
        val elapsed = stretch.since.elapsedNow().toDouble(DurationUnit.SECONDS)
        val moved = player.currentPositionSec() - stretch.fromSec
        if (stretch.trackId != listenedTrackId) {
            flushListening()
            listenedTrackId = stretch.trackId
        }
        unreportedListening += if (moved < 0) elapsed else min(moved, elapsed)
    }

    private fun flushListening() {
        val id = listenedTrackId ?: return
        val seconds = unreportedListening
        unreportedListening = 0.0
        if (seconds < 0.5 || user == null) return
        statsQueue.trySend { api.reportListened(id, seconds) }
    }

    private fun syncProgress() {
        if (listening != null) {
            stopListening()
            startListening()
        }
        flushListening()
        savePlayback()
    }

    fun onBackground() {
        foreground = false
        syncProgress()
    }

    private var lastSavedTrackId: String? = null
    private var lastSavedPosition = 0.0

    private fun savePlayback(position: Double = player.currentPositionSec()) {
        val track = currentTrack ?: return
        if (user == null || offlineMode || listen.active) return
        val ids = savedQueueIds()
        val queueChanged = ids != lastSavedQueueIds
        if (!queueChanged && track.id == lastSavedTrackId && abs(position - lastSavedPosition) < 1) return
        lastSavedTrackId = track.id
        lastSavedPosition = position
        scope.launch {
            try {
                notePlaybackStamp(api.savePlayback(track.id, position, if (queueChanged) ids else null))
                if (queueChanged) lastSavedQueueIds = ids
            } catch (_: Exception) {
                lastSavedTrackId = null
            }
        }
    }

    private suspend fun restorePlayback() {
        if (currentTrack != null || offlineMode) return
        val state = try {
            api.playbackState()
        } catch (_: Exception) {
            null
        } ?: return
        if (currentTrack != null) return
        applyServerPlayback(state)
    }

    private var lastChangeCheckMs = 0L

    private suspend fun applyServerChanges() {
        if (downloads.syncing) return
        val changed = try {
            downloads.syncChanges()
        } catch (_: Exception) {
            return
        }
        val favoriteIds = favorites?.map { it.id }?.toSet()
        replaceTracks(changed)
        if (favoriteIds != null && changed.any { (it.id in favoriteIds) != it.isFavorite }) loadFavoritesInternal()
    }

    fun onForeground() {
        foreground = true
        if (user != null && offlineMode && !reconnecting) reconnect()
        refreshMediaTokenIfDue()
        if (nowMs() - lastUpdateCheckMs > UPDATE_CHECK_INTERVAL_MS) checkForUpdate()
        if (user != null && !offlineMode && nowMs() - lastChangeCheckMs > CHANGE_CHECK_INTERVAL_MS) {
            lastChangeCheckMs = nowMs()
            scope.launch { applyServerChanges() }
        }
        if (listen.active) return listen.catchUp()
        if (user == null || offlineMode || syncingPlayback || player.isPlaying.value) return
        syncingPlayback = true
        scope.launch {
            try {
                val state = api.playbackState(knownPlaybackUpdatedAt.ifBlank { null })
                if (state != null && !player.isPlaying.value) applyServerPlayback(state)
            } catch (_: Exception) {} finally {
                syncingPlayback = false
            }
        }
    }

    private fun applyServerPlayback(state: PlaybackState) {
        val same = currentTrack?.id == state.track.id &&
            abs(player.currentPositionSec() - state.position) < 1 &&
            savedQueueIds() == state.queue.map { it.id }
        lastSavedQueueIds = state.queue.map { it.id }
        lastSavedTrackId = state.track.id
        lastSavedPosition = state.position
        notePlaybackStamp(state.updatedAt)
        if (same) return
        queue = state.queue
        queueIndex = state.queueIndex
        loadCurrent(autoplay = false) ?: return
        player.seekTo(state.position)
    }

    private fun onTrackEnded() {
        stopListening()
        if (listen.active) return listen.trackEnded(sessionEntryId)
        when (repeatMode) {
            RepeatMode.ONE -> {
                flushListening()
                player.seekTo(0.0)
                player.play()
                startListening(fromSec = 0.0)
                currentTrack?.let(::countPlay)
            }
            RepeatMode.OFF, RepeatMode.ALL -> advance(auto = true)
        }
    }

    fun toggleFavorite(track: Track) {
        val newValue = !track.isFavorite
        val updated = track.copy(isFavorite = newValue)
        replaceTrack(updated)
        favorites = if (newValue) {
            val rest = favorites?.filterNot { it.id == track.id } ?: emptyList()
            listOf(updated) + rest
        } else {
            favorites?.filterNot { it.id == track.id }
        }
        scope.launch {
            try {
                if (newValue) api.addFavorite(track.id) else api.removeFavorite(track.id)
            } catch (_: Exception) {
                replaceTrack(track)
                loadFavoritesInternal()
            }
        }
    }

    private fun replaceTrack(updated: Track) = replaceTracks(listOf(updated))

    private fun replaceTracks(updated: List<Track>) {
        if (updated.isEmpty()) return
        val byId = updated.associateBy { it.id }
        fun List<Track>?.withUpdated(): List<Track>? =
            this?.map { byId[it.id] ?: it }

        tracks = tracks.withUpdated()
        favorites = favorites.withUpdated()
        searchResults = searchResults?.let { it.copy(tracks = it.tracks.withUpdated() ?: emptyList()) }
        playlistDetail = playlistDetail?.let { it.copy(tracks = it.tracks.withUpdated() ?: emptyList()) }
        stats = stats?.let { it.copy(mostPlayed = it.mostPlayed.withUpdated() ?: emptyList()) }
        currentTrack?.let { current -> byId[current.id]?.let { currentTrack = it } }
        downloads.refreshFrom(updated)
    }

    private fun bumpPlays(trackId: String) {
        val source = (tracks ?: emptyList()).firstOrNull { it.id == trackId }
            ?: (favorites ?: emptyList()).firstOrNull { it.id == trackId }
            ?: currentTrack?.takeIf { it.id == trackId }
            ?: return
        replaceTrack(source.copy(plays = source.plays + 1))
    }
}
