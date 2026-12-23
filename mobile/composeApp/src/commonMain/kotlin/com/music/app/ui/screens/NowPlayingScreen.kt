package com.music.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.app.LocalAppModel
import com.music.app.Screen
import com.music.app.api.Track
import com.music.app.state.RepeatMode
import com.music.app.state.ShuffleMode
import com.music.app.ui.components.CoverImage
import com.music.app.ui.components.EmptyState
import com.music.app.ui.components.FavoriteButton
import com.music.app.ui.components.LyricsScreen
import com.music.app.ui.components.LyricsStrip
import com.music.app.ui.components.Overlay
import com.music.app.ui.components.Sheet
import com.music.app.ui.components.WaveformBar
import com.music.app.ui.formatDuration
import com.music.app.ui.theme.Emerald
import com.music.app.ui.theme.OnEmerald
import com.music.app.ui.theme.Zinc400
import com.music.app.ui.theme.Zinc500
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun NowPlayingScreen() {
    val model = LocalAppModel.current
    var lyricsOpen by remember { mutableStateOf(false) }
    val track = model.currentTrack

    Overlay(onClose = model::pop, onSwipeUp = { model.push(Screen.Queue) }) { drag ->
        if (track != null) {
            NowPlayingContent(track, drag, onLyrics = { lyricsOpen = true })
        } else {
            Header("", Zinc400) {}
            EmptyState(Icons.Filled.MusicNote, "Nothing playing", drag.fillMaxSize())
        }
    }

    AnimatedVisibility(
        visible = lyricsOpen && track != null,
        enter = slideInVertically(tween(260)) { it } + fadeIn(tween(200)),
        exit = slideOutVertically(tween(220)) { it } + fadeOut(tween(180)),
    ) {
        if (track != null) LyricsScreen(track, onClose = { lyricsOpen = false })
    }
}

@Composable
private fun Header(title: String, color: Color, actions: @Composable () -> Unit) {
    val model = LocalAppModel.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { model.pop() }) {
            Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Back")
        }
        Text(
            title,
            style = MaterialTheme.typography.labelLarge,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        actions()
    }
}

@Composable
private fun NowPlayingContent(track: Track, drag: Modifier, onLyrics: () -> Unit) {
    val model = LocalAppModel.current
    val isPlaying by model.player.isPlaying.collectAsState()

    LaunchedEffect(track.id, track.hasWaveform) { model.loadWaveform(track) }
    val waveform = model.waveformFor(track)

    val scope = rememberCoroutineScope()
    val coverOffset = remember { Animatable(0f) }
    val skipThresholdPx = with(LocalDensity.current) { 80.dp.toPx() }
    var skipping by remember { mutableStateOf(false) }
    val session = model.listen.session
    val canSkip = session?.canControl ?: true
    LaunchedEffect(track.id) { model.loadLyrics(track) }
    val lyrics = model.lyricsFor(track)?.takeIf { it.found && !(it.instrumental && it.plain.isBlank()) }

    Column(Modifier.fillMaxSize().then(drag)) {
        Header(
            if (session != null) {
                val people = session.members.size
                "Listening together · $people ${if (people == 1) "person" else "people"}"
            } else {
                "Now playing"
            },
            if (session != null) Emerald else Zinc400,
        ) {
            IconButton(onClick = { model.push(Screen.Listen) }) {
                Icon(
                    Icons.Filled.Groups,
                    contentDescription = "Listen together",
                    tint = if (session != null) Emerald else Zinc400,
                )
            }
            IconButton(onClick = { model.sheet = Sheet.Song(track) }) {
                Icon(Icons.Filled.MoreVert, contentDescription = "More options", tint = Zinc400)
            }
        }

        Column(Modifier.weight(1f).padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        BoxWithConstraints(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            val edge = minOf(maxWidth, maxHeight)
            val widthPx = constraints.maxWidth.toFloat()
            CoverImage(
                track,
                Modifier
                    .size(edge)
                    .offset { IntOffset(coverOffset.value.roundToInt(), 0) }
                    .pointerInput(Unit) {
                        detectHorizontalDragGestures(
                            onDragEnd = {
                                if (skipping) return@detectHorizontalDragGestures
                                val dx = coverOffset.value
                                when {
                                    dx < -skipThresholdPx -> scope.launch {
                                        skipping = true
                                        coverOffset.animateTo(-widthPx, tween(150))
                                        model.next()
                                        coverOffset.snapTo(widthPx)
                                        coverOffset.animateTo(0f, tween(200))
                                        skipping = false
                                    }
                                    dx > skipThresholdPx -> scope.launch {
                                        skipping = true
                                        coverOffset.animateTo(widthPx, tween(150))
                                        model.previous(restartFirst = false)
                                        coverOffset.snapTo(-widthPx)
                                        coverOffset.animateTo(0f, tween(200))
                                        skipping = false
                                    }
                                    else -> scope.launch {
                                        coverOffset.animateTo(0f, spring(stiffness = Spring.StiffnessMedium))
                                    }
                                }
                            },
                            onDragCancel = { scope.launch { coverOffset.animateTo(0f) } },
                            onHorizontalDrag = { change, dx ->
                                change.consume()
                                if (!skipping) scope.launch { coverOffset.snapTo(coverOffset.value + dx) }
                            },
                        )
                    },
                corner = 20.dp,
                placeholderSize = edge / 3,
            )
        }

        if (lyrics != null) {
            LyricsStrip(lyrics, onClick = onLyrics)
            Spacer(Modifier.height(10.dp))
        }

        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    track.title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    track.artist.ifBlank { "Unknown artist" } +
                        (track.album.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Zinc400,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable { model.sheet = Sheet.Song(track) },
                )
            }
            IconButton(onClick = { model.sheet = Sheet.AddToPlaylist(listOf(track)) }) {
                Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = "Add to playlist", tint = Zinc400)
            }
            FavoriteButton(track)
        }

        Spacer(Modifier.height(8.dp))

        SeekSection(track, waveform)

        Spacer(Modifier.height(8.dp))

        Row(
            Modifier
                .fillMaxWidth()
                .padding(bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            IconButton(onClick = { model.cycleShuffle() }, enabled = session == null) {
                val tint = if (model.shuffle && session == null) Emerald else Zinc500
                Box {
                    Icon(
                        Icons.Filled.Shuffle,
                        contentDescription = when (model.shuffleMode) {
                            ShuffleMode.OFF -> "Shuffle off"
                            ShuffleMode.RANDOM -> "Shuffle on"
                            ShuffleMode.NO_REPEAT -> "Shuffle without repeats"
                        },
                        tint = tint,
                    )
                    if (model.shuffleMode == ShuffleMode.NO_REPEAT) {
                        Box(
                            Modifier
                                .align(Alignment.TopEnd)
                                .offset(x = 3.dp, y = (-3).dp)
                                .size(6.dp)
                                .background(tint, CircleShape),
                        )
                    }
                }
            }
            IconButton(onClick = { model.previous() }, enabled = canSkip) {
                Icon(
                    Icons.Filled.SkipPrevious,
                    contentDescription = "Previous track",
                    modifier = Modifier.size(34.dp),
                )
            }
            Box(
                Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(Emerald)
                    .clickable { model.togglePlayPause() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (isPlaying) "Pause" else "Play",
                    tint = OnEmerald,
                    modifier = Modifier.size(32.dp),
                )
            }
            IconButton(onClick = { model.next() }, enabled = canSkip) {
                Icon(
                    Icons.Filled.SkipNext,
                    contentDescription = "Next track",
                    modifier = Modifier.size(34.dp),
                )
            }
            IconButton(enabled = session == null, onClick = {
                model.repeatMode = when (model.repeatMode) {
                    RepeatMode.OFF -> RepeatMode.ALL
                    RepeatMode.ALL -> RepeatMode.ONE
                    RepeatMode.ONE -> RepeatMode.OFF
                }
            }) {
                Icon(
                    if (model.repeatMode == RepeatMode.ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat,
                    contentDescription = when (model.repeatMode) {
                        RepeatMode.OFF -> "Repeat off"
                        RepeatMode.ALL -> "Repeat queue"
                        RepeatMode.ONE -> "Repeat track"
                    },
                    tint = if (model.repeatMode != RepeatMode.OFF && session == null) Emerald else Zinc500,
                )
            }
        }

        NextUp()
        }
    }
}

// What comes next, and the way to the rest of it.
@Composable
private fun NextUp() {
    val model = LocalAppModel.current
    val listen = model.listen
    val next = if (listen.active) listen.upcoming().firstOrNull()?.track else model.upcoming.firstOrNull()?.track
    Row(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surface)
            .clickable(onClickLabel = "Open the queue") { model.push(Screen.Queue) }
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null, tint = Zinc400, modifier = Modifier.size(20.dp))
        Text(
            when {
                model.repeatMode == RepeatMode.ONE && !listen.active -> "Queue · repeating this song"
                next != null -> "Next: ${next.title} · ${next.artist.ifBlank { "Unknown artist" }}"
                else -> "Queue"
            },
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
        )
        Icon(Icons.Filled.KeyboardArrowUp, contentDescription = null, tint = Zinc500, modifier = Modifier.size(20.dp))
    }
}

private val PLACEHOLDER_PEAKS: List<Int> = List(200) { 6 }

// Reads the playback position here rather than in NowPlayingContent, so only the seek bar
// and the time redraw on every position tick, not the whole screen.
@Composable
private fun SeekSection(track: Track, waveform: List<Int>?) {
    val model = LocalAppModel.current
    val position by model.player.positionSec.collectAsStateWithLifecycle()
    var dragValue by remember { mutableStateOf<Double?>(null) }
    val duration = track.duration
    val shownPosition = dragValue ?: position

    SeekBar(
        waveform = waveform,
        expectWaveform = track.hasWaveform,
        position = shownPosition,
        duration = duration,
        onPreview = { dragValue = it },
        onSeek = {
            model.seekTo(it)
            dragValue = null
        },
    )
    Row(Modifier.fillMaxWidth()) {
        Text(formatDuration(shownPosition), style = MaterialTheme.typography.labelSmall, color = Zinc400)
        Spacer(Modifier.weight(1f))
        Text(formatDuration(duration), style = MaterialTheme.typography.labelSmall, color = Zinc400)
    }
}

@Composable
private fun SeekBar(
    waveform: List<Int>?,
    expectWaveform: Boolean,
    position: Double,
    duration: Double,
    onPreview: (Double) -> Unit,
    onSeek: (Double) -> Unit,
) {
    val enabled = duration > 0.0
    if (waveform != null || expectWaveform) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(48.dp)
                .pointerInput(enabled, duration) {
                    if (!enabled) return@pointerInput
                    detectTapGestures { offset ->
                        onSeek((offset.x / size.width).coerceIn(0f, 1f) * duration)
                    }
                }
                .pointerInput(enabled, duration) {
                    if (!enabled) return@pointerInput
                    var x = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            x = offset.x
                            onPreview((x / size.width).coerceIn(0f, 1f) * duration)
                        },
                        onDragEnd = { onSeek((x / size.width).coerceIn(0f, 1f) * duration) },
                        onDragCancel = { onSeek((x / size.width).coerceIn(0f, 1f) * duration) },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            x = (x + dragAmount).coerceIn(0f, size.width.toFloat())
                            onPreview((x / size.width) * duration)
                        },
                    )
                },
        ) {
            WaveformBar(
                peaks = waveform ?: PLACEHOLDER_PEAKS,
                fraction = if (enabled) (position / duration).toFloat().coerceIn(0f, 1f) else 0f,
                modifier = Modifier.fillMaxSize(),
            )
        }
    } else {
        val maxValue = if (enabled) duration.toFloat() else 1f
        val sliderValue = if (enabled) position.toFloat().coerceIn(0f, maxValue) else 0f
        val sliderState = remember(maxValue) { SliderState(value = sliderValue, trackRange = 0f..maxValue) }
        sliderState.value = sliderValue
        Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.Center) {
            Slider(
                state = sliderState,
                onValueChange = { onPreview(it.toDouble()) },
                onValueChangeFinished = { onSeek(position) },
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
