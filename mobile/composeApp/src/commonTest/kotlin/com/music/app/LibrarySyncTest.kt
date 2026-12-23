package com.music.app

import com.music.app.api.Track
import com.music.app.api.TrackChanges
import com.music.app.state.changesSince
import com.music.app.state.withChanges
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class LibrarySyncTest {

    private fun track(id: String, day: Int, title: String = id, favorite: Boolean = false) =
        Track(id = id, title = title, createdAt = "2026-01-${day.toString().padStart(2, '0')}T10:00:00Z", isFavorite = favorite)

    private val library = listOf(track("d", 9), track("c", 7), track("b", 5), track("a", 3))

    @Test
    fun nothingNewKeepsTheList() {
        // The overlap reports changes again that the list already has.
        assertSame(library, withChanges(library, TrackChanges(tracks = listOf(library[1]), deleted = listOf("gone before")), "created"))
    }

    @Test
    fun changedAddedAndDeletedSongs() {
        val changes = TrackChanges(
            tracks = listOf(track("b", 5, title = "New name"), track("x", 6), track("y", 10), track("z", 1)),
            deleted = listOf("c"),
        )
        val merged = withChanges(library, changes, "created").orEmpty()
        assertEquals(listOf("y", "d", "x", "b", "a", "z"), merged.map { it.id })
        assertEquals("New name", merged.first { it.id == "b" }.title)
    }

    @Test
    fun sortedByNameOnlyWhatStaysInPlaceIsMerged() {
        val favorite = TrackChanges(tracks = listOf(track("b", 5, favorite = true)), deleted = listOf("a"))
        assertEquals(listOf("d", "c", "b"), withChanges(library, favorite, "title")?.map { it.id })
        assertNull(withChanges(library, TrackChanges(tracks = listOf(track("b", 5, title = "Z"))), "title"))
        assertNull(withChanges(library, TrackChanges(tracks = listOf(track("n", 8))), "artist"))
    }

    @Test
    fun playCountsDecideOtherOrders() {
        assertNull(withChanges(library, TrackChanges(tracks = listOf(track("b", 5, favorite = true))), "plays"))
        assertSame(library, withChanges(library, TrackChanges(), "recent"))
    }

    @Test
    fun asksFromAMinuteBefore() {
        assertEquals("2026-03-01T09:59:30Z", changesSince("2026-03-01T10:00:30Z"))
        assertEquals("2026-03-01T09:59:30Z", changesSince("2026-03-01T10:00:30.123456Z"))
        assertNull(changesSince(""))
    }
}
