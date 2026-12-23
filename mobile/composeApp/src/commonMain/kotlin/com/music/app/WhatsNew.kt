package com.music.app

// What changed in each version of the app, shown once after an update. A few
// points a listener would notice, newest version first. A version without an
// entry shows nothing.
internal val WHATS_NEW: Map<String, List<String>> = mapOf(
    "0.9.0" to listOf(
        "Open the queue from the player or the now-playing bar to reorder it, remove songs or save it as a playlist",
        "Swipe a song right to add it to the queue",
        "Hold a song or tap its three dots for Add to playlist and everything else",
        "Select several songs to queue, download or add them to a playlist together",
        "Songs you add to the queue play before the rest of the list, and stay when you start another one",
    ),
    "0.8.0" to listOf(
        "Search finds your downloaded songs while you're offline",
        "Playlists have a Shuffle button",
        "Tap an album, artist or playlist in search results to open it",
        "CarPlay shows covers, and its player has shuffle and repeat buttons",
    ),
    "0.7.0" to listOf(
        "Hold a song to play it next or add it to the queue",
        "Playlists have an Add to queue button",
        "Downloads stay when your session runs out, and another account on this phone doesn't see them",
        "The app starts faster with many downloads",
    ),
)

// The points to show for the running version, or null. A first start has no
// earlier version to compare with; an install from before this note existed
// has none either, but is signed in already.
internal fun whatsNew(
    seen: String?,
    current: String?,
    signedIn: Boolean,
    notes: Map<String, List<String>> = WHATS_NEW,
): List<String>? {
    val updated = if (seen != null) seen != current else signedIn
    return notes[current]?.takeIf { updated && it.isNotEmpty() }
}
