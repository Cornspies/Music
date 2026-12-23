package com.music.app.state

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.music.app.api.Track
import kotlin.random.Random

enum class ShuffleMode { OFF, RANDOM, NO_REPEAT }

private const val SHUFFLE_HISTORY_MAX = 500

// How many songs plain shuffle picks ahead.
private const val SHUFFLE_AHEAD = 50

// One place in the queue. A song can be queued twice, so a place has a key of
// its own. [added] marks a song put there by hand that hasn't had its turn:
// those play before the rest of the list, and stay when another list starts.
data class QueueItem(val key: Int, val track: Track, val added: Boolean = false)

// What plays now and what comes after it. Knows the order only: loading and
// counting songs is up to the caller.
class PlayQueue(private val random: Random = Random.Default) {

    // The list in its own order, also while shuffle plays it in another.
    var items by mutableStateOf<List<QueueItem>>(emptyList())
        private set

    var index by mutableIntStateOf(0)
        private set

    var shuffle by mutableStateOf(ShuffleMode.OFF)
        private set

    // What shuffle plays next. It is picked ahead, so that the queue can be
    // shown and changed by hand like any other.
    private var picked by mutableStateOf<List<QueueItem>>(emptyList())

    // Keys, for shuffle: the way back.
    private val back = ArrayDeque<Int>()

    private var lastKey = 0

    // The session's list, while one is followed.
    private var followed: List<Track>? = null

    val current: QueueItem? get() = items.getOrNull(index)

    // Everything after the current song, in the order it will play. Plain
    // shuffle never ends, so there it is only the next few.
    val upcoming: List<QueueItem> by derivedStateOf {
        if (shuffle == ShuffleMode.OFF) items.drop(index + 1) else picked
    }

    private val waiting: List<QueueItem> get() = upcoming.filter { it.added }

    // The current song and its neighbours, for loading things ahead.
    fun nearby(): List<Track> {
        val before = if (shuffle == ShuffleMode.OFF) {
            items.getOrNull(index - 1)
        } else {
            back.lastOrNull()?.let { key -> items.firstOrNull { it.key == key } }
        }
        return listOfNotNull(current, upcoming.firstOrNull(), before).map { it.track }.distinctBy { it.id }
    }

    // Plays a list from the song at [at]. Songs added by hand stay, and come
    // right after it.
    fun start(tracks: List<Track>, at: Int, mode: ShuffleMode = shuffle) {
        val first = tracks.getOrNull(at) ?: return
        val keep = if (followed == null) waiting.filter { it.track.id != first.id } else emptyList()
        followed = null
        val list = tracks.map(::place)
        items = list.take(at + 1) + keep + list.drop(at + 1)
        index = at
        shuffle = mode
        plan(keep)
    }

    // The queue as another device left it.
    fun restore(tracks: List<Track>, at: Int) {
        followed = null
        items = tracks.map(::place)
        index = at
        plan(emptyList())
    }

    // The queue of a listening session: the server keeps it, and says what plays.
    fun follow(tracks: List<Track>, at: Int) {
        if (tracks !== followed) {
            followed = tracks
            items = tracks.map(::place)
            plan(emptyList())
        }
        index = at
    }

    // The session is over, its list stays behind as a queue of one's own.
    fun unfollow() {
        if (followed == null) return
        followed = null
        plan(emptyList())
    }

    fun clear() {
        followed = null
        items = emptyList()
        index = 0
        plan(emptyList())
    }

    fun setShuffleMode(mode: ShuffleMode) {
        val keep = waiting
        val now = current
        items = inListOrder()
        index = items.indexOfFirst { it.key == now?.key }.coerceAtLeast(0)
        shuffle = mode
        plan(keep)
    }

    // The songs after the current one for a listening session, which has no
    // shuffle: all of the list, in an order that is settled now.
    fun handOver(): List<Track> {
        val ahead = upcoming
        if (shuffle != ShuffleMode.RANDOM) return ahead.map { it.track }
        return (ahead + songsBesides(listOfNotNull(current) + ahead).shuffled(random)).map { it.track }
    }

    // The list with the songs added by hand after the current one, where they
    // are due. Shuffle can have left them anywhere in it.
    fun inListOrder(): List<QueueItem> {
        val keep = waiting
        val now = current
        if (shuffle == ShuffleMode.OFF || now == null || keep.isEmpty()) return items
        val keys = keep.mapTo(HashSet()) { it.key }
        return items.flatMap { item ->
            when (item.key) {
                now.key -> listOf(item) + keep
                in keys -> emptyList()
                else -> listOf(item)
            }
        }
    }

    // Goes on to the next song. At the end it starts over if [wrap] says so,
    // and otherwise returns false and stays.
    fun next(wrap: Boolean): Boolean {
        if (items.isEmpty()) return false
        if (shuffle == ShuffleMode.OFF || items.size == 1) {
            if (index + 1 >= items.size && !wrap) return false
            index = (index + 1) % items.size
            played(setOf(items[index].key))
            return true
        }
        if (picked.isEmpty()) {
            if (shuffle == ShuffleMode.NO_REPEAT && !wrap) return false
            plan(emptyList(), keepHistory = true)
        }
        val next = picked.firstOrNull() ?: return false
        shuffleTo(next, picked.drop(1))
        return true
    }

    // Goes back to the song before. False if shuffle has nothing to go back to.
    fun previous(): Boolean {
        if (items.isEmpty()) return false
        if (shuffle == ShuffleMode.OFF) {
            if (index == 0) {
                // To the end of the list. What was added by hand still comes next.
                val (keep, list) = items.partition { it.added }
                items = list + keep
                index = list.size
            }
            index--
            return true
        }
        val from = current ?: return false
        while (back.isNotEmpty()) {
            val key = back.removeLast()
            val at = items.indexOfFirst { it.key == key }
            if (at < 0 || at == index) continue
            index = at
            played(setOf(key))
            picked = listOf(from) + picked.filter { it.key != from.key && it.key != key }
            return true
        }
        return false
    }

    // Plays a song from further down the queue now. Those before it are
    // passed over, except songs added by hand when it isn't one itself.
    fun jump(key: Int): Boolean {
        val ahead = upcoming
        val at = ahead.indexOfFirst { it.key == key }
        if (at < 0) return false
        val target = ahead[at]
        val skipped = ahead.take(at)
        val keep = if (target.added) emptyList() else skipped.filter { it.added }
        val rest = keep + ahead.drop(at + 1)
        val passed = (skipped - keep.toSet()).mapTo(HashSet()) { it.key }
        if (shuffle == ShuffleMode.OFF) {
            items = items.take(index + 1) + (skipped - keep.toSet()) + target + rest
            index += passed.size + 1
            played(passed + key)
        } else {
            played(passed)
            shuffleTo(target, rest)
        }
        return true
    }

    // Adds songs by hand: right after the current one, or after those that
    // were added before.
    fun add(tracks: List<Track>, next: Boolean) {
        val new = tracks.map { place(it).copy(added = true) }
        val ids = tracks.mapTo(HashSet()) { it.id }
        // Shuffle needn't come to it by itself as well.
        val ahead = if (shuffle == ShuffleMode.OFF) upcoming else upcoming.filter { it.added || it.track.id !in ids }
        val at = if (next) 0 else ahead.indexOfLast { it.added } + 1
        if (shuffle == ShuffleMode.OFF) {
            items = items.take(index + 1) + ahead.take(at) + new + ahead.drop(at)
        } else {
            items = items.take(index + 1) + new + items.drop(index + 1)
            picked = ahead.take(at) + new + ahead.drop(at)
            pickAhead()
        }
    }

    fun remove(keys: Set<Int>) {
        val now = current ?: return
        val gone = keys - now.key
        items = items.filter { it.key !in gone }
        index = items.indexOfFirst { it.key == now.key }
        picked = picked.filter { it.key !in gone }
        pickAhead()
    }

    // Leaves only the current song.
    fun removeUpcoming() {
        items = listOfNotNull(current)
        index = 0
        plan(emptyList())
    }

    // Moves a song to another position in [upcoming].
    fun move(key: Int, to: Int) {
        val list = upcoming.toMutableList()
        val from = list.indexOfFirst { it.key == key }
        if (from < 0) return
        val item = list.removeAt(from)
        val at = to.coerceIn(0, list.size)
        // Among the songs added by hand it counts as one of them, below them not.
        val afterAdded = list.indexOfLast { it.added } + 1
        val moved = item.copy(added = at < afterAdded || (item.added && at == afterAdded))
        list.add(at, moved)
        if (shuffle == ShuffleMode.OFF) {
            items = items.take(index + 1) + list
        } else {
            items = items.map { if (it.key == key) moved else it }
            picked = list
        }
    }

    // The songs' details have changed.
    fun update(byId: Map<String, Track>) {
        fun List<QueueItem>.updated() = map { item -> byId[item.track.id]?.let { item.copy(track = it) } ?: item }
        if (items.none { it.track.id in byId }) return
        items = items.updated()
        picked = picked.updated()
    }

    // Remembers the queue as it is now, to take a change back with. Songs that
    // have played since stay played; once another list has started, or shuffle
    // was switched, there is nothing to go back to and it returns false.
    fun undoPoint(): () -> Boolean {
        val list = items
        val ahead = upcoming
        val mode = shuffle
        return undo@{
            val now = current?.key
            val at = list.indexOfFirst { it.key == now }
            if (at < 0 || followed != null || shuffle != mode) return@undo false
            val passed = ahead.take(ahead.indexOfFirst { it.key == now } + 1)
            items = list
            index = at
            played(passed.mapTo(HashSet()) { it.key })
            if (mode != ShuffleMode.OFF) picked = ahead.drop(passed.size)
            pickAhead()
            true
        }
    }

    private fun place(track: Track) = QueueItem(++lastKey, track)

    // The song is playing or was passed over, so it is part of the list now.
    private fun played(keys: Set<Int>) {
        if (items.any { it.added && it.key in keys }) {
            items = items.map { if (it.key in keys) it.copy(added = false) else it }
        }
    }

    private fun shuffleTo(item: QueueItem, rest: List<QueueItem>) {
        current?.let { back.addLast(it.key) }
        if (back.size > SHUFFLE_HISTORY_MAX) back.removeFirst()
        index = items.indexOfFirst { it.key == item.key }
        played(setOf(item.key))
        picked = rest
        pickAhead()
    }

    // Starts shuffle afresh, with these songs first.
    private fun plan(first: List<QueueItem>, keepHistory: Boolean = false) {
        if (!keepHistory) back.clear()
        picked = if (shuffle == ShuffleMode.OFF || items.size < 2) emptyList() else first
        if (shuffle == ShuffleMode.NO_REPEAT && items.size > 1) {
            picked = first + candidates(first).shuffled(random)
        }
        pickAhead()
    }

    // Plain shuffle keeps some songs picked, any of the others. Never more
    // than half the list, or a short one would come in the same order again
    // and again.
    private fun pickAhead() {
        if (shuffle != ShuffleMode.RANDOM || followed != null || items.size < 2) return
        val more = minOf(SHUFFLE_AHEAD, items.size / 2) - picked.count { !it.added }
        if (more <= 0) return
        val from = candidates(picked).toMutableList()
        picked = picked + List(minOf(more, from.size)) { from.removeAt(random.nextInt(from.size)) }
    }

    // What shuffle can pick when these are picked already.
    private fun candidates(ahead: List<QueueItem>): List<QueueItem> {
        val taken = listOfNotNull(current) + ahead
        return songsBesides(taken).ifEmpty {
            // The same songs over again, rather than nothing.
            val keys = taken.mapTo(HashSet()) { it.key }
            items.filter { it.key !in keys }
        }
    }

    // The other songs of the list. One that is in it twice, because it was
    // added by hand as well, counts once.
    private fun songsBesides(taken: List<QueueItem>): List<QueueItem> {
        val seen = taken.mapTo(HashSet()) { it.track.id }
        return items.filter { seen.add(it.track.id) }
    }
}
