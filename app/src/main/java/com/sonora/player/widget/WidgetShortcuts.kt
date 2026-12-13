package com.sonora.player.widget

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.sonora.player.data.SortMode
import com.sonora.player.data.UserLibraryStore
import com.sonora.player.library.LocalMusicRepository
import com.sonora.player.model.Song
import com.sonora.player.ui.sortPlaylistNames
import com.sonora.player.ui.sortPlaylistSongs

/** One tile in the widget's bottom row. [coverId] is the song whose cover it shows. */
internal data class Shortcut(val key: String, val label: String, val coverId: Long)

/** The lists that can be started straight from the widget. */
internal object WidgetShortcuts {
    const val MAX = 5
    private const val FAVOURITES = "favourites"
    private const val MOST_PLAYED = "most"
    private const val RECENT = "recent"
    private const val PLAYLIST = "playlist:"

    /** Favourites first, then playlists, then Most played and Recent. Empty lists are left out. */
    fun list(context: Context): List<Shortcut> {
        val store = UserLibraryStore(context)
        val result = mutableListOf<Shortcut>()
        store.loadFavourites().firstOrNull()?.let { result += Shortcut(FAVOURITES, "Favourites", it) }
        val playlists = store.loadPlaylists()
        sortPlaylistNames(playlists.keys.toList(), store.loadPlaylistsSort(), store.loadCreatedTimes())
            .forEach { name ->
                playlists[name]?.firstOrNull()?.let { result += Shortcut(PLAYLIST + name, name, it) }
            }
        store.loadPlayCounts().maxByOrNull { it.value }
            ?.let { result += Shortcut(MOST_PLAYED, "Most played", it.key) }
        store.loadHistory().firstOrNull()?.let { result += Shortcut(RECENT, "Recent", it) }
        return result.take(MAX)
    }

    /** Where a song's file is, without reading the whole library. */
    fun songUri(context: Context, id: Long): Uri? =
        if (id >= 0L) {
            ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
        } else {
            UserLibraryStore(context).loadImported().firstOrNull { it.id == id }?.uri
        }

    /** The songs of a shortcut, in the order the app would play them. Blocking. */
    fun songs(context: Context, key: String): List<Song> {
        val store = UserLibraryStore(context)
        val library = runCatching { LocalMusicRepository(context).loadSongs() }.getOrDefault(emptyList()) +
            store.loadImported()
        val byId = library.associateBy { it.id }
        return when {
            key == FAVOURITES -> {
                val favourites = store.loadFavourites()
                library.filter { it.id in favourites }.sortedBy { it.title.lowercase() }
            }
            key == MOST_PLAYED -> store.loadPlayCounts().entries
                .sortedByDescending { it.value }
                .mapNotNull { byId[it.key] }
                .take(50)
            key == RECENT -> store.loadHistory().mapNotNull { byId[it] }
            key.startsWith(PLAYLIST) -> {
                val name = key.removePrefix(PLAYLIST)
                sortPlaylistSongs(
                    ids = store.loadPlaylists()[name].orEmpty(),
                    songsById = byId,
                    mode = store.loadPlaylistSorts()[name] ?: SortMode.CUSTOM,
                    added = store.loadAddedTimes()[name].orEmpty()
                )
            }
            else -> emptyList()
        }
    }
}
