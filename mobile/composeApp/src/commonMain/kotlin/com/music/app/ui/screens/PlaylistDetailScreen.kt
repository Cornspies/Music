package com.music.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.music.app.LocalAppModel
import com.music.app.Screen
import com.music.app.api.PlaylistDetail
import com.music.app.api.Track
import com.music.app.api.friendlyError
import com.music.app.api.toPlaylist
import com.music.app.ui.components.CoverImage
import com.music.app.ui.components.EmptyState
import com.music.app.ui.components.ErrorState
import com.music.app.ui.components.LoadingBox
import com.music.app.ui.components.MoreButton
import com.music.app.ui.components.PlayButtons
import com.music.app.ui.components.PlaylistArt
import com.music.app.ui.components.PlaylistCoverEditor
import com.music.app.ui.components.Prompt
import com.music.app.ui.components.RefreshableContent
import com.music.app.ui.components.Sheet
import com.music.app.ui.components.TrackRow
import com.music.app.ui.components.playlistAddMessage
import com.music.app.ui.formatTotalDuration
import com.music.app.ui.songCount
import com.music.app.ui.theme.Emerald
import com.music.app.ui.theme.Zinc500
import kotlinx.coroutines.launch

@Composable
fun PlaylistDetailScreen(screen: Screen.PlaylistDetail) {
    val model = LocalAppModel.current
    LaunchedEffect(screen.id) { model.loadPlaylist(screen.id) }

    var adding by remember { mutableStateOf(false) }
    // The last one that was open stays loaded until this one is.
    val detail = model.playlistDetail?.takeIf { it.id == screen.id }

    Column(Modifier.fillMaxSize()) {
        PlaylistHeader(detail, onAdd = { adding = true })
        when {
            detail == null && model.playlistDetailError != null && !model.playlistDetailLoading ->
                ErrorState(model.playlistDetailError ?: "Could not load playlist") { model.loadPlaylist(screen.id) }
            detail == null -> LoadingBox()
            detail.tracks.isEmpty() -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                EmptyState(Icons.AutoMirrored.Filled.QueueMusic, "Empty playlist")
                if (detail.isMine) {
                    Button(onClick = { adding = true }) {
                        Icon(Icons.Filled.Add, contentDescription = null)
                        Spacer(Modifier.size(4.dp))
                        Text("Add songs")
                    }
                }
            }
            else -> {
                val playContext = "playlist:${detail.id}"
                PlayButtons(detail.tracks, playContext, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    PlaylistDownloadButton(detail)
                }
                val remove: ((String) -> Unit)? = if (detail.isMine) {
                    { id -> model.removeTrackFromPlaylist(screen.id, id) }
                } else {
                    null
                }
                RefreshableContent(
                    isRefreshing = model.playlistDetailLoading,
                    onRefresh = { model.loadPlaylist(detail.id) },
                ) {
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                        items(detail.tracks, key = { it.id }) { track ->
                            TrackRow(track, detail.tracks, playContext = playContext, onRemove = remove)
                        }
                    }
                }
            }
        }
    }

    if (adding) AddTracksDialog(playlistId = screen.id, onDismiss = { adding = false })
}

@Composable
private fun PlaylistHeader(detail: PlaylistDetail?, onAdd: () -> Unit) {
    val model = LocalAppModel.current
    Row(
        Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = { model.pop() }) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
        }
        if (detail != null) {
            if (detail.isMine) {
                PlaylistCoverEditor(detail.id, detail.coverVersion, 52.dp) { error -> error?.let { model.notify(it) } }
            } else {
                PlaylistArt(detail.id, detail.coverVersion, 52.dp)
            }
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                detail?.name ?: "Playlist",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (detail != null) {
                Text(
                    listOfNotNull(
                        if (detail.isMine) null else "Shared by ${detail.owner.username}",
                        songCount(detail.trackCount),
                        formatTotalDuration(detail.totalDuration),
                        if (detail.isMine && detail.isPublic) "open to everyone here" else null,
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (detail != null) {
            if (detail.isMine) {
                IconButton(onClick = onAdd) { Icon(Icons.Filled.Add, contentDescription = "Add songs") }
            } else {
                IconButton(onClick = { model.attempt { model.setPlaylistPinned(detail.id, !detail.isPinned) } }) {
                    Icon(
                        Icons.Filled.PushPin,
                        contentDescription = if (detail.isPinned) "Unpin playlist" else "Pin playlist",
                        tint = if (detail.isPinned) Emerald else Zinc500,
                    )
                }
            }
            MoreButton("More options for this playlist") { model.sheet = Sheet.OfPlaylist(detail.toPlaylist()) }
        }
    }
}

@Composable
private fun PlaylistDownloadButton(detail: PlaylistDetail) {
    val model = LocalAppModel.current
    val playlist = detail.toPlaylist()
    val progress = model.playlistDownloads[detail.id]
    val downloaded = model.downloads.isPlaylistDownloaded(detail.id)
    OutlinedIconButton(
        enabled = progress == null,
        onClick = {
            if (downloaded) model.prompt = Prompt.RemoveDownload(playlist) else model.downloadPlaylist(playlist, detail.tracks)
        },
    ) {
        when {
            progress != null -> DownloadProgress(progress, Modifier.size(20.dp))
            downloaded -> Icon(Icons.Filled.DownloadDone, contentDescription = "Remove the download", tint = Emerald)
            else -> Icon(Icons.Filled.Download, contentDescription = "Download playlist for offline use")
        }
    }
}

@Composable
private fun AddTracksDialog(playlistId: String, onDismiss: () -> Unit) {
    val model = LocalAppModel.current
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<Set<String>>(emptySet()) }
    var query by remember { mutableStateOf("") }

    LaunchedEffect(Unit) { model.refreshLibrary() }

    val tracks = model.tracks
    val detail = model.playlistDetail
    val already = remember(detail) { detail?.tracks?.map { it.id }?.toSet() ?: emptySet() }
    val words = remember(query) { query.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() } }
    val results = remember(tracks, words) {
        val all = tracks.orEmpty()
        if (words.isEmpty()) {
            all.sortedByDescending { it.createdAt }.take(RECENT_TRACKS)
        } else {
            all.asSequence()
                .filter { t ->
                    val hay = "${t.title} ${t.artist} ${t.album}".lowercase()
                    words.all { it in hay }
                }
                .take(MAX_RESULTS)
                .toList()
        }
    }
    val addable = results.filter { it.id !in already && it.id !in busy }

    fun add(list: List<Track>) {
        if (list.isEmpty()) return
        busy = busy + list.map { it.id }
        scope.launch {
            error = null
            try {
                val name = detail?.name ?: "playlist"
                val result = model.addTracksToPlaylist(playlistId, list)
                if (list.size > 1) model.notify(playlistAddMessage(result, list.size, name))
            } catch (e: Exception) {
                error = friendlyError(e)
            } finally {
                busy = busy - list.map { it.id }.toSet()
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add songs") },
        text = {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text("Search your library") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        when {
                            words.isEmpty() -> "Recently added"
                            results.isEmpty() -> "No matches"
                            results.size >= MAX_RESULTS -> "First $MAX_RESULTS matches"
                            results.size == 1 -> "1 match"
                            else -> "${results.size} matches"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    if (words.isNotEmpty() && addable.size > 1) {
                        TextButton(onClick = { add(addable) }) { Text("Add all ${addable.size}") }
                    }
                }
                error?.let {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                when {
                    tracks == null -> LoadingBox(Modifier.heightIn(max = 160.dp))
                    else -> LazyColumn(
                        Modifier
                            .heightIn(max = 360.dp)
                            .fillMaxWidth(),
                    ) {
                        items(results, key = { it.id }) { track ->
                            val inside = track.id in already
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !inside && track.id !in busy) { add(listOf(track)) }
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CoverImage(track, 40.dp)
                                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                                    Text(
                                        track.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        track.artist.ifBlank { "Unknown artist" },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                when {
                                    track.id in busy -> CircularProgressIndicator(
                                        Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    inside -> Icon(
                                        Icons.Filled.Check,
                                        contentDescription = "Already in playlist",
                                        tint = Emerald,
                                    )
                                    else -> Icon(Icons.Filled.Add, contentDescription = "Add", tint = Zinc500)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        },
    )
}

private const val RECENT_TRACKS = 30
private const val MAX_RESULTS = 60
