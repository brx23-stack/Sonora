package com.sonora.player.data

import kotlin.math.abs

/** What identifies a song in a backup. Android's song ids can change on another phone. */
internal data class SongKey(
    val id: Long,
    val fileName: String,
    val title: String,
    val artist: String,
    val durationMs: Long
)

/** Finds the songs on this phone that match the songs in a backup. */
internal class BackupMatcher(library: List<SongKey>) {
    private val byId = library.associateBy { it.id }
    private val byFile = library.groupBy { it.fileName.lowercase() }
    private val byTags = library.groupBy { it.title.lowercase() to it.artist.lowercase() }

    /** The id on this phone, or null if the song isn't here. */
    fun match(saved: SongKey): Long? {
        // Same phone: the id still points at the same file.
        byId[saved.id]?.let { if (it.fileName == saved.fileName && close(it, saved)) return it.id }
        closest(byFile[saved.fileName.lowercase()], saved)?.let { return it }
        return closest(byTags[saved.title.lowercase() to saved.artist.lowercase()], saved)
    }

    private fun close(a: SongKey, b: SongKey) = abs(a.durationMs - b.durationMs) <= 2000L

    private fun closest(candidates: List<SongKey>?, saved: SongKey): Long? =
        candidates.orEmpty()
            .filter { close(it, saved) }
            .minByOrNull { abs(it.durationMs - saved.durationMs) }
            ?.id
}
