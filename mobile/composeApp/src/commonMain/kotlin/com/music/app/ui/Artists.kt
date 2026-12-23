package com.music.app.ui

import com.music.app.api.Track
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private val artistSplit = Regex("""(?i)\s*(?:,|;|&|\s(?:feat\.?|ft\.?|featuring)\s)\s*""")
private val nonWord = Regex("""[^\p{L}\p{N}]+""")

fun artistKey(name: String): String = name.lowercase().replace(nonWord, " ").trim()

fun splitArtists(credit: String): List<String> {
    val clean = credit
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .trim()
    if (clean.isEmpty()) return emptyList()
    val seen = mutableSetOf<String>()
    val out = clean.split(artistSplit)
        .map { it.trim() }
        .filter { part -> artistKey(part).let { it.isNotEmpty() && seen.add(it) } }
    return out.ifEmpty { listOf(clean) }
}

fun hasArtist(credit: String, name: String): Boolean {
    val want = artistKey(name)
    return want.isNotEmpty() && splitArtists(credit).any { artistKey(it) == want }
}

fun albumArtistOf(track: Track): String =
    track.albumArtist.trim().ifEmpty { track.artist.ifBlank { "Unknown Artist" } }

// The songs an artist is credited on. Many songs carry the same credit, so
// each is taken apart once.
fun tracksBy(artist: String, library: List<Track>): List<Track> {
    val known = HashMap<String, Boolean>()
    return library.filter { track -> known.getOrPut(track.artist) { hasArtist(track.artist, artist) } }
}

private val albumOrder = compareBy<Track>({ if (it.trackNo > 0) it.trackNo else Int.MAX_VALUE }, { it.title.lowercase() })

fun albumTracks(name: String, artist: String, library: List<Track>): List<Track> =
    library.filter { it.album == name && albumArtistOf(it) == artist }.sortedWith(albumOrder)

class AlbumGroup(val name: String, val artist: String, val tracks: List<Track>) {
    val cover: Track = tracks.firstOrNull { it.hasCover } ?: tracks.first()
}

class ArtistGroup(val name: String, val tracks: List<Track>) {
    val cover: Track? = tracks.filter { it.hasCover }.maxByOrNull { it.plays }
}

fun albumsIn(tracks: List<Track>): List<AlbumGroup> =
    tracks.filter { it.album.isNotBlank() && it.album != "Unknown Album" }
        .groupBy { it.album to albumArtistOf(it) }
        .map { (album, songs) -> AlbumGroup(album.first, album.second, songs.sortedWith(albumOrder)) }
        .sortedBy { it.name.lowercase() }

fun artistsIn(tracks: List<Track>): List<ArtistGroup> {
    val credits = HashMap<String, List<Pair<String, String>>>()
    val names = HashMap<String, String>()
    val songs = HashMap<String, MutableList<Track>>()
    for (track in tracks) {
        val artists = credits.getOrPut(track.artist) { splitArtists(track.artist).map { artistKey(it) to it } }
        for ((key, name) in artists) {
            if (key !in names) names[key] = name
            songs.getOrPut(key) { mutableListOf() } += track
        }
    }
    songs.remove("unknown artist")
    return songs.map { (key, list) -> ArtistGroup(names.getValue(key), list) }.sortedBy { it.name.lowercase() }
}

class LibraryGroups(val library: List<Track>) {
    val albums = albumsIn(library)
    val artists = artistsIn(library)
}

// Names for what a list was played from. Shuffle and repeat are remembered by them.
fun artistContext(name: String): String = "artist:${artistKey(name)}"

fun albumContext(name: String, artist: String): String =
    "album:" + buildJsonObject {
        put("name", name)
        put("artist", artist)
    }.toString()
