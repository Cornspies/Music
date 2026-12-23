package com.music.app.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.music.app.LocalAppModel
import com.music.app.Screen
import com.music.app.api.Track
import com.music.app.ui.components.ArtistAvatar
import com.music.app.ui.components.CollectionRow
import com.music.app.ui.components.CoverImage
import com.music.app.ui.components.EmptyState
import com.music.app.ui.components.ErrorState
import com.music.app.ui.components.LoadingBox
import com.music.app.ui.components.Prompt
import com.music.app.ui.components.RefreshableContent
import com.music.app.ui.components.SwipeAction
import com.music.app.ui.components.TrackRow
import com.music.app.ui.components.albumSheet
import com.music.app.ui.components.artistSheet
import com.music.app.ui.components.rememberTabListState
import com.music.app.ui.songCount

private val SORT_OPTIONS = listOf(
    "created" to "Recently added",
    "title" to "Title",
    "artist" to "Artist",
    "plays" to "Most played",
    "recent" to "Recently played",
)

private enum class LibraryView(val label: String) { SONGS("Songs"), ALBUMS("Albums"), ARTISTS("Artists") }

@Composable
fun LibraryScreen() {
    val model = LocalAppModel.current
    LaunchedEffect(Unit) { model.refreshLibrary() }

    var view by rememberSaveable { mutableStateOf(LibraryView.SONGS) }
    val songs = rememberTabListState()
    val albums = rememberTabListState()
    val artists = rememberTabListState()
    val tracks = model.tracks
    if (view != LibraryView.SONGS) LaunchedEffect(tracks) { model.groupLibrary() }
    val groups = model.libraryGroups

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Library", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Text(
                    when (view) {
                        LibraryView.SONGS -> songCount(tracks?.size ?: 0)
                        LibraryView.ALBUMS -> "${groups?.albums?.size ?: "…"} albums"
                        LibraryView.ARTISTS -> "${groups?.artists?.size ?: "…"} artists"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (view == LibraryView.SONGS) SortButton()
            IconButton(onClick = { model.push(Screen.Upload) }) {
                Icon(Icons.Filled.CloudUpload, contentDescription = "Upload music")
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LibraryView.entries.forEach {
                    FilterChip(selected = view == it, onClick = { view = it }, label = { Text(it.label, maxLines = 1) })
                }
            }
            if (view == LibraryView.SONGS && !tracks.isNullOrEmpty()) {
                FilledTonalIconButton(onClick = { model.playAll(tracks, shuffled = true) }) {
                    Icon(Icons.Filled.Shuffle, contentDescription = "Shuffle all songs")
                }
                FilledIconButton(onClick = { model.playAll(tracks) }) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = "Play all songs")
                }
            }
        }

        when {
            model.tracksLoading && tracks == null -> LoadingBox()
            model.tracksError != null && tracks == null ->
                ErrorState(model.tracksError ?: "Could not load library") { model.loadLibrary() }
            tracks.isNullOrEmpty() -> EmptyState(Icons.Filled.MusicNote, "No music yet")
            view != LibraryView.SONGS && groups == null -> LoadingBox()
            else -> RefreshableContent(
                isRefreshing = model.tracksLoading,
                onRefresh = { model.loadLibrary() },
            ) {
                when (view) {
                    LibraryView.SONGS -> LazyColumn(Modifier.fillMaxSize(), songs) {
                        items(tracks, key = { it.id }) { track ->
                            TrackRow(track, tracks, swipeLeft = deleteSwipe(track))
                        }
                    }
                    LibraryView.ALBUMS -> LazyColumn(Modifier.fillMaxSize(), albums) {
                        items(groups?.albums.orEmpty(), key = { "${it.name}\n${it.artist}" }) { album ->
                            CollectionRow(
                                title = album.name,
                                subtitle = "${album.artist} · ${songCount(album.tracks.size)}",
                                onClick = { model.openAlbum(album.name, album.artist) },
                                onMore = { model.sheet = albumSheet(album) },
                            ) { CoverImage(album.cover, 52.dp) }
                        }
                    }
                    LibraryView.ARTISTS -> LazyColumn(Modifier.fillMaxSize(), artists) {
                        items(groups?.artists.orEmpty(), key = { it.name }) { artist ->
                            CollectionRow(
                                title = artist.name,
                                subtitle = songCount(artist.tracks.size),
                                onClick = { model.openArtist(artist.name) },
                                onMore = { model.sheet = artistSheet(artist) },
                            ) { ArtistAvatar(artist.name, 52.dp, cover = artist.cover) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SortButton() {
    val model = LocalAppModel.current
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "Sort")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            SORT_OPTIONS.forEach { (value, label) ->
                DropdownMenuItem(
                    text = { Text(label) },
                    onClick = {
                        open = false
                        model.setLibrarySort(value)
                    },
                    trailingIcon = {
                        if (model.tracksSort == value) Icon(Icons.Filled.Check, contentDescription = null)
                    },
                )
            }
        }
    }
}

// Off unless it is switched on in the profile.
@Composable
private fun deleteSwipe(track: Track): SwipeAction? {
    val model = LocalAppModel.current
    val mine = model.user?.let { it.id == track.uploadedBy.id || it.isAdmin } == true
    if (!mine || !model.swipeToDelete) return null
    val colors = MaterialTheme.colorScheme
    return SwipeAction(Icons.Filled.Delete, colors.errorContainer, colors.onErrorContainer, distance = 140.dp) {
        model.prompt = Prompt.DeleteTrack(track)
    }
}
