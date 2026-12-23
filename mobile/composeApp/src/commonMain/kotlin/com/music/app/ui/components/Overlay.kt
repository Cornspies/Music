package com.music.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// The frame of a screen that lies over the app. It closes when it is pulled
// down by a part that has the drag modifier [content] gets.
@Composable
fun Overlay(onClose: () -> Unit, onSwipeUp: () -> Unit = {}, content: @Composable ColumnScope.(drag: Modifier) -> Unit) {
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(0f) }
    var height by remember { mutableIntStateOf(0) }
    val closeAfter = with(LocalDensity.current) { 140.dp.toPx() }
    val upAfter = with(LocalDensity.current) { 64.dp.toPx() }

    val drag = Modifier.pointerInput(Unit) {
        var pulled = 0f
        detectVerticalDragGestures(
            onDragStart = { pulled = 0f },
            onDragEnd = {
                if (offset.value > closeAfter) {
                    scope.launch {
                        offset.animateTo(height.toFloat(), tween(180))
                        onClose()
                    }
                } else {
                    if (pulled < -upAfter) onSwipeUp()
                    scope.launch { offset.animateTo(0f, spring(stiffness = Spring.StiffnessMedium)) }
                }
            },
            onDragCancel = { scope.launch { offset.animateTo(0f) } },
            onVerticalDrag = { change, dy ->
                change.consume()
                pulled += dy
                scope.launch { offset.snapTo((offset.value + dy).coerceAtLeast(0f)) }
            },
        )
    }

    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
        Column(
            Modifier
                .fillMaxSize()
                .onSizeChanged { height = it.height }
                .offset { IntOffset(0, offset.value.roundToInt()) }
                .background(MaterialTheme.colorScheme.background)
                // Keeps touches from what lies below.
                .pointerInput(Unit) {}
                .systemBarsPadding(),
        ) { content(drag) }
    }
}
