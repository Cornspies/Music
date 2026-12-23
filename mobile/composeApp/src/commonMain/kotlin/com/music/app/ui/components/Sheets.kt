package com.music.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.music.app.LocalAppModel
import com.music.app.api.Playlist
import com.music.app.api.Track
import com.music.app.state.QueueItem
import com.music.app.ui.theme.Emerald
import com.music.app.ui.theme.Zinc100
import com.music.app.ui.theme.Zinc400
import com.music.app.ui.theme.Zinc800
import kotlinx.coroutines.launch

// The bottom sheets. One is open at a time, for the whole app: set it as
// AppModel.sheet from anywhere, SheetHost shows it.
sealed interface Sheet {
    // What can be done with a song. [context] is the list it was opened in,
    // to select more songs there, [remove] takes it out of that list, and
    // [queued] is its place if that is the queue.
    class Song(
        val track: Track,
        val context: List<Track> = emptyList(),
        val remove: ((String) -> Unit)? = null,
        val queued: QueueItem? = null,
    ) : Sheet

    // The same for songs that belong together: an album, an artist, a mix.
    class Songs(
        val title: String,
        val subtitle: String,
        val tracks: List<Track>,
        val playContext: String?,
        val art: @Composable () -> Unit,
    ) : Sheet

    class OfPlaylist(val playlist: Playlist) : Sheet

    // What can be done with the selected songs, beyond the selection bar.
    data object Selection : Sheet

    class AddToPlaylist(val tracks: List<Track>, val onAdded: () -> Unit = {}) : Sheet
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SheetHost() {
    val model = LocalAppModel.current
    val sheet = model.sheet
    if (sheet != null) {
        val state = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
        val scope = rememberCoroutineScope()
        val close: () -> Unit = {
            scope.launch {
                state.hide()
                // Another one can have taken its place by now.
                if (model.sheet === sheet) model.sheet = null else state.show()
            }
        }
        ModalBottomSheet(
            onDismissRequest = { model.sheet = null },
            sheetState = state,
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            when (sheet) {
                is Sheet.Song -> SongSheet(sheet, close)
                is Sheet.Songs -> SongsSheet(sheet, close)
                is Sheet.OfPlaylist -> PlaylistSheet(sheet.playlist, close)
                is Sheet.AddToPlaylist -> AddToPlaylistSheet(sheet, close)
                Sheet.Selection -> SelectionSheet(close)
            }
        }
    }
    PromptHost()
}

// The frame of a sheet of actions: what they are for, the most used ones as
// large buttons next to each other, and the rest below.
@Composable
internal fun ActionSheet(
    title: String,
    subtitle: String,
    art: @Composable () -> Unit,
    detail: String? = null,
    tiles: @Composable RowScope.() -> Unit,
    rows: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            art()
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Zinc400,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!detail.isNullOrBlank()) {
                    Text(
                        detail,
                        style = MaterialTheme.typography.labelSmall,
                        color = Zinc400,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
        Row(
            // As tall as the tallest label needs.
            Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            content = tiles,
        )
        HorizontalDivider(Modifier.padding(top = 16.dp, bottom = 4.dp))
        rows()
    }
}

@Composable
internal fun RowScope.SheetTile(icon: ImageVector, label: String, tint: Color = Emerald, onClick: () -> Unit) {
    Column(
        Modifier
            .weight(1f)
            .fillMaxHeight()
            .clip(RoundedCornerShape(16.dp))
            .background(Zinc800)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
        Spacer(Modifier.height(6.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = Zinc100,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun SheetRow(
    icon: ImageVector,
    label: String,
    tint: Color = Zinc400,
    labelColor: Color = Zinc100,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(18.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = labelColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
