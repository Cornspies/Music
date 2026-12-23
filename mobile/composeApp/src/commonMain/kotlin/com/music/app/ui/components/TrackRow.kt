package com.music.app.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.music.app.LocalAppModel
import com.music.app.api.Track
import com.music.app.offline.DownloadState
import com.music.app.ui.formatDuration
import com.music.app.ui.theme.Emerald
import com.music.app.ui.theme.OnEmerald
import com.music.app.ui.theme.Zinc500

// A song in a list: tap to play it, swipe it right to queue it, and hold it or
// tap the dots for the rest.
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TrackRow(
    track: Track,
    context: List<Track>,
    modifier: Modifier = Modifier,
    playContext: String? = null,
    onRemove: ((String) -> Unit)? = null,
    showActions: Boolean = true,
    swipeLeft: SwipeAction? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val model = LocalAppModel.current
    val selecting = model.selecting
    val selected = track.id in model.selectedIds
    val current by remember(track.id) { derivedStateOf { model.currentTrack?.id == track.id } }

    fun select() = model.toggleSelected(track, context, onRemove)

    fun openSheet() {
        model.sheet = Sheet.Song(track, context, onRemove)
    }

    SwipeRow(
        right = if (selecting || !model.swipeToQueue || !model.canQueue) {
            null
        } else {
            SwipeAction(Icons.AutoMirrored.Filled.PlaylistPlay, Emerald, OnEmerald) { model.addToQueue(listOf(track)) }
        },
        left = swipeLeft.takeIf { !selecting },
        modifier = modifier,
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(if (selected) Emerald.copy(alpha = 0.12f) else Color.Transparent)
                .combinedClickable(
                    onClick = { if (selecting) select() else model.playTrack(track, context, playContext) },
                    onLongClick = { if (selecting) select() else openSheet() },
                    onLongClickLabel = if (selecting) null else "More options",
                )
                .padding(start = 16.dp, end = if (selecting) 16.dp else 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selecting) {
                Checkbox(
                    checked = selected,
                    onCheckedChange = { select() },
                    colors = CheckboxDefaults.colors(checkedColor = Emerald),
                    modifier = Modifier.padding(end = 4.dp).size(32.dp),
                )
            }
            CoverImage(track, 48.dp)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(
                    track.title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (current) Emerald else MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TrackStatus(track)
                    Text(
                        trackSubtitle(track),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (trailing != null) trailing()
            if (showActions && track.uploadedBy.id.isNotEmpty()) {
                UserAvatar(
                    userId = track.uploadedBy.id,
                    username = track.uploadedBy.username,
                    hasAvatar = track.uploadedBy.hasAvatar,
                    size = 18.dp,
                    label = "Uploaded by ${track.uploadedBy.username.ifBlank { "someone" }}",
                    modifier = Modifier.alpha(0.75f),
                )
            }
            if (!selecting) {
                if (showActions) FavoriteButton(track)
                MoreButton("More options for ${track.title}", ::openSheet)
            }
        }
    }
}

// Whether the song is on this phone, or its details are being looked up.
@Composable
private fun TrackStatus(track: Track) {
    val model = LocalAppModel.current
    val modifier = Modifier.padding(end = 6.dp).size(12.dp)
    if (track.metadataStatus == "queued" || track.metadataStatus == "running") {
        CircularProgressIndicator(modifier, strokeWidth = 1.5.dp, color = Emerald)
    }
    when (model.downloads.stateOf(track.id)) {
        DownloadState.DONE -> Icon(Icons.Filled.DownloadDone, "Downloaded", modifier, tint = Emerald)
        DownloadState.DOWNLOADING -> CircularProgressIndicator(modifier, strokeWidth = 1.5.dp, color = Emerald)
        DownloadState.FAILED ->
            Icon(Icons.Filled.ErrorOutline, "Download failed", modifier, tint = MaterialTheme.colorScheme.error)
        DownloadState.NONE -> Unit
    }
}

@Composable
fun FavoriteButton(track: Track) {
    val model = LocalAppModel.current
    IconButton(onClick = { model.toggleFavorite(track) }, modifier = Modifier.width(44.dp)) {
        Icon(
            imageVector = if (track.isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
            contentDescription = if (track.isFavorite) "Remove from favorites" else "Add to favorites",
            tint = if (track.isFavorite) Emerald else Zinc500,
        )
    }
}

fun trackSubtitle(track: Track): String {
    val artist = track.artist.ifBlank { "Unknown artist" }
    return "$artist · ${formatDuration(track.duration)}"
}
