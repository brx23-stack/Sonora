package com.sonora.player.data

import com.sonora.player.model.Song
import org.json.JSONArray
import org.json.JSONObject

/** Saves favourites, playlists and play counts to a JSON file, and reads them back. */
internal object PlaylistBackup {
    data class Result(val playlists: Int, val favourites: Int, val missing: Int)

    fun export(store: UserLibraryStore, songs: List<Song>): String {
        val playlists = store.loadPlaylists()
        val favourites = store.loadFavourites()
        val counts = store.loadPlayCounts()
        val sorts = store.loadPlaylistSorts()
        val added = store.loadAddedTimes()
        val created = store.loadCreatedTimes()

        val used = playlists.values.flatten().toSet() + favourites + counts.keys
        val songsJson = JSONObject()
        songs.filter { it.id in used }.forEach {
            songsJson.put(
                it.id.toString(),
                JSONObject()
                    .put("file", it.displayName)
                    .put("title", it.title)
                    .put("artist", it.artist)
                    .put("durationMs", it.durationMs)
            )
        }

        val lists = JSONArray()
        playlists.forEach { (name, ids) ->
            val times = JSONObject()
            added[name].orEmpty().forEach { (id, time) -> times.put(id.toString(), time) }
            val list = JSONObject()
                .put("name", name)
                .put("songs", JSONArray(ids))
                .put("added", times)
            sorts[name]?.let { list.put("sort", it.name) }
            created[name]?.let { list.put("created", it) }
            lists.put(list)
        }

        val countsJson = JSONObject()
        counts.forEach { (id, count) -> countsJson.put(id.toString(), count) }

        return JSONObject()
            .put("app", "sonora")
            .put("version", 1)
            .put("songs", songsJson)
            .put("favourites", JSONArray(favourites.toList()))
            .put("playlists", lists)
            .put("playCounts", countsJson)
            .toString(2)
    }

    /**
     * Adds a backup to what is already on the phone; nothing is removed.
     * Throws if [text] isn't a Sonora backup.
     */
    fun import(store: UserLibraryStore, songs: List<Song>, text: String): Result {
        val root = JSONObject(text)
        require(root.optString("app") == "sonora") { "Not a Sonora backup" }

        val matcher = BackupMatcher(
            songs.map { SongKey(it.id, it.displayName, it.title, it.artist, it.durationMs) }
        )
        val saved = root.getJSONObject("songs")
        val ids = HashMap<Long, Long>()
        var missing = 0
        val keys = saved.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val oldId = key.toLongOrNull() ?: continue
            val o = saved.getJSONObject(key)
            val match = matcher.match(
                SongKey(oldId, o.optString("file"), o.optString("title"), o.optString("artist"), o.optLong("durationMs"))
            )
            if (match != null) ids[oldId] = match else missing++
        }

        fun translate(arr: JSONArray): List<Long> = List(arr.length()) { arr.getLong(it) }.mapNotNull { ids[it] }

        val favourites = translate(root.getJSONArray("favourites"))
        favourites.forEach { store.setFavourite(it, true) }

        val lists = root.getJSONArray("playlists")
        for (i in 0 until lists.length()) {
            val list = lists.getJSONObject(i)
            val times = HashMap<Long, Long>()
            list.optJSONObject("added")?.let { added ->
                val addedKeys = added.keys()
                while (addedKeys.hasNext()) {
                    val key = addedKeys.next()
                    val newId = key.toLongOrNull()?.let { ids[it] } ?: continue
                    times[newId] = added.optLong(key)
                }
            }
            store.mergePlaylist(
                name = list.getString("name"),
                songIds = translate(list.getJSONArray("songs")),
                added = times,
                created = list.optLong("created", 0L),
                sort = if (list.has("sort")) SortMode.fromName(list.getString("sort")) else null
            )
        }

        val counts = root.optJSONObject("playCounts")
        if (counts != null) {
            val current = store.loadPlayCounts()
            val countKeys = counts.keys()
            while (countKeys.hasNext()) {
                val key = countKeys.next()
                val newId = key.toLongOrNull()?.let { ids[it] } ?: continue
                store.setPlayCount(newId, maxOf(counts.optInt(key), current[newId] ?: 0))
            }
        }
        return Result(lists.length(), favourites.size, missing)
    }
}
