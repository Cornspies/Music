package com.music.app

import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import com.music.app.api.Playlist
import com.music.app.api.Track
import com.music.app.state.AppModel
import com.music.app.state.RepeatMode
import com.music.app.state.ShuffleMode
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import platform.CarPlay.CPInterfaceController
import platform.CarPlay.CPListItem
import platform.CarPlay.CPListItemAccessoryTypeDisclosureIndicator
import platform.CarPlay.CPListItemPlayingIndicatorLocationTrailing
import platform.CarPlay.CPListSection
import platform.CarPlay.CPListTemplate
import platform.CarPlay.CPNowPlayingImageButton
import platform.CarPlay.CPNowPlayingRepeatButton
import platform.CarPlay.CPNowPlayingTemplate
import platform.CarPlay.CPTabBarTemplate
import platform.CarPlay.CPTemplate
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.MediaPlayer.MPChangeRepeatModeCommandEvent
import platform.MediaPlayer.MPChangeShuffleModeCommandEvent
import platform.MediaPlayer.MPRemoteCommandCenter
import platform.MediaPlayer.MPRemoteCommandHandlerStatusCommandFailed
import platform.MediaPlayer.MPRemoteCommandHandlerStatusSuccess
import platform.MediaPlayer.MPRepeatType
import platform.MediaPlayer.MPShuffleType
import platform.UIKit.UIBezierPath
import platform.UIKit.UIColor
import platform.UIKit.UIGraphicsImageRenderer
import platform.UIKit.UIGraphicsImageRendererFormat
import platform.UIKit.UIImage
import platform.UIKit.UIImageRenderingMode

// The app on a car's screen. CarPlay can't show the phone's screens: an audio
// app gets lists and a now-playing screen that the car draws itself. The Swift
// scene delegate (iosApp/iosApp/CarPlaySceneDelegate.swift) hands the car's
// interface over here when it connects.
object CarScreens {
    private var session: CarSession? = null

    fun connect(controller: CPInterfaceController) {
        session?.close()
        session = CarSession(appModel(), controller)
    }

    fun disconnect() {
        session?.close()
        session = null
    }
}

// A row, and the cover it shows once that is in.
private class Row(val item: CPListItem, val cover: Cover? = null)

// A cover, where to get it, and its corners: a share of its side, as on the
// phone, where a 48 dp song cover has 8 dp corners and a playlist's 10 dp.
private class Cover(val key: String, val corner: Double, val read: suspend () -> UIImage?)

@OptIn(ExperimentalForeignApi::class)
private class CarSession(private val model: AppModel, private val controller: CPInterfaceController) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // The phone's screens are what normally tells readers of the app's state
    // that it changed. The car can be connected without them.
    private val changed = Channel<Unit>(Channel.CONFLATED)
    private val writes = Snapshot.registerGlobalWriteObserver { changed.trySend(Unit) }

    private val library = list("Library", "music.note", "No songs yet")
    private val playlists = list("Playlists", "music.note.list", "No playlists yet")
    private val favorites = list("Favorites", "heart", "No favorites yet")
    private val downloads = list("Downloads", "arrow.down.circle", "Nothing downloaded")
    private val tabs = CPTabBarTemplate(
        templates = listOf(library, playlists, favorites, downloads).take(CPTabBarTemplate.maximumTabCount.toInt()),
    )
    // The playlist last opened from the Playlists tab.
    private var opened: CPListTemplate? = null

    // Covers at the size the car shows them, by cover, for the rows on show.
    // A list's rows are made anew whenever it changes, so the rows each list
    // shows are kept by cover too, for covers that come in later.
    private val coverSide = CPListItem.maximumImageSize.useContents { minOf(width, height) }
    private val coverScale = controller.carTraitCollection.displayScale.takeIf { it > 0.0 } ?: 3.0
    // The smallest of the server's cover sizes that is big enough.
    private val coverSize = listOf(128, 256, 512).firstOrNull { it >= coverSide * coverScale } ?: 512
    private val covers = mutableMapOf<String, UIImage>()
    private val coverLoads = mutableSetOf<String>()
    private val coverLimit = Semaphore(4)
    private val coverRows = mutableMapOf<CPListTemplate, Map<String, List<CPListItem>>>()
    private val songPlaceholder = UIImage.systemImageNamed("music.note")
    private val playlistPlaceholder = UIImage.systemImageNamed("music.note.list")

    private val shuffleImage = shuffleGlyph(dot = false, coverScale)
    private val noRepeatImage = shuffleGlyph(dot = true, coverScale)

    // The car draws the repeat button on its now-playing screen and shows it
    // as the system's repeat command says, so the commands follow the app, and
    // the car's own shuffle and repeat controls work too.
    private val commands = MPRemoteCommandCenter.sharedCommandCenter()
    private val shuffleTarget = commands.changeShuffleModeCommand.addTargetWithHandler { event ->
        val type = (event as? MPChangeShuffleModeCommandEvent)?.shuffleType
        if (type == null || model.listen.active) {
            MPRemoteCommandHandlerStatusCommandFailed
        } else {
            scope.launch { setShuffle(type != MPShuffleType.MPShuffleTypeOff) }
            MPRemoteCommandHandlerStatusSuccess
        }
    }
    private val repeatTarget = commands.changeRepeatModeCommand.addTargetWithHandler { event ->
        val type = (event as? MPChangeRepeatModeCommandEvent)?.repeatType
        if (type == null || model.listen.active) {
            MPRemoteCommandHandlerStatusCommandFailed
        } else {
            scope.launch {
                setRepeat(
                    when (type) {
                        MPRepeatType.MPRepeatTypeAll -> RepeatMode.ALL
                        MPRepeatType.MPRepeatTypeOne -> RepeatMode.ONE
                        else -> RepeatMode.OFF
                    },
                )
            }
            MPRemoteCommandHandlerStatusSuccess
        }
    }

    init {
        scope.launch { for (change in changed) Snapshot.sendApplyNotifications() }
        scope.launch {
            snapshotFlow { model.bootstrapping to (model.user != null) }.collect { (starting, signedIn) ->
                val root = when {
                    signedIn -> tabs
                    starting -> list("Music", null, "Loading…")
                    else -> list("Music", null, "Not signed in", "Open Music on your iPhone to sign in.")
                }
                controller.setRootTemplate(root, animated = false, completion = null)
            }
        }
        scope.launch {
            snapshotFlow { model.tracks.orEmpty() to model.currentTrack?.id }.collect { (tracks, _) ->
                show(library, songs(tracks, context = null))
            }
        }
        scope.launch {
            snapshotFlow { model.favorites.orEmpty() to model.currentTrack?.id }.collect { (tracks, _) ->
                show(favorites, songs(tracks, context = "favorites"))
            }
        }
        scope.launch {
            snapshotFlow { model.downloads.tracks to model.currentTrack?.id }.collect { (tracks, _) ->
                show(downloads, songs(tracks, context = null))
            }
        }
        scope.launch {
            snapshotFlow { model.playlists ?: model.downloads.offlinePlaylists() }.collect { lists ->
                show(playlists, lists.map(::row))
            }
        }
        scope.launch {
            // Greyed out while listening together, as on the phone.
            snapshotFlow { model.listen.active to model.shuffleMode }.collect { (together, shuffle) ->
                val shuffleButton = CPNowPlayingImageButton(
                    image = if (shuffle == ShuffleMode.NO_REPEAT) noRepeatImage else shuffleImage,
                ) { _ ->
                    if (!model.listen.active) model.cycleShuffle()
                }
                shuffleButton.selected = shuffle != ShuffleMode.OFF && !together
                val buttons = listOf(
                    shuffleButton,
                    CPNowPlayingRepeatButton { _ ->
                        setRepeat(
                            when (model.repeatMode) {
                                RepeatMode.OFF -> RepeatMode.ALL
                                RepeatMode.ALL -> RepeatMode.ONE
                                RepeatMode.ONE -> RepeatMode.OFF
                            },
                        )
                    },
                )
                buttons.forEach { it.enabled = !together }
                CPNowPlayingTemplate.sharedTemplate.updateNowPlayingButtons(buttons)
            }
        }
        scope.launch {
            snapshotFlow { Triple(model.shuffle, model.repeatMode, model.listen.active) }.collect { (shuffle, repeat, together) ->
                commands.changeShuffleModeCommand.currentShuffleType =
                    if (shuffle && !together) MPShuffleType.MPShuffleTypeItems else MPShuffleType.MPShuffleTypeOff
                commands.changeRepeatModeCommand.currentRepeatType = when {
                    together -> MPRepeatType.MPRepeatTypeOff
                    repeat == RepeatMode.ALL -> MPRepeatType.MPRepeatTypeAll
                    repeat == RepeatMode.ONE -> MPRepeatType.MPRepeatTypeOne
                    else -> MPRepeatType.MPRepeatTypeOff
                }
            }
        }
    }

    fun close() {
        commands.changeShuffleModeCommand.removeTarget(shuffleTarget)
        commands.changeRepeatModeCommand.removeTarget(repeatTarget)
        writes.dispose()
        scope.cancel()
    }

    private fun list(title: String, symbol: String?, empty: String, hint: String? = null) =
        CPListTemplate(title = title, sections = emptyList<CPListSection>()).apply {
            tabTitle = title
            tabImage = symbol?.let { UIImage.systemImageNamed(it) }
            emptyViewTitleVariants = listOf(empty)
            emptyViewSubtitleVariants = listOfNotNull(hint)
        }

    // A car shows a limited number of rows, fewer while driving.
    private fun show(template: CPListTemplate, rows: List<Row>) {
        val shown = rows.take(CPListTemplate.maximumItemCount.toInt())
        coverRows[template] = shown
            .mapNotNull { row -> row.cover?.let { it.key to row.item } }
            .groupBy({ it.first }, { it.second })
        covers.keys.retainAll { key -> coverRows.values.any { key in it } }
        template.updateSections(
            if (shown.isEmpty()) emptyList<CPListSection>() else listOf(CPListSection(items = shown.map { it.item })),
        )
        shown.forEach { row -> row.cover?.let(::load) }
    }

    // Playing a song queues the whole list it is in, as on the phone, however
    // many of its rows the car shows.
    private fun songs(tracks: List<Track>, context: String?): List<Row> {
        if (tracks.isEmpty()) return emptyList()
        val current = model.currentTrack?.id
        val shuffle = CPListItem(text = "Shuffle", detailText = songCount(tracks.size)).apply {
            setImage(UIImage.systemImageNamed("shuffle"))
            handler = { _, done ->
                model.playAll(tracks, playContext = context, shuffled = true)
                showNowPlaying()
                done?.invoke()
            }
        }
        val songs = tracks.asSequence().take(CPListTemplate.maximumItemCount.toInt()).map { track ->
            val cover = cover(track)
            val item = CPListItem(text = track.title, detailText = track.artist.ifBlank { "Unknown artist" }).apply {
                setImage(cover?.let { covers[it.key] } ?: songPlaceholder)
                // The cover is where it would be otherwise.
                playingIndicatorLocation = CPListItemPlayingIndicatorLocationTrailing
                setPlaying(track.id == current)
                handler = { _, done ->
                    model.playTrack(track, tracks, context)
                    showNowPlaying()
                    done?.invoke()
                }
            }
            Row(item, cover)
        }
        return listOf(Row(shuffle)) + songs
    }

    private fun row(playlist: Playlist): Row {
        val cover = cover(playlist)
        val item = CPListItem(text = playlist.name, detailText = songCount(playlist.trackCount)).apply {
            accessoryType = CPListItemAccessoryTypeDisclosureIndicator
            setImage(cover?.let { covers[it.key] } ?: playlistPlaceholder)
            handler = { _, done ->
                open(playlist)
                done?.invoke()
            }
        }
        return Row(item, cover)
    }

    // A downloaded song's cover is on the phone.
    private fun cover(track: Track): Cover? {
        if (!track.hasCover) return null
        val saved = model.downloads.coverPath(track.id)
        val online = !model.offlineMode
        return Cover("track:${track.id}:${track.updatedAt}", corner = 8.0 / 48) {
            saved?.let { UIImage.imageWithContentsOfFile(it) }
                ?: if (online) image(model.api.coverBytes(track.id, coverSize)) else null
        }
    }

    private fun cover(playlist: Playlist): Cover? {
        if (playlist.coverVersion.isEmpty() || model.offlineMode) return null
        return Cover("playlist:${playlist.id}:${playlist.coverVersion}", corner = 10.0 / 48) {
            image(model.api.playlistCoverBytes(playlist.id, playlist.coverVersion))
        }
    }

    private fun load(cover: Cover) {
        if (cover.key in covers || !coverLoads.add(cover.key)) return
        scope.launch {
            val image = try {
                coverLimit.withPermit {
                    withContext(Dispatchers.Default) {
                        cover.read()?.let { thumbnail(it, coverSide, coverScale, cover.corner) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null // Tried again when the list next changes.
            } finally {
                coverLoads.remove(cover.key)
            }
            if (image != null) {
                covers[cover.key] = image
                coverRows.values.forEach { rows -> rows[cover.key]?.forEach { it.setImage(image) } }
            }
        }
    }

    private fun open(playlist: Playlist) {
        val template = list(playlist.name, null, "Loading…")
        opened?.let { coverRows.remove(it) }
        opened = template
        controller.pushTemplate(template, animated = true, completion = null)
        scope.launch {
            val tracks = try {
                model.api.playlist(playlist.id).tracks
            } catch (_: Exception) {
                model.downloads.offlinePlaylistDetail(playlist.id)?.tracks
            }
            // Another playlist has been opened since.
            if (template != opened) return@launch
            template.emptyViewTitleVariants = listOf(if (tracks == null) "Couldn't load this playlist" else "No songs yet")
            show(template, songs(tracks.orEmpty(), context = "playlist:${playlist.id}"))
        }
    }

    // The car's own shuffle control and Siri only say on or off; on is the
    // phone's first step.
    private fun setShuffle(on: Boolean) {
        if (model.listen.active || on == model.shuffle) return
        model.setShuffleMode(if (on) ShuffleMode.RANDOM else ShuffleMode.OFF)
    }

    private fun setRepeat(mode: RepeatMode) {
        if (model.listen.active || mode == model.repeatMode) return
        model.repeatMode = mode
    }

    private fun showNowPlaying() {
        val playing: CPTemplate = CPNowPlayingTemplate.sharedTemplate
        if (controller.templates.contains(playing)) {
            controller.popToTemplate(playing, animated = true, completion = null)
        } else {
            controller.pushTemplate(playing, animated = true, completion = null)
        }
    }

    private fun songCount(count: Int) = if (count == 1) "1 song" else "$count songs"
}

@OptIn(ExperimentalForeignApi::class)
private fun image(bytes: ByteArray): UIImage? {
    if (bytes.isEmpty()) return null
    return UIImage.imageWithData(bytes.toNSData())
}

@OptIn(ExperimentalForeignApi::class)
private fun shuffleGlyph(dot: Boolean, displayScale: Double): UIImage {
    val symbol = UIImage.systemImageNamed("shuffle") ?: return UIImage()
    val (width, height) = symbol.size.useContents { width to height }
    val side = height * 0.3
    val format = UIGraphicsImageRendererFormat.preferredFormat().apply { scale = displayScale }
    return UIGraphicsImageRenderer(size = CGSizeMake(width + 2 * side, height + 2 * side), format = format)
        .imageWithActions { _ ->
            symbol.drawInRect(CGRectMake(side, side, width, height))
            if (dot) {
                UIColor.blackColor.setFill()
                UIBezierPath.bezierPathWithOvalInRect(CGRectMake(side + width, 0.0, side, side)).fill()
            }
        }
        .imageWithRenderingMode(UIImageRenderingMode.UIImageRenderingModeAlwaysTemplate)
}

// Covers come at the server's sizes, the car's rows are far smaller. Cropped
// to a square from the middle, as on the phone.
@OptIn(ExperimentalForeignApi::class)
private fun thumbnail(cover: UIImage, side: Double, displayScale: Double, corner: Double): UIImage? {
    val (width, height) = cover.size.useContents { width to height }
    if (width <= 0.0 || height <= 0.0) return null
    val fill = maxOf(side / width, side / height)
    val format = UIGraphicsImageRendererFormat.preferredFormat().apply { scale = displayScale }
    return UIGraphicsImageRenderer(size = CGSizeMake(side, side), format = format).imageWithActions { _ ->
        UIBezierPath.bezierPathWithRoundedRect(CGRectMake(0.0, 0.0, side, side), cornerRadius = side * corner).addClip()
        cover.drawInRect(CGRectMake((side - width * fill) / 2, (side - height * fill) / 2, width * fill, height * fill))
    }
}
