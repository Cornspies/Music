package com.music.app.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.music.app.LocalAppModel
import com.music.app.api.Track
import com.music.app.state.AppModel
import com.music.app.state.QueueItem
import com.music.app.state.ShuffleMode
import com.music.app.ui.components.ConfirmDialog
import com.music.app.ui.components.CoverImage
import com.music.app.ui.components.Overlay
import com.music.app.ui.components.SectionHeader
import com.music.app.ui.components.Sheet
import com.music.app.ui.components.UserAvatar
import com.music.app.ui.components.trackSubtitle
import com.music.app.ui.formatTotalDuration
import com.music.app.ui.songCount
import com.music.app.ui.theme.Emerald
import com.music.app.ui.theme.Zinc500
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

// What plays now and what comes after it, in the order it will play.
@Composable
fun QueueScreen() {
    val model = LocalAppModel.current
    Overlay(onClose = model::pop) { drag ->
        if (model.listen.active) SessionQueue(drag) else OwnQueue(drag)
    }
}

@Composable
private fun OwnQueue(drag: Modifier) {
    val model = LocalAppModel.current
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val rows = remember(list) { RowDrag(list, scope, { model.upcoming }) { item, to -> model.moveInQueue(item, to) } }
    val upcoming = rows.order ?: model.upcoming

    // Scrolls on while a row is held at an end of the list.
    LaunchedEffect(rows.held) {
        while (rows.held != null) {
            withFrameNanos {}
            val step = rows.pastTheEdge()
            if (step != 0f) {
                list.scrollBy(step)
                rows.settle()
            }
        }
    }

    QueueHeader(
        title = "Queue",
        next = remember(upcoming) { upcoming.map { it.track } },
        drag = drag,
        onClear = if (upcoming.isEmpty()) null else model::clearQueue,
    )
    LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(bottom = 24.dp)) {
        model.currentTrack?.let { track -> item(key = "now") { CurrentRow(track) } }
        item(key = "next") { SectionHeader("Next up") }
        items(upcoming, key = { it.key }) { item ->
            val held = rows.held == item.key
            QueueRow(
                track = item.track,
                onPlay = { model.playFromQueue(item) },
                onMore = { model.sheet = Sheet.Song(item.track, queued = item) },
                onRemove = { model.removeFromQueue(item) },
                modifier = if (held) {
                    Modifier
                        .zIndex(1f)
                        .graphicsLayer { translationY = rows.offsetOf(item.key) }
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                } else {
                    Modifier.animateItem().graphicsLayer { translationY = rows.offsetOf(item.key) }
                }.semantics {
                    // Instead of the handle, for a screen reader.
                    customActions = listOf(
                        CustomAccessibilityAction("Move up") { model.moveBy(item, -1) },
                        CustomAccessibilityAction("Move down") { model.moveBy(item, 1) },
                    )
                },
                mark = if (item.added) {
                    {
                        Icon(
                            Icons.AutoMirrored.Filled.PlaylistPlay,
                            contentDescription = "Added to the queue",
                            tint = Emerald,
                            modifier = Modifier.padding(end = 4.dp).size(16.dp),
                        )
                    }
                } else {
                    null
                },
            ) {
                Icon(
                    Icons.Filled.DragHandle,
                    contentDescription = null,
                    tint = Zinc500,
                    modifier = Modifier
                        .pointerInput(item.key) {
                            detectVerticalDragGestures(
                                onDragStart = { rows.pickUp(item.key) },
                                onDragEnd = rows::drop,
                                onDragCancel = rows::drop,
                                onVerticalDrag = { change, dy ->
                                    change.consume()
                                    rows.drag(dy)
                                },
                            )
                        }
                        .padding(12.dp),
                )
            }
        }
        item(key = "end") {
            QueueNote(
                when {
                    upcoming.isEmpty() -> "Nothing here yet. Swipe a song to the right to add it, or hold it for more."
                    model.shuffleMode == ShuffleMode.RANDOM -> "Shuffle picks more songs as it goes."
                    else -> return@item
                },
            )
        }
    }
}

private fun AppModel.moveBy(item: QueueItem, by: Int): Boolean {
    val to = upcoming.indexOfFirst { it.key == item.key } + by
    if (to !in upcoming.indices) return false
    moveInQueue(item, to)
    return true
}

// Moves the rows of a list by a handle. While one is held, [order] is the list
// as it would be if it was dropped now.
private class RowDrag(
    private val list: LazyListState,
    private val scope: CoroutineScope,
    private val rows: () -> List<QueueItem>,
    private val onDrop: (QueueItem, Int) -> Unit,
) {
    var held by mutableStateOf<Int?>(null)
        private set
    var order by mutableStateOf<List<QueueItem>?>(null)
        private set

    // Where the held row is on the screen, wherever the list has its place for it.
    private var top by mutableFloatStateOf(0f)

    // The row that was let go, on the rest of its way.
    private var dropped by mutableStateOf<Int?>(null)
    private val falling = Animatable(0f)

    private fun placeOf(key: Int) = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }

    fun offsetOf(key: Int): Float = when (key) {
        held -> placeOf(key)?.let { top - it.offset } ?: 0f
        dropped -> falling.value
        else -> 0f
    }

    fun pickUp(key: Int) {
        top = placeOf(key)?.offset?.toFloat() ?: return
        order = rows()
        held = key
    }

    fun drag(dy: Float) {
        top += dy
        settle()
    }

    // Changes places with the row that the held one is over.
    fun settle() {
        val key = held ?: return
        val items = order ?: return
        val row = placeOf(key) ?: return
        val middle = top + row.size / 2f
        val over = list.layoutInfo.visibleItemsInfo
            .firstOrNull { it.key is Int && it.key != key && middle >= it.offset && middle < it.offset + it.size } ?: return
        val from = items.indexOfFirst { it.key == key }
        val to = items.indexOfFirst { it.key == over.key }
        // Not before the list has caught up with the last change.
        if (from < 0 || to < 0 || to - from != over.index - row.index) return
        if (list.firstVisibleItemIndex in setOf(row.index, over.index)) {
            // Or the list would scroll along with its first row.
            list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
        }
        order = items.toMutableList().apply { add(to, removeAt(from)) }
    }

    fun pastTheEdge(): Float {
        val row = held?.let(::placeOf) ?: return 0f
        val above = top - list.layoutInfo.viewportStartOffset
        val below = top + row.size - list.layoutInfo.viewportEndOffset
        val past = if (below > 0) below else if (above < 0) above else 0f
        return (past / 5).coerceIn(-40f, 40f)
    }

    fun drop() {
        val key = held ?: return
        val items = order.orEmpty()
        val rest = offsetOf(key)
        val at = items.indexOfFirst { it.key == key }
        held = null
        order = null
        dropped = key
        scope.launch {
            falling.snapTo(rest)
            falling.animateTo(0f)
            if (dropped == key) dropped = null
        }
        // By the row above it: some of the others can have played meanwhile.
        val above = items.getOrNull(at - 1)?.key
        val others = rows().filter { it.key != key }
        items.getOrNull(at)?.let { item -> onDrop(item, others.indexOfFirst { it.key == above } + 1) }
    }
}

@Composable
private fun SessionQueue(drag: Modifier) {
    val model = LocalAppModel.current
    val listen = model.listen
    val session = listen.session ?: return
    val upcoming = listen.upcoming()
    var confirmClear by remember { mutableStateOf(false) }

    QueueHeader(
        title = "Session queue",
        next = remember(upcoming) { upcoming.map { it.track } },
        drag = drag,
        onClear = if (session.isHost && upcoming.isNotEmpty()) ({ confirmClear = true }) else null,
    )
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        model.currentTrack?.let { track -> item(key = "now") { CurrentRow(track) } }
        item(key = "next") { SectionHeader("Next up") }
        items(upcoming, key = { it.id }) { entry ->
            QueueRow(
                track = entry.track,
                onPlay = if (session.canControl) ({ listen.jump(entry) }) else null,
                onMore = { model.sheet = Sheet.Song(entry.track) },
                onRemove = if (listen.canRemove(entry)) ({ listen.remove(entry) }) else null,
                modifier = Modifier.animateItem(),
            ) {
                UserAvatar(
                    userId = entry.addedBy.id,
                    username = entry.addedBy.username,
                    hasAvatar = entry.addedBy.hasAvatar,
                    size = 20.dp,
                    label = "Added by ${entry.addedBy.username}",
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
            }
        }
        if (upcoming.isEmpty()) {
            item(key = "end") {
                QueueNote(
                    if (session.canControl) {
                        "Nothing here yet. Swipe a song to the right to add it for everyone."
                    } else {
                        "Nothing here yet. ${session.host.username} chooses what plays."
                    },
                )
            }
        }
    }

    if (confirmClear) {
        ConfirmDialog(
            title = "Clear the queue?",
            text = "${songCount(upcoming.size)} after the one playing now will be removed for everyone in the session.",
            confirm = "Clear",
            onDismiss = { confirmClear = false },
            onConfirm = listen::clear,
        )
    }
}

@Composable
private fun QueueHeader(title: String, next: List<Track>, drag: Modifier, onClear: (() -> Unit)?) {
    val model = LocalAppModel.current
    val current = model.currentTrack
    Row(
        drag.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = { model.pop() }) {
            Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Close the queue")
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            if (next.isNotEmpty()) {
                val length = remember(next) { formatTotalDuration(next.sumOf { it.duration }) }
                Text(
                    "${songCount(next.size)} to come · $length",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (current != null) {
            IconButton(onClick = { model.sheet = Sheet.AddToPlaylist(listOf(current) + next) }) {
                Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = "Add the queue to a playlist")
            }
        }
        if (onClear != null) TextButton(onClick = onClear) { Text("Clear") }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CurrentRow(track: Track) {
    val model = LocalAppModel.current
    val isPlaying by model.player.isPlaying.collectAsState()
    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = { model.openPlayer() }, onLongClick = { model.sheet = Sheet.Song(track) })
            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverImage(track, 56.dp)
        QueueTitle(track, highlighted = true, modifier = Modifier.weight(1f))
        IconButton(onClick = { model.togglePlayPause() }) {
            Icon(
                if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = if (isPlaying) "Pause" else "Play",
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QueueRow(
    track: Track,
    onPlay: (() -> Unit)?,
    onMore: () -> Unit,
    onRemove: (() -> Unit)?,
    modifier: Modifier = Modifier,
    mark: (@Composable () -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier
            .fillMaxWidth()
            .combinedClickable(onClick = { onPlay?.invoke() }, onLongClick = onMore, onLongClickLabel = "More options")
            .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverImage(track, 44.dp)
        QueueTitle(track, mark = mark, modifier = Modifier.weight(1f))
        if (onRemove != null) {
            IconButton(onClick = onRemove, modifier = Modifier.width(40.dp)) {
                Icon(Icons.Filled.Close, contentDescription = "Remove ${track.title} from the queue", tint = Zinc500)
            }
        }
        trailing()
    }
}

@Composable
private fun QueueTitle(
    track: Track,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    mark: (@Composable () -> Unit)? = null,
) {
    Column(modifier.padding(horizontal = 12.dp)) {
        Text(
            track.title,
            style = MaterialTheme.typography.bodyLarge,
            color = if (highlighted) Emerald else MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            mark?.invoke()
            Text(
                trackSubtitle(track),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun QueueNote(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
    )
}
