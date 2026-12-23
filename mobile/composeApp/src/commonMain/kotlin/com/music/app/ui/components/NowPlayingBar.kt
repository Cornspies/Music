package com.music.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.app.LocalAppModel
import com.music.app.Screen
import com.music.app.ui.theme.Emerald

@Composable
fun NowPlayingBar() {
    val model = LocalAppModel.current
    val track = model.currentTrack ?: return
    val isPlaying by model.player.isPlaying.collectAsState()
    // Read only where the line is drawn, so a tick of it redraws nothing else.
    val position = model.player.positionSec.collectAsStateWithLifecycle()

    Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 3.dp) {
        Column(
            Modifier
                .fillMaxWidth()
                .pointerInput(Unit) {
                    var pulled = 0f
                    detectVerticalDragGestures(
                        onDragStart = { pulled = 0f },
                        onDragEnd = { if (pulled < -24.dp.toPx()) model.openPlayer() },
                        onVerticalDrag = { change, dy ->
                            change.consume()
                            pulled += dy
                        },
                    )
                }
                .clickable(onClickLabel = "Open the player") { model.openPlayer() },
        ) {
            LinearProgressIndicator(
                progress = {
                    if (track.duration > 0.0) (position.value / track.duration).toFloat().coerceIn(0f, 1f) else 0f
                },
                modifier = Modifier.fillMaxWidth(),
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                gapSize = 0.dp,
                drawStopIndicator = {},
            )
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CoverImage(track, 44.dp)
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    Text(
                        track.title,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (model.listen.active) {
                            Icon(
                                Icons.Filled.Groups,
                                contentDescription = "Listening together",
                                tint = Emerald,
                                modifier = Modifier.padding(end = 4.dp).size(14.dp),
                            )
                        }
                        Text(
                            track.artist.ifBlank { "Unknown artist" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                BarButton(Icons.AutoMirrored.Filled.PlaylistAdd, "Add to playlist") {
                    model.sheet = Sheet.AddToPlaylist(listOf(track))
                }
                BarButton(Icons.AutoMirrored.Filled.QueueMusic, "Open the queue") { model.push(Screen.Queue) }
                BarButton(
                    if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    if (isPlaying) "Pause" else "Play",
                ) { model.togglePlayPause() }
                BarButton(Icons.Filled.SkipNext, "Next track") { model.next() }
            }
        }
    }
}

// Four of them fit next to a title, on narrow phones too.
@Composable
private fun BarButton(icon: ImageVector, description: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.width(42.dp)) { Icon(icon, contentDescription = description) }
}
