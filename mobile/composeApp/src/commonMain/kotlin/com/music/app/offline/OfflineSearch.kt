package com.music.app.offline

import com.music.app.api.Album
import com.music.app.api.Artist
import com.music.app.api.Playlist
import com.music.app.api.SearchResults
import com.music.app.api.Track
import com.music.app.ui.albumArtistOf
import com.music.app.ui.artistKey
import com.music.app.ui.splitArtists

fun searchDownloads(query: String, tracks: List<Track>, playlists: List<Playlist>): SearchResults {
    val q = query.trim()
    if (q.isEmpty()) return SearchResults()
    fun String.hit() = contains(q, ignoreCase = true)

    val found = tracks
        .filter { it.title.hit() || it.artist.hit() || it.album.hit() || it.genre.hit() }
        .sortedWith(compareByDescending<Track> { it.plays }.thenByDescending { it.createdAt })

    val albums = tracks
        .groupBy { it.album.ifBlank { "Unknown Album" } to albumArtistOf(it) }
        .filter { (key, list) -> key.first.hit() || key.second.hit() || list.any { it.artist.hit() } }
        .map { (key, list) ->
            val cover = list.filter { it.hasCover }.minByOrNull { it.createdAt }
            Album(
                name = key.first,
                artist = key.second,
                trackCount = list.size,
                totalDuration = list.sumOf { it.duration },
                hasCover = cover != null,
                coverTrackId = cover?.id ?: "",
            )
        }
        .sortedBy { it.name.lowercase() }
        .take(SECTION_LIMIT)

    val wanted = artistKey(q)
    val artists = tracks
        .flatMap { track -> splitArtists(track.artist).ifEmpty { listOf("Unknown Artist") }.map { it to track } }
        .filter { (name, _) -> wanted in artistKey(name) }
        .groupBy { (name, _) -> artistKey(name) }
        .values
        .map { credits ->
            Artist(
                name = credits.groupingBy { it.first }.eachCount().maxBy { it.value }.key,
                trackCount = credits.size,
                totalDuration = credits.sumOf { it.second.duration },
            )
        }
        .sortedBy { it.name.lowercase() }
        .take(SECTION_LIMIT)

    return SearchResults(
        tracks = found,
        tracksTotal = found.size,
        albums = albums,
        artists = artists,
        playlists = playlists.filter { it.name.hit() }.take(SECTION_LIMIT),
    )
}

private const val SECTION_LIMIT = 25
