package com.music.app.state

import com.music.app.api.Track
import com.music.app.api.TrackChanges
import kotlin.time.Instant

// Changes are asked for from a minute before the last known one: a write that
// was under way then may carry an earlier time.
private const val SYNC_OVERLAP_SEC = 60

internal fun changesSince(syncedAt: String): String? =
    runCatching { Instant.parse(syncedAt) }.getOrNull()
        ?.let { Instant.fromEpochSeconds(it.epochSeconds - SYNC_OVERLAP_SEC).toString() }

// The library with these changes worked in, as loading it again would give it,
// or null where only loading it again can tell. The same list if nothing changed.
internal fun withChanges(library: List<Track>, changes: TrackChanges, sort: String): List<Track>? {
    val have = library.associateBy { it.id }
    val changed = changes.tracks.filter { have[it.id] != it }.associateBy { it.id }
    val gone = changes.deleted.filterTo(HashSet()) { it in have }
    if (changed.isEmpty() && gone.isEmpty()) return library

    val added = changed.values.filter { it.id !in have }
    val inPlace = when (sort) {
        "created" -> true
        // The server has its own way of sorting names.
        "title", "artist" -> added.isEmpty() && changed.values.none { new ->
            val old = have.getValue(new.id)
            old.title != new.title || old.artist != new.artist || old.album != new.album || old.trackNo != new.trackNo
        }
        else -> false
    }
    if (!inPlace) return null

    val out = library.mapNotNullTo(ArrayList(library.size + added.size)) { track ->
        if (track.id in gone) null else changed[track.id] ?: track
    }
    // Newest first, where a reload lists them.
    for (track in added) {
        val at = out.indexOfFirst { it.createdAt < track.createdAt }
        out.add(if (at < 0) out.size else at, track)
    }
    return out
}
