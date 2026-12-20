package com.example.vr180.player

/**
 * The video list handed from the browse screen to the player (in the on-screen sort and filter order), so the player can switch to the previous or next video.
 * Kept in memory only: the list may hold hundreds of videos, and an Intent has a size limit. If the system reclaims the process, the list is gone,
 * but the player can still play the current video from the Intent data; it just cannot switch.
 */
object Playlist {
    data class Item(
        val uris: List<String>,     // Versions, sorted from high to low
        val labels: List<String>,
        val sidecar: String,        // SidecarRef.encode()
        val title: String,
    )

    @Volatile var items: List<Item> = emptyList()
}
