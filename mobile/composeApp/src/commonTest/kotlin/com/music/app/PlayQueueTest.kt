package com.music.app

import com.music.app.api.Track
import com.music.app.state.PlayQueue
import com.music.app.state.ShuffleMode
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PlayQueueTest {

    private fun songs(vararg ids: String) = ids.map { Track(id = it, title = it) }

    private fun songs(count: Int) = List(count) { Track(id = "s$it", title = "s$it") }

    private val PlayQueue.now get() = current?.track?.id
    private val PlayQueue.ahead get() = upcoming.map { it.track.id }

    private fun PlayQueue.keyOf(id: String) = upcoming.first { it.track.id == id }.key

    private fun queue(mode: ShuffleMode = ShuffleMode.OFF, seed: Int = 1) =
        PlayQueue(Random(seed)).apply { setShuffleMode(mode) }

    @Test
    fun playsTheListInOrderAndStopsAtItsEnd() {
        val q = queue()
        q.start(songs("a", "b", "c"), 1)
        assertEquals("b", q.now)
        assertTrue(q.next(wrap = false))
        assertEquals("c", q.now)
        assertFalse(q.next(wrap = false))
        assertEquals("c", q.now)
        assertTrue(q.next(wrap = true))
        assertEquals("a", q.now)
        assertTrue(q.previous())
        assertEquals("c", q.now)
    }

    @Test
    fun goingBackFromTheFirstSongKeepsAddedOnes() {
        val q = queue()
        q.start(songs("a", "b", "c"), 0)
        q.add(songs("x"), next = false)
        assertTrue(q.previous())
        assertEquals("c", q.now)
        assertEquals(listOf("x"), q.ahead)
    }

    @Test
    fun addedSongsPlayBeforeTheRestOfTheList() {
        val q = queue()
        q.start(songs("a", "b", "c"), 0)
        q.add(songs("x"), next = false)
        q.add(songs("y", "z"), next = false)
        q.add(songs("first"), next = true)
        assertEquals(listOf("first", "x", "y", "z", "b", "c"), q.ahead)
        repeat(3) { q.next(wrap = false) }
        assertEquals("y", q.now)
        // The one added last comes after the one that still waits.
        q.add(songs("w"), next = false)
        assertEquals(listOf("z", "w", "b", "c"), q.ahead)
        repeat(3) { q.next(wrap = false) }
        // All had their turn, so the next one comes right after the current song.
        q.add(songs("v"), next = false)
        assertEquals(listOf("v", "c"), q.ahead)
    }

    @Test
    fun addedSongsStayWhenAnotherListStarts() {
        for (mode in ShuffleMode.entries) {
            val q = queue(mode)
            q.start(songs("a", "b"), 0)
            q.add(songs("x", "y"), next = false)
            q.start(songs("k", "l", "m"), 1)
            assertEquals("l", q.now)
            assertEquals(listOf("x", "y"), q.ahead.take(2), "$mode")
            // Playing an added song by itself is its turn.
            q.start(songs("x"), 0)
            assertEquals("x", q.now)
            assertEquals(listOf("y"), q.ahead, "$mode")
            // What played already doesn't come along.
            q.next(wrap = false)
            q.start(songs("n", "o"), 0)
            assertEquals(listOf("o"), q.ahead, "$mode")
        }
    }

    @Test
    fun shufflePlaysWhatTheQueueShows() {
        for (mode in listOf(ShuffleMode.RANDOM, ShuffleMode.NO_REPEAT)) {
            val q = queue(mode)
            q.start(songs(40), 7)
            q.add(songs("x", "y"), next = false)
            assertEquals(listOf("x", "y"), q.ahead.take(2))
            repeat(200) {
                val next = q.upcoming.firstOrNull()
                q.next(wrap = true)
                if (next != null) assertEquals(next.key, q.current?.key)
            }
        }
    }

    @Test
    fun withoutRepeatsEverySongPlaysOnce() {
        val q = queue(ShuffleMode.NO_REPEAT)
        q.start(songs(30), 3)
        assertEquals(29, q.upcoming.size)
        val heard = mutableListOf(q.now)
        while (q.next(wrap = false)) heard += q.now
        assertEquals(30, heard.size)
        assertEquals(30, heard.toSet().size)
        // Another round, and not with the song that just played first.
        val last = q.now
        assertTrue(q.next(wrap = true))
        assertNotEquals(last, q.now)
        assertEquals(28, q.upcoming.size)
    }

    @Test
    fun plainShuffleNeverEndsAndDoesNotSettleIntoOneOrder() {
        val q = queue(ShuffleMode.RANDOM)
        q.start(songs(6), 0)
        val heard = List(600) {
            assertTrue(q.next(wrap = false))
            q.now
        }
        assertEquals(6, heard.toSet().size)
        assertTrue(heard.zipWithNext().none { (a, b) -> a == b })
        assertTrue(heard.windowed(12, 12).toSet().size > 20)
    }

    @Test
    fun plainShuffleIsFair() {
        val q = queue(ShuffleMode.RANDOM)
        q.start(songs(20), 0)
        val plays = List(20_000) {
            q.next(wrap = false)
            q.now
        }.groupingBy { it }.eachCount()
        assertEquals(20, plays.size)
        assertTrue(plays.values.all { it in 850..1150 }, "$plays")
    }

    @Test
    fun shuffleGoesBackTheWayItCame() {
        for (mode in listOf(ShuffleMode.RANDOM, ShuffleMode.NO_REPEAT)) {
            val q = queue(mode)
            q.start(songs(20), 0)
            val heard = mutableListOf(q.now)
            repeat(5) {
                q.next(wrap = false)
                heard += q.now
            }
            for (id in heard.dropLast(1).asReversed()) {
                assertTrue(q.previous())
                assertEquals(id, q.now)
            }
            assertFalse(q.previous())
            for (id in heard.drop(1)) {
                q.next(wrap = false)
                assertEquals(id, q.now)
            }
        }
    }

    @Test
    fun jumpingPassesOverTheListButNotOverAddedSongs() {
        for (mode in ShuffleMode.entries) {
            val q = queue(mode)
            q.start(songs(20), 0)
            q.add(songs("x", "y"), next = false)
            val target = q.upcoming[5]
            val after = q.ahead.drop(6)
            assertTrue(q.jump(target.key))
            assertEquals(target.key, q.current?.key)
            assertEquals(listOf("x", "y") + after, q.ahead.take(2 + after.size), "$mode")
            // Jumping to an added song passes over the ones before it.
            assertTrue(q.jump(q.keyOf("y")))
            assertEquals("y", q.now)
            assertFalse("x" in q.ahead)
        }
    }

    @Test
    fun switchingShuffleOffKeepsAddedSongsNext() {
        val q = queue(ShuffleMode.NO_REPEAT)
        q.start(songs(30), 0)
        q.add(songs("x", "y"), next = false)
        q.next(wrap = false)
        q.jump(q.upcoming.last().key)
        q.add(songs("z"), next = false)
        assertEquals(listOf("y", "z"), q.ahead.take(2))
        val now = q.now
        val at = songs(30).indexOfFirst { it.id == now }
        q.setShuffleMode(ShuffleMode.OFF)
        assertEquals(now, q.now)
        assertEquals(listOf("y", "z"), q.ahead.take(2))
        // After them the list goes on in its own order.
        assertEquals(songs(30).drop(at + 1).map { it.id }, q.ahead.drop(2).filter { it != "x" })
    }

    @Test
    fun movingAndRemoving() {
        for (mode in ShuffleMode.entries) {
            val q = queue(mode)
            q.start(songs(20), 0)
            val before = q.upcoming
            q.move(before[4].key, 0)
            assertEquals(before[4].key, q.upcoming.first().key, "$mode")
            assertEquals(before.take(4).map { it.key }, q.upcoming.drop(1).take(4).map { it.key })
            val gone = q.upcoming[1]
            q.remove(setOf(gone.key))
            assertTrue(q.upcoming.none { it.key == gone.key })
            assertTrue(q.items.none { it.key == gone.key })
            // The current song can't be removed.
            q.remove(setOf(q.current!!.key))
            assertEquals("s0", q.now)
            q.removeUpcoming()
            assertEquals("s0", q.now)
            assertEquals(emptyList(), q.ahead)
            assertFalse(q.next(wrap = false))
        }
    }

    @Test
    fun aSongMovedAmongAddedOnesCountsAsAdded() {
        val q = queue()
        q.start(songs("a", "b", "c", "d"), 0)
        q.add(songs("x", "y"), next = false)
        q.move(q.keyOf("d"), 1)
        q.move(q.keyOf("y"), 4)
        assertEquals(listOf("x", "d", "b", "c", "y"), q.ahead)
        q.start(songs("k", "l"), 0)
        assertEquals(listOf("x", "d", "l"), q.ahead)
    }

    @Test
    fun undoBringsBackWhatWasTakenOut() {
        for (mode in ShuffleMode.entries) {
            val q = queue(mode)
            q.start(songs(20), 2)
            q.add(songs("x"), next = false)
            val before = q.ahead
            val undoClear = q.undoPoint()
            q.removeUpcoming()
            assertTrue(undoClear())
            assertEquals(before, q.ahead, "$mode")
            // Songs that played in the meantime don't come again.
            val undoRemove = q.undoPoint()
            q.remove(setOf(q.upcoming[3].key))
            q.next(wrap = false)
            assertTrue(undoRemove())
            assertEquals(before.drop(1), q.ahead.take(before.size - 1), "$mode")
            // Another list has started: too late.
            val late = q.undoPoint()
            q.start(songs("k", "l"), 0)
            assertFalse(late())
            assertEquals("k", q.now)
        }
    }

    @Test
    fun theSameSongTwice() {
        for (mode in ShuffleMode.entries) {
            val q = queue(mode)
            q.start(songs("a", "b"), 0)
            q.add(songs("a"), next = true)
            assertEquals("a", q.ahead.first())
            q.next(wrap = false)
            assertEquals("a", q.now)
            assertEquals(1, q.index)
            q.next(wrap = true)
            assertNotEquals(1, q.index, "$mode")
        }
    }

    @Test
    fun shuffleTakesASongThatWasAlsoAddedOnce() {
        for (mode in listOf(ShuffleMode.RANDOM, ShuffleMode.NO_REPEAT)) {
            repeat(50) { seed ->
                val q = queue(mode, seed)
                q.start(songs(8), 6)
                q.add(songs("s1", "s2"), next = false)
                assertEquals(listOf("s1", "s2"), q.ahead.take(2))
                assertEquals(q.ahead.toSet().size, q.ahead.size, "$mode, seed $seed: ${q.ahead}")
                // Also once they have played and are part of the list.
                repeat(3) { q.next(wrap = true) }
                q.setShuffleMode(ShuffleMode.OFF)
                q.setShuffleMode(mode)
                assertEquals(q.ahead.toSet().size, q.ahead.size, "$mode, seed $seed: ${q.ahead}")
                assertFalse(q.now in q.ahead)
                var last = q.now
                repeat(40) {
                    q.next(wrap = true)
                    assertNotEquals(last, q.now, "$mode, seed $seed")
                    last = q.now
                }
            }
        }
    }

    @Test
    fun aSessionsQueueIsTheServers() {
        val q = queue(ShuffleMode.NO_REPEAT)
        q.start(songs("a", "b"), 0)
        q.add(songs("x"), next = false)
        val list = songs("k", "l", "m")
        q.follow(list, 1)
        assertEquals("l", q.now)
        val key = q.current?.key
        q.follow(list, 1)
        assertEquals(key, q.current?.key)
        q.unfollow()
        assertEquals("l", q.now)
        assertEquals(setOf("k", "m"), q.ahead.toSet())
        q.start(songs("n", "o"), 0)
        assertEquals(listOf("o"), q.ahead)
    }

    @Test
    fun handsOverTheWholeListToASession() {
        for (mode in ShuffleMode.entries) {
            val q = queue(mode)
            q.start(songs(200), 0)
            q.add(songs("x"), next = false)
            val shown = q.ahead
            val given = q.handOver().map { it.id }
            assertEquals(200, given.size)
            assertEquals(200, given.toSet().size)
            assertEquals(shown, given.take(shown.size))
        }
    }

    // Whatever is done to the queue, it holds together, and what it shows
    // first is what plays next.
    @Test
    fun holdsTogetherUnderAnyUse() {
        repeat(60) { seed ->
            val random = Random(seed)
            val q = PlayQueue(Random(seed + 1000))
            q.start(songs(random.nextInt(1, 30)), 0)
            var name = 0
            repeat(400) { step ->
                val ahead = q.upcoming
                val some = ahead.randomOrNull(random)
                val what = random.nextInt(12)
                when (what) {
                    0, 1, 2 -> {
                        val moved = q.next(wrap = random.nextBoolean())
                        if (moved && ahead.isNotEmpty()) assertEquals(ahead.first().key, q.current?.key)
                    }
                    3 -> q.previous()
                    4 -> some?.let {
                        q.jump(it.key)
                        assertEquals(it.key, q.current?.key)
                    }
                    5 -> q.add(songs("n${name++}"), next = true)
                    6 -> q.add(songs("n${name++}", "n${name++}"), next = false)
                    7 -> some?.let { q.remove(setOf(it.key)) }
                    8 -> some?.let { q.move(it.key, random.nextInt(ahead.size)) }
                    9 -> q.setShuffleMode(ShuffleMode.entries.random(random))
                    10 -> if (random.nextInt(8) == 0) q.start(songs(random.nextInt(1, 30)), 0)
                    11 -> {
                        val undo = q.undoPoint()
                        if (random.nextBoolean()) q.removeUpcoming() else some?.let { q.remove(setOf(it.key)) }
                        if (random.nextBoolean()) assertTrue(undo())
                    }
                }
                val at = "seed $seed, step $step, action $what, ${q.shuffle}"
                val keys = q.upcoming.map { it.key }
                val listed = q.items.map { it.key }
                assertEquals(keys.toSet().size, keys.size, "a place is shown twice: $at")
                assertEquals(listed.toSet().size, listed.size, "a place is listed twice: $at")
                assertTrue(q.current != null, "nothing is current: $at")
                assertFalse(q.current!!.added, "the current song still waits: $at")
                assertFalse(q.current!!.key in keys, "the current song comes again: $at")
                assertTrue(listed.containsAll(keys), "a song is shown that isn't in the list: $at")
                if (q.shuffle == ShuffleMode.OFF) assertEquals(listed.drop(q.index + 1), keys, at)
                if (q.shuffle == ShuffleMode.RANDOM && listed.size > 1) assertTrue(keys.isNotEmpty(), at)
                // Songs added by hand aren't lost to the order of the list.
                assertEquals(q.items.filter { it.added }.map { it.key }.toSet(), q.upcoming.filter { it.added }.map { it.key }.toSet(), at)
            }
        }
    }
}
