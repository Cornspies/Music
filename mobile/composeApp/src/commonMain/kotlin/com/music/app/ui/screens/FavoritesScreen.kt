package com.music.app.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.music.app.LocalAppModel
import com.music.app.api.Track
import com.music.app.offline.DownloadState
import com.music.app.ui.components.EmptyState
import com.music.app.ui.components.ErrorState
import com.music.app.ui.components.LoadingBox
import com.music.app.ui.components.PlayButtons
import com.music.app.ui.components.RefreshableContent
import com.music.app.ui.components.TrackRow
import com.music.app.ui.components.rememberTabListState
import com.music.app.ui.formatTotalDuration
import com.music.app.ui.songCount
import com.music.app.ui.theme.Emerald
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

@Composable
fun FavoritesScreen() {
    val model = LocalAppModel.current

    LaunchedEffect(model.favorites) {
        if (model.favorites == null) model.loadFavorites()
    }
    // Only while the screen is visible: the playback service keeps the
    // process alive in the background, and a poll there wakes the radio
    // every 30 seconds for nothing.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(30_000.milliseconds)
                if (model.user != null) model.loadFavorites()
            }
        }
    }

    val list = rememberTabListState()
    val favorites = model.favorites

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Favorites", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Text(
                    songCount(favorites?.size ?: 0) +
                        if (favorites.isNullOrEmpty()) "" else " · ${formatTotalDuration(favorites.sumOf { it.duration })}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!favorites.isNullOrEmpty()) FavoritesDownloadButton(favorites)
        }
        model.favoritesDownloadError?.let { message ->
            Text(
                message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }

        when {
            model.favoritesLoading && favorites == null -> LoadingBox()
            model.favoritesError != null && favorites == null ->
                ErrorState(model.favoritesError ?: "", onRetry = { model.loadFavorites() })
            favorites.isNullOrEmpty() -> EmptyState(Icons.Filled.Favorite, "No favorites yet")
            else -> {
                PlayButtons(favorites, "favorites", Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
                RefreshableContent(
                    isRefreshing = model.favoritesLoading,
                    onRefresh = { model.loadFavorites() },
                ) {
                    LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(bottom = 24.dp)) {
                        items(favorites, key = { it.id }) { track ->
                            TrackRow(track, favorites, playContext = "favorites")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FavoritesDownloadButton(favorites: List<Track>) {
    val model = LocalAppModel.current
    val progress = model.favoritesDownload
    val allDownloaded = favorites.all { model.downloads.stateOf(it.id) == DownloadState.DONE }
    var confirmRemove by remember { mutableStateOf(false) }

    TextButton(
        enabled = progress != null || allDownloaded || !model.offlineMode,
        onClick = {
            when {
                progress != null -> model.stopFavoritesDownload()
                allDownloaded -> confirmRemove = true
                else -> model.downloadAllFavorites()
            }
        },
    ) {
        when {
            progress != null -> {
                val (done, total) = progress
                CircularProgressIndicator(
                    progress = { if (total > 0) done.toFloat() / total else 0f },
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = Emerald,
                )
                Spacer(Modifier.width(8.dp))
                Text("$done/$total")
                Spacer(Modifier.width(4.dp))
                Icon(Icons.Filled.Close, contentDescription = "Stop downloading", modifier = Modifier.size(18.dp))
            }
            allDownloaded -> {
                Icon(Icons.Filled.DownloadDone, contentDescription = null, tint = Emerald, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Downloaded")
            }
            else -> {
                Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Download all")
            }
        }
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Downloaded favorites") },
            text = { Text("Tracks that are also in a downloaded playlist stay on this device.") },
            confirmButton = {
                TextButton(onClick = {
                    model.removeFavoriteDownloads()
                    confirmRemove = false
                }) { Text("Remove downloads", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = false }) { Text("Cancel") }
            },
        )
    }
}
