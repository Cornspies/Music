package com.music.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.automirrored.filled.ManageSearch
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlaylistRemove
import androidx.compose.material.icons.filled.QueuePlayNext
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.app.LocalAppModel
import com.music.app.Screen
import com.music.app.api.HomeMix
import com.music.app.api.Track
import com.music.app.offline.DownloadState
import com.music.app.plainTextClipEntry
import com.music.app.shareText
import com.music.app.state.AppModel
import com.music.app.ui.AlbumGroup
import com.music.app.ui.ArtistGroup
import com.music.app.ui.albumArtistOf
import com.music.app.ui.albumContext
import com.music.app.ui.artistContext
import com.music.app.ui.formatTimeUntil
import com.music.app.ui.formatTotalDuration
import com.music.app.ui.qualityDetail
import com.music.app.ui.songCount
import com.music.app.ui.splitArtists
import com.music.app.ui.theme.Emerald
import com.music.app.ui.theme.Zinc400
import com.music.app.ui.theme.Zinc800

// Only the host may change the queue in some listening sessions.
internal val AppModel.canQueue: Boolean get() = listen.session?.canControl != false

@Composable
internal fun SongSheet(sheet: Sheet.Song, close: () -> Unit) {
    val model = LocalAppModel.current
    // Some lists keep their own copy of a song, which misses later changes.
    val track = model.tracks?.firstOrNull { it.id == sheet.track.id } ?: sheet.track
    val mine = model.user?.let { it.id == track.uploadedBy.id || it.isAdmin } == true
    val clipboard = LocalClipboard.current
    val queued = sheet.queued

    fun act(action: () -> Unit) {
        action()
        close()
    }

    ActionSheet(
        title = track.title,
        subtitle = listOf(track.artist.ifBlank { "Unknown artist" }, track.album).filter { it.isNotBlank() }.joinToString(" · "),
        detail = listOf(
            qualityDetail(track),
            track.uploadedBy.username.let { if (it.isBlank()) "" else "from $it" },
        ).filter { it.isNotBlank() }.joinToString(" · "),
        art = { CoverImage(track, 56.dp) },
        tiles = {
            if (model.canQueue) {
                SheetTile(Icons.Filled.QueuePlayNext, "Play next") {
                    act { if (queued != null) model.moveInQueue(queued, 0) else model.playNext(listOf(track)) }
                }
                if (queued != null) {
                    SheetTile(Icons.Filled.PlaylistRemove, "Remove from queue") { act { model.removeFromQueue(queued) } }
                } else {
                    SheetTile(Icons.AutoMirrored.Filled.PlaylistPlay, "Add to queue") { act { model.addToQueue(listOf(track)) } }
                }
            }
            SheetTile(Icons.AutoMirrored.Filled.PlaylistAdd, "Add to playlist") {
                model.sheet = Sheet.AddToPlaylist(listOf(track))
            }
            SheetTile(
                if (track.isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                if (track.isFavorite) "Remove favorite" else "Add favorite",
            ) { act { model.toggleFavorite(track) } }
        },
    ) {
        model.lastPlaylist?.takeIf { model.backStack.last() != Screen.PlaylistDetail(it.id) }?.let { playlist ->
            SheetRow(Icons.AutoMirrored.Filled.PlaylistAdd, "Add to “${playlist.name}”") {
                act { model.addToPlaylist(playlist, listOf(track)) }
            }
        }
        when (model.downloads.stateOf(track.id)) {
            DownloadState.DONE -> SheetRow(Icons.Filled.DownloadDone, "Remove download", tint = Emerald) {
                act { model.downloads.remove(track.id) }
            }
            DownloadState.DOWNLOADING -> SheetRow(Icons.Filled.Download, "Downloading…") { close() }
            else -> SheetRow(Icons.Filled.Download, "Download") {
                act { if (track.hasCompatible) model.prompt = Prompt.DownloadVersion(track) else model.downloadSong(track) }
            }
        }
        val artists = remember(track.artist) {
            splitArtists(track.artist).filter { !it.equals("Unknown Artist", ignoreCase = true) }.take(4)
        }
        artists.forEach { name -> SheetRow(Icons.Filled.Person, "Go to $name") { act { model.openArtist(name) } } }
        if (track.album.isNotBlank() && track.album != "Unknown Album") {
            SheetRow(Icons.Filled.Album, "Go to album") { act { model.openAlbum(track.album, albumArtistOf(track)) } }
        }
        SheetRow(Icons.Filled.Share, "Share link") {
            act { model.attempt { shareText(model.shareLinkFor(track).first) } }
        }
        SheetRow(Icons.Filled.ContentCopy, "Copy link") {
            act {
                model.attempt {
                    val (link, expiresAt) = model.shareLinkFor(track)
                    clipboard.setClipEntry(plainTextClipEntry(link))
                    model.notify("Link copied" + (expiresAt?.let { " · expires ${formatTimeUntil(it)}" } ?: ""))
                }
            }
        }
        SheetRow(Icons.Filled.LinkOff, "Stop sharing") {
            act {
                model.attempt {
                    model.stopSharing(track)
                    model.notify("The link to “${track.title}” is off")
                }
            }
        }
        if (sheet.context.isNotEmpty()) {
            SheetRow(Icons.Filled.Checklist, "Select") { act { model.toggleSelected(track, sheet.context, sheet.remove) } }
        }
        sheet.remove?.let { remove ->
            SheetRow(Icons.Filled.PlaylistRemove, "Remove from this playlist") { act { remove(track.id) } }
        }
        if (mine) {
            SheetRow(Icons.AutoMirrored.Filled.ManageSearch, "Check track details") { act { model.prompt = Prompt.CheckDetails(track) } }
            SheetRow(
                Icons.Filled.Delete,
                "Delete from the library",
                tint = MaterialTheme.colorScheme.error,
                labelColor = MaterialTheme.colorScheme.error,
            ) { act { model.prompt = Prompt.DeleteTrack(track) } }
        }
    }
}

@Composable
internal fun SongsSheet(sheet: Sheet.Songs, close: () -> Unit) {
    val model = LocalAppModel.current
    ActionSheet(
        title = sheet.title,
        subtitle = sheet.subtitle,
        art = sheet.art,
        tiles = { SongsTiles(sheet.tracks, close) },
    ) {
        PlayRows(close) { shuffled -> model.playAll(sheet.tracks, playContext = sheet.playContext, shuffled = shuffled) }
    }
}

@Composable
internal fun SelectionSheet(close: () -> Unit) {
    val model = LocalAppModel.current
    val tracks = remember { model.selectedTracks() }

    fun done() {
        model.clearSelection()
        close()
    }

    ActionSheet(
        title = "${songCount(tracks.size)} selected",
        subtitle = tracks.map { it.artist }.filter { it.isNotBlank() }.distinct().take(3).joinToString(", "),
        art = { SheetIcon { Icon(Icons.Filled.Checklist, contentDescription = null, tint = Emerald) } },
        tiles = { SongsTiles(tracks, ::done) },
    ) {
        PlayRows(::done) { shuffled -> model.playAll(tracks, shuffled = shuffled) }
        val rest = tracks.filterNot { it.isFavorite }
        if (rest.isNotEmpty()) {
            SheetRow(Icons.Filled.FavoriteBorder, "Add to favorites") {
                rest.forEach(model::toggleFavorite)
                model.notify("Added ${songCount(rest.size)} to favorites")
                done()
            }
        }
        model.selectionRemove?.let { remove ->
            SheetRow(
                Icons.Filled.PlaylistRemove,
                "Remove from this playlist",
                tint = MaterialTheme.colorScheme.error,
                labelColor = MaterialTheme.colorScheme.error,
            ) {
                tracks.forEach { remove(it.id) }
                model.notify("Removed ${songCount(tracks.size)}")
                done()
            }
        }
    }
}

@Composable
internal fun PlayRows(close: () -> Unit, play: (shuffled: Boolean) -> Unit) {
    SheetRow(Icons.Filled.PlayArrow, "Play") {
        play(false)
        close()
    }
    SheetRow(Icons.Filled.Shuffle, "Shuffle") {
        play(true)
        close()
    }
}

@Composable
private fun RowScope.SongsTiles(tracks: List<Track>, close: () -> Unit) {
    val model = LocalAppModel.current
    if (model.canQueue) {
        SheetTile(Icons.Filled.QueuePlayNext, "Play next") {
            model.playNext(tracks)
            close()
        }
        SheetTile(Icons.AutoMirrored.Filled.PlaylistPlay, "Add to queue") {
            model.addToQueue(tracks)
            close()
        }
    }
    SheetTile(Icons.AutoMirrored.Filled.PlaylistAdd, "Add to playlist") {
        model.sheet = Sheet.AddToPlaylist(tracks, onAdded = model::clearSelection)
    }
    val downloaded = tracks.isNotEmpty() && tracks.all { model.downloads.stateOf(it.id) == DownloadState.DONE }
    SheetTile(
        if (downloaded) Icons.Filled.DownloadDone else Icons.Filled.Download,
        if (downloaded) "Downloaded" else "Download",
        tint = if (downloaded) Zinc400 else Emerald,
    ) {
        model.downloadSongs(tracks)
        close()
    }
}

@Composable
internal fun SheetIcon(size: Dp = 56.dp, content: @Composable () -> Unit) {
    Box(
        Modifier.size(size).clip(RoundedCornerShape(10.dp)).background(Zinc800),
        contentAlignment = Alignment.Center,
    ) { content() }
}

private fun summary(tracks: List<Track>): String =
    "${songCount(tracks.size)} · ${formatTotalDuration(tracks.sumOf { it.duration })}"

fun albumSheet(album: AlbumGroup): Sheet = Sheet.Songs(
    title = album.name,
    subtitle = "${album.artist} · ${summary(album.tracks)}",
    tracks = album.tracks,
    playContext = albumContext(album.name, album.artist),
    art = { CoverImage(album.cover, 56.dp) },
)

fun artistSheet(artist: ArtistGroup, picture: String? = null): Sheet = Sheet.Songs(
    title = artist.name,
    subtitle = summary(artist.tracks),
    tracks = artist.tracks,
    playContext = artistContext(artist.name),
    art = { ArtistAvatar(artist.name, 56.dp, picture = picture, cover = artist.cover) },
)

fun mixSheet(mix: HomeMix, tracks: List<Track>): Sheet = Sheet.Songs(
    title = mix.title,
    subtitle = summary(tracks),
    tracks = tracks,
    playContext = "mix:${mix.id}",
    art = {
        val cover = tracks.firstOrNull { it.hasCover }
        if (cover != null) CoverImage(cover, 56.dp) else SheetIcon { Icon(Icons.Filled.Shuffle, contentDescription = null, tint = Emerald) }
    },
)
