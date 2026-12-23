package com.music.app.ui.components

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import com.music.app.LocalAppModel
import com.music.app.api.Playlist
import com.music.app.api.Track
import com.music.app.ui.theme.Zinc400

// Questions that a sheet or a button leads to. Set one as AppModel.prompt:
// they outlive the sheet or the row they come from.
sealed interface Prompt {
    class DeleteTrack(val track: Track) : Prompt
    class CheckDetails(val track: Track) : Prompt
    class DownloadVersion(val track: Track) : Prompt
    class DeletePlaylist(val playlist: Playlist) : Prompt
    class RemoveDownload(val playlist: Playlist) : Prompt

    // A name for a new playlist, which starts with these songs.
    class NewPlaylist(val tracks: List<Track> = emptyList(), val onCreated: () -> Unit = {}) : Prompt
}

@Composable
internal fun PromptHost() {
    val model = LocalAppModel.current
    val done = { model.prompt = null }
    when (val prompt = model.prompt) {
        null -> Unit
        is Prompt.DeleteTrack -> DeleteTrackDialog(
            track = prompt.track,
            onDismiss = done,
            onConfirm = { keep ->
                done()
                model.attempt {
                    model.deleteTrack(prompt.track, keep)
                    model.notify("Deleted “${prompt.track.title}”")
                }
            },
        )
        is Prompt.CheckDetails -> MetadataReviewDialog(tracks = listOf(prompt.track), onDismiss = done)
        is Prompt.DownloadVersion -> DownloadVersionDialog(prompt.track, done)
        is Prompt.DeletePlaylist -> ConfirmDialog(
            title = "Delete “${prompt.playlist.name}”?",
            text = "The songs in it stay in the library.",
            confirm = "Delete",
            onDismiss = done,
        ) { model.deletePlaylist(prompt.playlist.id) }
        is Prompt.RemoveDownload -> ConfirmDialog(
            title = "Remove the download?",
            text = "“${prompt.playlist.name}” stays, but its songs are deleted from this phone.",
            confirm = "Remove",
            onDismiss = done,
        ) { model.downloads.removePlaylist(prompt.playlist.id) }
        is Prompt.NewPlaylist -> NewPlaylistDialog(prompt, done)
    }
}

@Composable
fun ConfirmDialog(title: String, text: String?, confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = text?.let { { Text(it) } },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                onConfirm()
            }) { Text(confirm, color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun NewPlaylistDialog(prompt: Prompt.NewPlaylist, onDismiss: () -> Unit) {
    val model = LocalAppModel.current
    var name by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New playlist") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(80) },
                label = { Text("Name") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.focusRequester(focus),
            )
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank(),
                onClick = {
                    onDismiss()
                    model.attempt {
                        val created = model.createPlaylist(name)
                        if (prompt.tracks.isEmpty()) {
                            model.notify("Created “${created.name}”")
                        } else {
                            val result = model.addTracksToPlaylist(created.id, prompt.tracks)
                            model.notify(playlistAddMessage(result, prompt.tracks.size, created.name))
                        }
                        prompt.onCreated()
                    }
                },
            ) { Text("Create") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun DownloadVersionDialog(track: Track, onDismiss: () -> Unit) {
    val model = LocalAppModel.current

    fun choose(compatible: Boolean) {
        onDismiss()
        model.downloadSong(track, compatible)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Download which version?") },
        text = { Text(track.title, color = Zinc400, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        confirmButton = {
            TextButton(onClick = { choose(false) }) { Text("Original (${shortFormat(track.mimeType)})") }
        },
        dismissButton = {
            TextButton(onClick = { choose(true) }) { Text("Plays on any platform (${shortFormat(track.compatibleMimeType)})") }
        },
    )
}

private fun shortFormat(mime: String): String = when (mime.substringBefore(';').trim().lowercase()) {
    "audio/mpeg", "audio/mp3" -> "MP3"
    "audio/mp4", "audio/m4a", "audio/x-m4a" -> "AAC"
    "audio/flac", "audio/x-flac" -> "FLAC"
    "audio/ogg", "application/ogg" -> "OGG"
    "audio/opus" -> "Opus"
    "audio/webm" -> "WebM"
    "audio/x-ms-wma" -> "WMA"
    "audio/wav", "audio/x-wav", "audio/wave" -> "WAV"
    "audio/aiff", "audio/x-aiff" -> "AIFF"
    else -> mime.substringAfter('/').uppercase()
}
