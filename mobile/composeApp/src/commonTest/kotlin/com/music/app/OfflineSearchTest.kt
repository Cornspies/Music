package com.music.app

import com.music.app.api.Playlist
import com.music.app.api.Track
import com.music.app.offline.searchDownloads
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OfflineSearchTest {

    private val tracks = listOf(
        Track(id = "1", title = "Around the World", artist = "Daft Punk", album = "Homework", duration = 429.0, hasCover = true, plays = 3, createdAt = "2026-01-02"),
        Track(id = "2", title = "One More Time", artist = "Daft Punk", album = "Discovery", duration = 320.0, plays = 9, createdAt = "2026-01-01"),
        Track(id = "3", title = "Get Lucky", artist = "Daft Punk feat. Pharrell Williams", album = "Random Access Memories", genre = "Disco", duration = 369.0, plays = 9, createdAt = "2026-01-05"),
        Track(id = "4", title = "Midnight City", artist = "M83", album = "Hurry Up, We're Dreaming", genre = "Synthpop", duration = 244.0),
    )

    private fun trackIds(query: String) = searchDownloads(query, tracks, emptyList()).tracks.map { it.id }

    @Test
    fun matchesTitleArtistAlbumAndGenreIgnoringCase() {
        assertEquals(listOf("4"), trackIds("midnight"))
        assertEquals(listOf("4"), trackIds("m83"))
        assertEquals(listOf("4"), trackIds("HURRY UP"))
        assertEquals(listOf("4"), trackIds(" synthpop "))
        assertEquals(emptyList(), trackIds("nothing like this"))
    }

    @Test
    fun mostPlayedComeFirstThenNewest() {
        assertEquals(listOf("3", "2", "1"), trackIds("daft"))
        assertEquals(listOf("3", "2"), trackIds("disco"))
        assertEquals(3, searchDownloads("daft", tracks, emptyList()).tracksTotal)
    }

    @Test
    fun albumsAndArtistsAreBuiltFromTheDownloads() {
        val daft = searchDownloads("daft punk", tracks, emptyList())
        assertEquals(listOf("Discovery", "Homework", "Random Access Memories"), daft.albums.map { it.name })
        val homework = daft.albums.first { it.name == "Homework" }
        assertEquals("1", homework.coverTrackId)
        assertTrue(daft.albums.first { it.name == "Discovery" }.let { !it.hasCover && it.coverTrackId.isEmpty() })
        assertEquals(listOf("Daft Punk"), daft.artists.map { it.name })
        assertEquals(3, daft.artists.single().trackCount)
        assertEquals(1118.0, daft.artists.single().totalDuration)

        val pharrell = searchDownloads("pharrell", tracks, emptyList())
        assertEquals(listOf("Pharrell Williams"), pharrell.artists.map { it.name })
        assertEquals(listOf("Random Access Memories"), pharrell.albums.map { it.name })
    }

    @Test
    fun playlistsMatchByName() {
        val playlists = listOf(Playlist(id = "p1", name = "Road trip"), Playlist(id = "p2", name = "Focus"))
        assertEquals(listOf("p1"), searchDownloads("TRIP", tracks, playlists).playlists.map { it.id })
    }

    @Test
    fun aBlankQueryFindsNothing() {
        val results = searchDownloads("   ", tracks, listOf(Playlist(id = "p1", name = "Road trip")))
        assertTrue(results.tracks.isEmpty() && results.albums.isEmpty() && results.artists.isEmpty() && results.playlists.isEmpty())
    }
}
