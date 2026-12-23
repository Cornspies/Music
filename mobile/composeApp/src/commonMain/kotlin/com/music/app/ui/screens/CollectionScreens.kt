package com.music.app.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.music.app.LocalAppModel
import com.music.app.Screen
import com.music.app.api.Track
import com.music.app.ui.AlbumGroup
import com.music.app.ui.ArtistGroup
import com.music.app.ui.albumContext
import com.music.app.ui.albumTracks
import com.music.app.ui.albumsIn
import com.music.app.ui.artistContext
import com.music.app.ui.artistKey
import com.music.app.ui.components.ArtistAvatar
import com.music.app.ui.components.CoverImage
import com.music.app.ui.components.EmptyState
import com.music.app.ui.components.LoadingBox
import com.music.app.ui.components.MixCollage
import com.music.app.ui.components.MoreButton
import com.music.app.ui.components.PlayButtons
import com.music.app.ui.components.SectionHeader
import com.music.app.ui.components.Sheet
import com.music.app.ui.components.TrackRow
import com.music.app.ui.components.albumSheet
import com.music.app.ui.components.artistSheet
import com.music.app.ui.components.mixSheet
import com.music.app.ui.formatTotalDuration
import com.music.app.ui.songCount
import com.music.app.ui.theme.Emerald
import com.music.app.ui.theme.Zinc400
import com.music.app.ui.tracksBy

@Composable
private fun CollectionLayout(
    eyebrow: String,
    title: String,
    subtitle: String,
    tracks: List<Track>,
    playContext: String?,
    sheet: Sheet?,
    art: @Composable () -> Unit,
    extra: (LazyListScope.() -> Unit)? = null,
) {
    val model = LocalAppModel.current
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { model.pop() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Spacer(Modifier.weight(1f))
            if (sheet != null) MoreButton("More options for $title") { model.sheet = sheet }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    art()
                    Spacer(Modifier.height(16.dp))
                    Text(
                        eyebrow.uppercase(),
                        style = MaterialTheme.typography.labelSmall,
                        color = Emerald,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        title,
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Black,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = Zinc400,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(14.dp))
                    if (tracks.isNotEmpty()) PlayButtons(tracks, playContext, Modifier.widthIn(max = 400.dp))
                    Spacer(Modifier.height(8.dp))
                }
            }
            extra?.invoke(this)
            if (tracks.isEmpty()) {
                item { EmptyState(Icons.Filled.MusicNote, "No tracks here") }
            } else {
                items(tracks, key = { it.id }) { track ->
                    TrackRow(track = track, context = tracks, playContext = playContext)
                }
            }
        }
    }
}

private fun summary(tracks: List<Track>): String =
    "${songCount(tracks.size)} · ${formatTotalDuration(tracks.sumOf { it.duration })}"

@Composable
fun MixScreen(screen: Screen.Mix) {
    val model = LocalAppModel.current
    val home = model.home
    LaunchedEffect(Unit) { if (home == null) model.loadHome() }
    val mix = home?.mixes?.firstOrNull { it.id == screen.id }
    val all = model.tracks
    val byId = remember(all) { all.orEmpty().associateBy { it.id } }
    if (home == null || all == null) {
        LoadingBox()
        return
    }
    if (mix == null) {
        EmptyState(Icons.Filled.Album, "This mix isn't around today")
        return
    }
    val tracks = mix.trackIds.mapNotNull { byId[it] }
    CollectionLayout(
        eyebrow = if (mix.kind == "artist") "Mix for you" else "Made for you",
        title = mix.title,
        subtitle = listOf(mix.subtitle, summary(tracks)).filter { it.isNotBlank() }.joinToString(" · "),
        tracks = tracks,
        playContext = "mix:${mix.id}",
        sheet = if (tracks.isEmpty()) null else mixSheet(mix, tracks),
        art = { MixCollage(mix, byId, Modifier.size(220.dp)) },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ArtistScreen(screen: Screen.Artist) {
    val model = LocalAppModel.current
    val all = model.tracks
    LaunchedEffect(Unit) { if (all == null) model.loadLibrary() }
    val tracks = remember(all, screen.name) { tracksBy(screen.name, all.orEmpty()) }
    val albums = remember(tracks) { albumsIn(tracks) }
    val artist = remember(tracks) { ArtistGroup(screen.name, tracks) }
    val home = model.home
    val picture = home?.topArtists?.firstOrNull { artistKey(it.name) == artistKey(screen.name) }?.picture
        ?: home?.suggestedArtists?.firstOrNull { artistKey(it.name) == artistKey(screen.name) }?.picture
    if (all == null) {
        LoadingBox()
        return
    }
    CollectionLayout(
        eyebrow = "Artist",
        title = screen.name,
        subtitle = summary(tracks) + if (albums.isNotEmpty()) " · ${albums.size} ${if (albums.size == 1) "album" else "albums"}" else "",
        tracks = tracks,
        playContext = artistContext(screen.name),
        sheet = if (tracks.isEmpty()) null else artistSheet(artist, picture),
        art = { ArtistAvatar(screen.name, 200.dp, picture = picture, cover = artist.cover) },
        extra = if (albums.isEmpty()) null else {
            {
                item { SectionHeader("Albums") }
                item {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(albums, key = { "${it.name}\n${it.artist}" }) { album ->
                            Column(
                                Modifier
                                    .width(120.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .combinedClickable(
                                        onClick = { model.openAlbum(album.name, album.artist) },
                                        // All of the album, not only this artist's songs on it.
                                        onLongClick = {
                                            model.sheet = albumSheet(
                                                AlbumGroup(album.name, album.artist, albumTracks(album.name, album.artist, all)),
                                            )
                                        },
                                        onLongClickLabel = "More options",
                                    ),
                            ) {
                                CoverImage(album.cover, 120.dp)
                                Spacer(Modifier.height(6.dp))
                                Text(album.name, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                item { SectionHeader("Songs") }
            }
        },
    )
}

@Composable
fun AlbumScreen(screen: Screen.Album) {
    val model = LocalAppModel.current
    val all = model.tracks
    LaunchedEffect(Unit) { if (all == null) model.loadLibrary() }
    val tracks = remember(all, screen) { albumTracks(screen.name, screen.artist, all.orEmpty()) }
    if (all == null) {
        LoadingBox()
        return
    }
    val cover = tracks.firstOrNull { it.hasCover } ?: tracks.firstOrNull()
    CollectionLayout(
        eyebrow = "Album",
        title = screen.name,
        subtitle = listOfNotNull(
            screen.artist.ifBlank { "Unknown artist" },
            tracks.map { it.artist }.distinct().size.takeIf { it > 1 }?.let { "$it artists" },
            summary(tracks),
        ).joinToString(" · "),
        tracks = tracks,
        playContext = albumContext(screen.name, screen.artist),
        sheet = if (tracks.isEmpty()) null else albumSheet(AlbumGroup(screen.name, screen.artist, tracks)),
        art = {
            if (cover != null) {
                CoverImage(cover, 220.dp, corner = 12.dp)
            } else {
                Icon(Icons.Filled.Album, contentDescription = null, modifier = Modifier.size(120.dp))
            }
        },
    )
}
