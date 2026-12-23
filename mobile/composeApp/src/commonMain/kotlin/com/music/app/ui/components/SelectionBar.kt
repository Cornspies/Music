package com.music.app.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.music.app.LocalAppModel
import com.music.app.ui.theme.Emerald

@Composable
fun SelectionBar() {
    val model = LocalAppModel.current
    val count = model.selectedIds.size

    BackHandler(enabled = count > 0 && model.backStack.last().overlay.not()) { model.clearSelection() }
    if (count == 0) return

    val total = model.selectionContext.distinctBy { it.id }.size
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, tonalElevation = 3.dp) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { model.clearSelection() }) {
                Icon(Icons.Filled.Close, contentDescription = "Clear selection")
            }
            Text(
                "$count selected",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = Emerald,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            if (count < total) {
                IconButton(onClick = { model.selectAll() }) {
                    Icon(Icons.Filled.DoneAll, contentDescription = "Select all $total")
                }
            }
            if (model.canQueue) {
                IconButton(onClick = {
                    model.addToQueue(model.selectedTracks())
                    model.clearSelection()
                }) {
                    Icon(Icons.AutoMirrored.Filled.PlaylistPlay, contentDescription = "Add to queue")
                }
            }
            IconButton(onClick = {
                model.sheet = Sheet.AddToPlaylist(model.selectedTracks(), onAdded = model::clearSelection)
            }) {
                Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = "Add to playlist")
            }
            IconButton(onClick = { model.sheet = Sheet.Selection }) {
                Icon(Icons.Filled.MoreVert, contentDescription = "More options for the selected songs")
            }
        }
    }
}
