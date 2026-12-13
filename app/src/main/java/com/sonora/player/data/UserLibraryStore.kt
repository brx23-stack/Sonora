package com.sonora.player.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.sonora.player.model.Song
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Small on-device store for favourites, playlists and play history.
 * Songs are referenced by their MediaStore id. Data never leaves the device.
 */
class UserLibraryStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("user_library", Context.MODE_PRIVATE)

    // ---- Favourites ----

    fun loadFavourites(): Set<Long> = readIds(KEY_FAVOURITES).toSet()

    fun setFavourite(id: Long, favourite: Boolean): Set<Long> {
        val updated = readIds(KEY_FAVOURITES).filter { it != id }.toMutableList()
        if (favourite) updated.add(id)
        writeIds(KEY_FAVOURITES, updated)
        return updated.toSet()
    }

    // ---- History (most recent first) ----

    fun loadHistory(): List<Long> = readIds(KEY_HISTORY)

    fun addToHistory(id: Long): List<Long> {
        val updated = (listOf(id) + readIds(KEY_HISTORY).filter { it != id }).take(MAX_HISTORY)
        writeIds(KEY_HISTORY, updated)
        return updated
    }

    // ---- Play counts ----

    fun loadPlayCounts(): Map<Long, Int> {
        val obj = readObject(KEY_PLAY_COUNTS)
        val result = HashMap<Long, Int>()
        val ids = obj.keys()
        while (ids.hasNext()) {
            val id = ids.next()
            result[id.toLongOrNull() ?: continue] = obj.optInt(id)
        }
        return result
    }

    fun addPlay(id: Long) = setPlayCount(id, (loadPlayCounts()[id] ?: 0) + 1)

    fun setPlayCount(id: Long, count: Int) {
        val obj = readObject(KEY_PLAY_COUNTS)
        obj.put(id.toString(), count)
        prefs.edit().putString(KEY_PLAY_COUNTS, obj.toString()).apply()
    }

    // ---- Playlists ----

    fun loadPlaylists(): Map<String, List<Long>> {
        val raw = prefs.getString(KEY_PLAYLISTS, null) ?: return emptyMap()
        return try {
            val obj = JSONObject(raw)
            val result = LinkedHashMap<String, List<Long>>()
            val names = obj.keys()
            while (names.hasNext()) {
                val name = names.next()
                val arr = obj.getJSONArray(name)
                result[name] = List(arr.length()) { arr.getLong(it) }
            }
            result
        } catch (e: JSONException) {
            emptyMap()
        }
    }

    fun createPlaylist(name: String): Map<String, List<Long>> {
        val playlists = loadPlaylists().toMutableMap()
        val clean = name.trim()
        if (clean.isNotEmpty() && !playlists.containsKey(clean)) {
            playlists[clean] = emptyList()
            recordCreated(clean)
        }
        savePlaylists(playlists)
        return playlists
    }

    /** Adds songs from a backup to a playlist, creating it if needed. */
    fun mergePlaylist(name: String, songIds: List<Long>, added: Map<Long, Long>, created: Long, sort: SortMode?) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        val playlists = loadPlaylists().toMutableMap()
        val current = playlists[clean]
        playlists[clean] = (current.orEmpty() + songIds).distinct()
        savePlaylists(playlists)

        val allAdded = readObject(KEY_PLAYLIST_ADDED)
        val inner = allAdded.optJSONObject(clean) ?: JSONObject().also { allAdded.put(clean, it) }
        added.forEach { (id, time) -> if (!inner.has(id.toString())) inner.put(id.toString(), time) }
        prefs.edit().putString(KEY_PLAYLIST_ADDED, allAdded.toString()).apply()

        // A playlist that was already here keeps its own date and sort order.
        if (current == null) {
            if (created > 0L) {
                val allCreated = readObject(KEY_PLAYLIST_CREATED)
                allCreated.put(clean, created)
                prefs.edit().putString(KEY_PLAYLIST_CREATED, allCreated.toString()).apply()
            }
            if (sort != null) setPlaylistSort(clean, sort)
        }
    }

    fun deletePlaylist(name: String): Map<String, List<Long>> {
        val playlists = loadPlaylists().toMutableMap()
        playlists.remove(name)
        savePlaylists(playlists)
        forgetPlaylist(name)
        return playlists
    }

    fun addToPlaylist(name: String, songId: Long): Map<String, List<Long>> {
        val playlists = loadPlaylists().toMutableMap()
        val current = playlists[name] ?: return playlists
        if (songId !in current) {
            playlists[name] = current + songId
            recordAdded(name, songId)
        }
        savePlaylists(playlists)
        return playlists
    }

    fun removeFromPlaylist(name: String, songId: Long): Map<String, List<Long>> {
        val playlists = loadPlaylists().toMutableMap()
        val current = playlists[name] ?: return playlists
        playlists[name] = current.filter { it != songId }
        savePlaylists(playlists)
        return playlists
    }

    // ---- Playlist sorting ----
    //
    // Playlists are saved as ordered lists, so the saved order is the "custom order" (this is what
    // every existing playlist already has). Sort modes and add times are kept separately, so older
    // data keeps working: songs added before this existed simply have no time, and count as older
    // than anything added later.

    /** Sort mode of the songs inside each playlist. Playlists not listed use [SortMode.CUSTOM]. */
    fun loadPlaylistSorts(): Map<String, SortMode> {
        val obj = readObject(KEY_PLAYLIST_SORT)
        val result = HashMap<String, SortMode>()
        val names = obj.keys()
        while (names.hasNext()) {
            val name = names.next()
            result[name] = SortMode.fromName(obj.optString(name))
        }
        return result
    }

    fun setPlaylistSort(name: String, mode: SortMode): Map<String, SortMode> {
        val obj = readObject(KEY_PLAYLIST_SORT)
        obj.put(name, mode.name)
        prefs.edit().putString(KEY_PLAYLIST_SORT, obj.toString()).apply()
        return loadPlaylistSorts()
    }

    /** Sort mode of the list of playlists itself. */
    fun loadPlaylistsSort(): SortMode = SortMode.fromName(prefs.getString(KEY_PLAYLISTS_SORT, null))

    fun setPlaylistsSort(mode: SortMode) {
        prefs.edit().putString(KEY_PLAYLISTS_SORT, mode.name).apply()
    }

    /** Playlist name -> song id -> the time (ms) the song was added to it. */
    fun loadAddedTimes(): Map<String, Map<Long, Long>> {
        val obj = readObject(KEY_PLAYLIST_ADDED)
        val result = HashMap<String, Map<Long, Long>>()
        val names = obj.keys()
        while (names.hasNext()) {
            val name = names.next()
            val inner = obj.optJSONObject(name) ?: continue
            val times = HashMap<Long, Long>()
            val ids = inner.keys()
            while (ids.hasNext()) {
                val id = ids.next()
                val songId = id.toLongOrNull() ?: continue
                times[songId] = inner.optLong(id)
            }
            result[name] = times
        }
        return result
    }

    /** Playlist name -> the time (ms) it was created. Playlists made before this existed are missing. */
    fun loadCreatedTimes(): Map<String, Long> {
        val obj = readObject(KEY_PLAYLIST_CREATED)
        val result = HashMap<String, Long>()
        val names = obj.keys()
        while (names.hasNext()) {
            val name = names.next()
            result[name] = obj.optLong(name)
        }
        return result
    }

    /** Saves a new custom order for the songs of one playlist (same songs, different order). */
    fun reorderPlaylist(name: String, orderedIds: List<Long>): Map<String, List<Long>> {
        val playlists = loadPlaylists().toMutableMap()
        val current = playlists[name] ?: return playlists
        if (current.size == orderedIds.size && current.toSet() == orderedIds.toSet()) {
            playlists[name] = orderedIds
            savePlaylists(playlists)
        }
        return playlists
    }

    /** Saves a new custom order for the list of playlists. */
    fun reorderPlaylists(orderedNames: List<String>): Map<String, List<Long>> {
        val current = loadPlaylists()
        val result = LinkedHashMap<String, List<Long>>()
        orderedNames.forEach { name -> current[name]?.let { result[name] = it } }
        current.forEach { (name, ids) -> if (name !in result) result[name] = ids }
        savePlaylists(result)
        return result
    }

    private fun recordAdded(name: String, songId: Long) {
        val all = readObject(KEY_PLAYLIST_ADDED)
        val inner = all.optJSONObject(name) ?: JSONObject().also { all.put(name, it) }
        inner.put(songId.toString(), System.currentTimeMillis())
        prefs.edit().putString(KEY_PLAYLIST_ADDED, all.toString()).apply()
    }

    private fun recordCreated(name: String) {
        val all = readObject(KEY_PLAYLIST_CREATED)
        all.put(name, System.currentTimeMillis())
        prefs.edit().putString(KEY_PLAYLIST_CREATED, all.toString()).apply()
    }

    private fun forgetPlaylist(name: String) {
        for (key in listOf(KEY_PLAYLIST_SORT, KEY_PLAYLIST_ADDED, KEY_PLAYLIST_CREATED)) {
            val obj = readObject(key)
            if (obj.has(name)) {
                obj.remove(name)
                prefs.edit().putString(key, obj.toString()).apply()
            }
        }
    }

    private fun readObject(key: String): JSONObject {
        val raw = prefs.getString(key, null) ?: return JSONObject()
        return try {
            JSONObject(raw)
        } catch (e: JSONException) {
            JSONObject()
        }
    }

    // ---- Imported files (picked from storage, not part of the MediaStore library) ----

    fun loadImported(): List<Song> {
        val raw = prefs.getString(KEY_IMPORTED, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                Song(
                    id = o.getLong("id"),
                    title = o.getString("title"),
                    artist = o.getString("artist"),
                    album = o.getString("album"),
                    albumId = 0L,
                    durationMs = o.getLong("durationMs"),
                    uri = Uri.parse(o.getString("uri")),
                    displayName = o.getString("name")
                )
            }
        } catch (e: JSONException) {
            emptyList()
        }
    }

    /** Adds songs, ignoring ones that are already imported. */
    fun addImported(songs: List<Song>) {
        val existing = loadImported()
        val known = existing.map { it.id }.toSet()
        saveImported(existing + songs.filter { it.id !in known })
    }

    /**
     * Forgets imported files that are no longer in any playlist or favourites,
     * and releases the access we kept to them. Returns the remaining imported songs.
     */
    fun pruneImported(): List<Song> {
        val used = loadPlaylists().values.flatten().toSet() + loadFavourites()
        val (keep, drop) = loadImported().partition { it.id in used }
        if (drop.isNotEmpty()) {
            saveImported(keep)
            drop.forEach {
                try {
                    appContext.contentResolver.releasePersistableUriPermission(
                        it.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (e: Exception) {
                    // Already released or never granted.
                }
            }
        }
        return keep
    }

    private fun saveImported(songs: List<Song>) {
        val arr = JSONArray()
        songs.forEach {
            arr.put(
                JSONObject()
                    .put("id", it.id)
                    .put("title", it.title)
                    .put("artist", it.artist)
                    .put("album", it.album)
                    .put("durationMs", it.durationMs)
                    .put("uri", it.uri.toString())
                    .put("name", it.displayName)
            )
        }
        prefs.edit().putString(KEY_IMPORTED, arr.toString()).apply()
    }

    // ---- Helpers ----

    private fun savePlaylists(playlists: Map<String, List<Long>>) {
        val obj = JSONObject()
        for ((name, ids) in playlists) {
            val arr = JSONArray()
            ids.forEach { arr.put(it) }
            obj.put(name, arr)
        }
        prefs.edit().putString(KEY_PLAYLISTS, obj.toString()).apply()
    }

    private fun readIds(key: String): List<Long> {
        val raw = prefs.getString(key, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            List(arr.length()) { arr.getLong(it) }
        } catch (e: JSONException) {
            emptyList()
        }
    }

    private fun writeIds(key: String, ids: List<Long>) {
        val arr = JSONArray()
        ids.forEach { arr.put(it) }
        prefs.edit().putString(key, arr.toString()).apply()
    }

    private companion object {
        const val KEY_FAVOURITES = "favourites"
        const val KEY_HISTORY = "history"
        const val KEY_PLAY_COUNTS = "play_counts"
        const val KEY_PLAYLISTS = "playlists"
        const val KEY_IMPORTED = "imported_songs"
        const val KEY_PLAYLIST_SORT = "playlist_sort"
        const val KEY_PLAYLISTS_SORT = "playlists_sort"
        const val KEY_PLAYLIST_ADDED = "playlist_added"
        const val KEY_PLAYLIST_CREATED = "playlist_created"
        const val MAX_HISTORY = 50
    }
}
