package com.sonora.player.data

/** What a song needs to be placed in an album, artist or folder. */
internal data class GroupInfo(
    val id: Long,
    val album: String,
    val albumId: Long,
    val artist: String,
    val folder: String,
    val track: Int
)

enum class GroupKind { ALBUM, ARTIST, FOLDER }

/** One album, artist or folder, with its song ids in the order they should play. */
internal data class SongGroup(
    val key: String,
    val name: String,
    val detail: String,
    val songIds: List<Long>
)

/**
 * Groups songs for the Albums, Artists and Folders tabs. [songs] should already be in title order.
 * Plain Kotlin, so it can be tested on its own.
 */
internal fun groupSongs(songs: List<GroupInfo>, kind: GroupKind): List<SongGroup> {
    val grouped = songs
        .filter { kind != GroupKind.FOLDER || it.folder.isNotEmpty() }
        .groupBy { song ->
            when (kind) {
                // Files picked from storage have no album id, so they are matched by name.
                GroupKind.ALBUM -> if (song.albumId > 0L) "id:${song.albumId}" else "name:${song.album.lowercase()}"
                GroupKind.ARTIST -> song.artist.lowercase()
                GroupKind.FOLDER -> song.folder
            }
        }
    return grouped.map { (key, members) ->
        val first = members.first()
        val count = if (members.size == 1) "1 song" else "${members.size} songs"
        when (kind) {
            GroupKind.ALBUM -> {
                val artists = members.map { it.artist }.distinct()
                SongGroup(
                    key = key,
                    name = first.album,
                    detail = "${artists.singleOrNull() ?: "Various artists"} • $count",
                    // Track order; songs without a number keep title order, at the end.
                    songIds = members.sortedBy { if (it.track > 0) it.track else Int.MAX_VALUE }.map { it.id }
                )
            }
            GroupKind.ARTIST -> SongGroup(key, first.artist, count, members.map { it.id })
            GroupKind.FOLDER -> SongGroup(
                key = key,
                name = first.folder.substringAfterLast('/').ifEmpty { first.folder },
                detail = "$count • ${first.folder.removePrefix("/storage/emulated/0/")}",
                songIds = members.map { it.id }
            )
        }
    }.sortedBy { it.name.lowercase() }
}
