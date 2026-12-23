package com.music.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.DownloadForOffline
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.QueuePlayNext
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.music.app.DeepLinks
import com.music.app.LocalAppModel
import com.music.app.api.Playlist
import com.music.app.api.PlaylistAddResult
import com.music.app.plainTextClipEntry
import com.music.app.ui.formatTotalDuration
import com.music.app.ui.songCount
import com.music.app.ui.theme.Emerald
import com.music.app.ui.theme.Zinc400

fun playlistAddMessage(result: PlaylistAddResult, count: Int, name: String): String = when {
    result.added == 0 && count == 1 -> "Already in “$name”"
    result.added == 0 -> "All of these are already in “$name”"
    else -> "Added ${songCount(result.added)} to “$name”" +
        if (result.skipped > 0) " · ${result.skipped} already there" else ""
}

@Composable
internal fun PlaylistSheet(shown: Playlist, close: () -> Unit) {
    val model = LocalAppModel.current
    val clipboard = LocalClipboard.current
    // As it is now, if it changed since the sheet was opened.
    val playlist = model.playlists?.firstOrNull { it.id == shown.id } ?: shown
    val downloading = playlist.id in model.playlistDownloads
    val downloaded = model.downloads.isPlaylistDownloaded(playlist.id)

    fun act(action: () -> Unit) {
        action()
        close()
    }

    ActionSheet(
        title = playlist.name,
        subtitle = (if (playlist.isMine) "" else "by ${playlist.owner.username.ifBlank { "someone else" }} · ") +
            "${songCount(playlist.trackCount)} · ${formatTotalDuration(playlist.totalDuration)}",
        art = { PlaylistArt(playlist.id, playlist.coverVersion, 56.dp) },
        tiles = {
            if (model.canQueue) {
                SheetTile(Icons.Filled.QueuePlayNext, "Play next") { act { model.withSongsOf(playlist, model::playNext) } }
                SheetTile(Icons.AutoMirrored.Filled.PlaylistPlay, "Add to queue") {
                    act { model.withSongsOf(playlist, model::addToQueue) }
                }
            }
            SheetTile(Icons.AutoMirrored.Filled.PlaylistAdd, "Add to playlist") {
                act { model.withSongsOf(playlist) { model.sheet = Sheet.AddToPlaylist(it) } }
            }
            SheetTile(
                if (downloaded) Icons.Filled.DownloadDone else Icons.Filled.Download,
                if (downloaded) "Remove download" else if (downloading) "Downloading…" else "Download",
                tint = if (downloading) Zinc400 else Emerald,
            ) {
                act {
                    when {
                        downloaded -> model.prompt = Prompt.RemoveDownload(playlist)
                        !downloading -> model.downloadPlaylist(playlist)
                    }
                }
            }
        },
    ) {
        PlayRows(close) { shuffled ->
            model.withSongsOf(playlist) { model.playAll(it, playContext = "playlist:${playlist.id}", shuffled = shuffled) }
        }
        if (downloaded) {
            val kept = model.downloads.isKeptOffline(playlist.id)
            SheetRow(
                if (kept) Icons.Filled.CloudOff else Icons.Filled.DownloadForOffline,
                if (kept) "Stop keeping offline" else "Keep offline",
            ) {
                act {
                    model.keepPlaylistOffline(playlist, !kept)
                    model.notify(if (kept) "New songs won't download any more" else "New songs will download by themselves")
                }
            }
        }
        if (!playlist.isMine) {
            SheetRow(Icons.Filled.PushPin, if (playlist.isPinned) "Unpin" else "Pin to my playlists") {
                act { model.attempt { model.setPlaylistPinned(playlist.id, !playlist.isPinned) } }
            }
        }
        if (playlist.isPublic) {
            SheetRow(Icons.Filled.Link, "Copy link") {
                act {
                    model.attempt {
                        clipboard.setClipEntry(plainTextClipEntry(DeepLinks.shareUrl(model.api.baseUrl, playlist.id)))
                        model.notify("Link copied")
                    }
                }
            }
        }
        if (playlist.isMine) {
            SheetRow(
                if (playlist.isPublic) Icons.Filled.Lock else Icons.Filled.Public,
                if (playlist.isPublic) "Make private" else "Share with everyone here",
            ) {
                act {
                    model.attempt {
                        model.setPlaylistPublic(playlist.id, !playlist.isPublic)
                        model.notify(if (playlist.isPublic) "Only you see “${playlist.name}” now" else "Everyone here can play “${playlist.name}” now")
                    }
                }
            }
            SheetRow(
                Icons.Filled.Delete,
                "Delete playlist",
                tint = MaterialTheme.colorScheme.error,
                labelColor = MaterialTheme.colorScheme.error,
            ) { act { model.prompt = Prompt.DeletePlaylist(playlist) } }
        }
    }
}

// One tap adds and closes; the message says where to.
@Composable
internal fun AddToPlaylistSheet(sheet: Sheet.AddToPlaylist, close: () -> Unit) {
    val model = LocalAppModel.current
    LaunchedEffect(Unit) { if (model.playlists == null) model.loadPlaylists() }
    val last = model.lastPlaylist
    val own = model.playlists.orEmpty().filter { it.isMine }.sortedByDescending { it.id == last?.id }

    Column(Modifier.fillMaxWidth()) {
        Text(
            "Add to playlist",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        Text(
            sheet.tracks.singleOrNull()?.title ?: songCount(sheet.tracks.size),
            style = MaterialTheme.typography.bodyMedium,
            color = Zinc400,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
        )
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 460.dp), contentPadding = PaddingValues(bottom = 12.dp)) {
            item(key = "new") {
                PlaylistChoice(
                    name = "New playlist",
                    detail = null,
                    art = { SheetIcon(48.dp) { Icon(Icons.Filled.Add, contentDescription = null, tint = Emerald) } },
                ) {
                    model.prompt = Prompt.NewPlaylist(sheet.tracks, sheet.onAdded)
                    close()
                }
            }
            if (model.playlists == null) item(key = "loading") { LoadingBox() }
            items(own, key = { it.id }) { playlist ->
                PlaylistChoice(
                    name = playlist.name,
                    detail = songCount(playlist.trackCount) + if (playlist.id == last?.id) " · used last" else "",
                    art = { PlaylistArt(playlist.id, playlist.coverVersion, 48.dp) },
                ) {
                    model.addToPlaylist(playlist, sheet.tracks)
                    sheet.onAdded()
                    close()
                }
            }
        }
    }
}

@Composable
private fun PlaylistChoice(name: String, detail: String?, art: @Composable () -> Unit, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        art()
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = Zinc400)
        }
    }
}
