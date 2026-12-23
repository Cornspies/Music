package com.music.app.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.music.app.LocalAppModel
import com.music.app.Screen
import com.music.app.api.Playlist
import com.music.app.ui.components.CollectionRow
import com.music.app.ui.components.EmptyState
import com.music.app.ui.components.ErrorState
import com.music.app.ui.components.LoadingBox
import com.music.app.ui.components.PlaylistArt
import com.music.app.ui.components.Prompt
import com.music.app.ui.components.RefreshableContent
import com.music.app.ui.components.SectionHeader
import com.music.app.ui.components.Sheet
import com.music.app.ui.components.UserAvatar
import com.music.app.ui.components.rememberTabListState
import com.music.app.ui.formatTotalDuration
import com.music.app.ui.songCount
import com.music.app.ui.theme.Emerald

@Composable
fun PlaylistsScreen() {
    val model = LocalAppModel.current
    LaunchedEffect(Unit) { model.loadPlaylists() }

    val list = rememberTabListState()
    val playlists = model.playlists

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Playlists", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                val count = playlists?.size ?: 0
                Text(
                    if (count == 1) "1 playlist" else "$count playlists",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = { model.prompt = Prompt.NewPlaylist() }) {
                Icon(Icons.Filled.Add, contentDescription = "New playlist")
            }
        }

        val shared = model.publicPlaylists.filter { p -> playlists.orEmpty().none { it.id == p.id } }
        when {
            model.playlistsLoading && playlists == null -> LoadingBox()
            model.playlistsError != null && playlists == null ->
                ErrorState(model.playlistsError ?: "Could not load playlists") { model.loadPlaylists() }
            playlists.isNullOrEmpty() && shared.isEmpty() ->
                EmptyState(Icons.AutoMirrored.Filled.QueueMusic, "No playlists")
            else -> RefreshableContent(
                isRefreshing = model.playlistsLoading,
                onRefresh = { model.loadPlaylists() },
            ) {
                LazyColumn(Modifier.fillMaxSize(), list) {
                    items(playlists.orEmpty(), key = { it.id }) { PlaylistRow(it) }
                    if (shared.isNotEmpty()) {
                        item(key = "shared-header") { SectionHeader("Shared with you") }
                        items(shared, key = { it.id }) { PlaylistRow(it) }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaylistRow(playlist: Playlist) {
    val model = LocalAppModel.current
    CollectionRow(
        title = playlist.name,
        subtitle = (if (playlist.isMine) "" else playlist.owner.username.ifBlank { "shared" } + " · ") +
            "${songCount(playlist.trackCount)} · ${formatTotalDuration(playlist.totalDuration)}",
        onClick = { model.push(Screen.PlaylistDetail(playlist.id)) },
        onMore = { model.sheet = Sheet.OfPlaylist(playlist) },
        trailing = {
            val progress = model.playlistDownloads[playlist.id]
            val modifier = Modifier.padding(horizontal = 4.dp).size(18.dp)
            when {
                progress != null -> DownloadProgress(progress, modifier)
                model.downloads.isPlaylistDownloaded(playlist.id) ->
                    Icon(Icons.Filled.DownloadDone, contentDescription = "Downloaded", tint = Emerald, modifier = modifier)
            }
            if (playlist.isPinned && !playlist.isMine) {
                Icon(Icons.Filled.PushPin, contentDescription = "Pinned", tint = Emerald, modifier = modifier)
            }
        },
    ) {
        Box {
            PlaylistArt(playlist.id, playlist.coverVersion, 52.dp)
            if (!playlist.isMine && playlist.owner.id.isNotEmpty()) {
                UserAvatar(
                    userId = playlist.owner.id,
                    username = playlist.owner.username,
                    hasAvatar = playlist.owner.hasAvatar,
                    size = 18.dp,
                    label = "Shared by ${playlist.owner.username}",
                    modifier = Modifier.align(Alignment.BottomEnd),
                )
            }
        }
    }
}

// [progress] is how many songs of how many are done. The total is 0 until it is known.
@Composable
internal fun DownloadProgress(progress: Pair<Int, Int>, modifier: Modifier = Modifier) {
    val (done, total) = progress
    if (total > 0) {
        CircularProgressIndicator(progress = { done.toFloat() / total }, modifier, color = Emerald, strokeWidth = 2.dp)
    } else {
        CircularProgressIndicator(modifier, color = Emerald, strokeWidth = 2.dp)
    }
}
