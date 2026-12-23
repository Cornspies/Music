package com.music.app.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.music.app.LocalAppModel
import com.music.app.api.Track
import com.music.app.ui.theme.Zinc400
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

// The list of a tab: tapping the tab again takes it to the top.
@Composable
fun rememberTabListState(): LazyListState {
    val model = LocalAppModel.current
    val list = rememberLazyListState()
    LaunchedEffect(list) {
        snapshotFlow { model.tabTaps }.drop(1).collect { list.animateScrollToItem(0) }
    }
    return list
}

// What a swipe on a row does, once it has gone on for [distance].
class SwipeAction(
    val icon: ImageVector,
    val color: Color,
    val tint: Color,
    val distance: Dp = 72.dp,
    val run: () -> Unit,
)

@Composable
fun SwipeRow(
    right: SwipeAction?,
    left: SwipeAction?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val toRight by rememberUpdatedState(right)
    val toLeft by rememberUpdatedState(left)
    var offset by remember { mutableFloatStateOf(0f) }
    var settling by remember { mutableStateOf<Job?>(null) }
    val action by remember { derivedStateOf { if (offset > 0f) toRight else if (offset < 0f) toLeft else null } }
    val farEnough by remember(density) {
        derivedStateOf { action?.let { abs(offset) >= with(density) { it.distance.toPx() } } == true }
    }

    val drag = rememberDraggableState { dx ->
        fun reach(action: SwipeAction?) = action?.let { with(density) { it.distance.toPx() } * 1.4f } ?: 0f
        val before = farEnough
        offset = (offset + dx).coerceIn(-reach(toLeft), reach(toRight))
        if (farEnough && !before) haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
    }

    Box(modifier.fillMaxWidth()) {
        action?.let { shown ->
            Box(
                Modifier
                    .matchParentSize()
                    .background(if (farEnough) shown.color else shown.color.copy(alpha = 0.45f))
                    .padding(horizontal = 24.dp),
                contentAlignment = if (shown === toRight) Alignment.CenterStart else Alignment.CenterEnd,
            ) { Icon(shown.icon, contentDescription = null, tint = shown.tint) }
        }
        Box(
            Modifier
                .offset { IntOffset(offset.roundToInt(), 0) }
                .background(if (action != null) MaterialTheme.colorScheme.background else Color.Transparent)
                .draggable(
                    state = drag,
                    orientation = Orientation.Horizontal,
                    enabled = right != null || left != null,
                    onDragStarted = { settling?.cancel() },
                    onDragStopped = {
                        if (farEnough) action?.run?.invoke()
                        settling = launch {
                            animate(offset, 0f, animationSpec = spring(stiffness = Spring.StiffnessMedium)) { value, _ -> offset = value }
                        }
                    },
                ),
        ) { content() }
    }
}

// The button at the end of a row that opens its sheet. Holding the row does too.
@Composable
fun MoreButton(description: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.width(40.dp)) {
        Icon(Icons.Filled.MoreVert, contentDescription = description, tint = Zinc400)
    }
}

// A row for something that holds songs: an album, an artist, a playlist.
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CollectionRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    onMore: (() -> Unit)?,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit = {},
    art: @Composable () -> Unit,
) {
    Row(
        modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onMore, onLongClickLabel = "More options")
            .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        art()
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        trailing()
        if (onMore != null) MoreButton("More options for $title", onMore)
    }
}

// Play, Shuffle and Add to queue for a whole list, and [more] next to them.
@Composable
fun PlayButtons(
    tracks: List<Track>,
    playContext: String?,
    modifier: Modifier = Modifier,
    more: @Composable RowScope.() -> Unit = {},
) {
    val model = LocalAppModel.current
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(
            onClick = { model.playAll(tracks, playContext = playContext) },
            contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
            modifier = Modifier.weight(1f),
        ) {
            Icon(Icons.Filled.PlayArrow, contentDescription = null)
            Spacer(Modifier.width(4.dp))
            Text("Play", maxLines = 1)
        }
        OutlinedButton(
            onClick = { model.playAll(tracks, playContext = playContext, shuffled = true) },
            contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
            modifier = Modifier.weight(1f),
        ) {
            Icon(Icons.Filled.Shuffle, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(4.dp))
            Text("Shuffle", maxLines = 1)
        }
        if (model.canQueue) {
            OutlinedIconButton(onClick = { model.addToQueue(tracks) }) {
                Icon(Icons.AutoMirrored.Filled.PlaylistPlay, contentDescription = "Add all to the queue")
            }
        }
        more()
    }
}
