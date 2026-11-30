package com.sonora.player.data

/** How a list of songs, or the list of playlists, is ordered. */
enum class SortMode(val label: String) {
    /** Alphabetical, A to Z. */
    NAME("Name (A–Z)"),

    /** Newest first. */
    DATE("Recently added"),

    /** The order saved by the user (drag to rearrange). This is also how playlists have always behaved. */
    CUSTOM("Custom order");

    companion object {
        fun fromName(name: String?): SortMode = entries.firstOrNull { it.name == name } ?: CUSTOM
    }
}
