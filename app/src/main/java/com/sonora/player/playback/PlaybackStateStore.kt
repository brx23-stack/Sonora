package com.sonora.player.playback

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import org.json.JSONArray
import org.json.JSONObject

/** Saves the queue and position, so playback can continue after the app has been closed. */
internal class PlaybackStateStore(context: Context) {
    private val prefs = context.getSharedPreferences("sonora_resume", Context.MODE_PRIVATE)

    fun saveQueue(player: Player) {
        val items = JSONArray()
        var index = 0
        for (i in 0 until player.mediaItemCount) {
            val item = player.getMediaItemAt(i)
            // Files opened from other apps can't be read again later, so they aren't kept.
            if (item.isExternal()) continue
            val uri = item.localConfiguration?.uri ?: continue
            if (i < player.currentMediaItemIndex) index++
            val meta = item.mediaMetadata
            items.put(
                JSONObject()
                    .put("id", item.mediaId)
                    .put("uri", uri.toString())
                    .put("title", meta.title?.toString().orEmpty())
                    .put("artist", meta.artist?.toString().orEmpty())
                    .put("album", meta.albumTitle?.toString().orEmpty())
            )
        }
        // Keep the last real queue if there is nothing worth saving.
        if (items.length() == 0) return
        prefs.edit().putString(KEY_QUEUE, items.toString()).putInt(KEY_INDEX, index).apply()
        savePosition(player)
    }

    fun savePosition(player: Player) {
        val current = player.currentMediaItem ?: return
        if (current.isExternal()) return
        prefs.edit()
            .putString(KEY_CURRENT, current.mediaId)
            .putLong(KEY_POSITION, player.currentPosition.coerceAtLeast(0L))
            .putBoolean(KEY_SHUFFLE, player.shuffleModeEnabled)
            .putInt(KEY_REPEAT, player.repeatMode)
            .putFloat(KEY_SPEED, player.playbackParameters.speed)
            .apply()
    }

    /** Loads the saved queue into [player], paused. Does nothing if nothing was saved. */
    fun restore(player: Player) {
        val raw = prefs.getString(KEY_QUEUE, null) ?: return
        val items = try {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                val uri = Uri.parse(o.getString("uri"))
                MediaItem.Builder()
                    .setMediaId(o.getString("id"))
                    .setUri(uri)
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(o.optString("title"))
                            .setArtist(o.optString("artist"))
                            .setAlbumTitle(o.optString("album"))
                            .setArtworkUri(uri)
                            .build()
                    )
                    .build()
            }
        } catch (e: Exception) {
            return
        }
        if (items.isEmpty()) return

        val currentId = prefs.getString(KEY_CURRENT, null)
        var index = prefs.getInt(KEY_INDEX, 0).coerceIn(0, items.lastIndex)
        var position = prefs.getLong(KEY_POSITION, 0L)
        // The position belongs to one song; find it if the saved index no longer matches.
        if (items[index].mediaId != currentId) {
            val found = items.indexOfFirst { it.mediaId == currentId }
            if (found >= 0) index = found else position = 0L
        }
        player.shuffleModeEnabled = prefs.getBoolean(KEY_SHUFFLE, false)
        player.repeatMode = prefs.getInt(KEY_REPEAT, Player.REPEAT_MODE_OFF)
        player.setPlaybackSpeed(prefs.getFloat(KEY_SPEED, 1f))
        player.setMediaItems(items, index, position)
        player.prepare()
    }

    companion object {
        private const val KEY_QUEUE = "queue"
        private const val KEY_INDEX = "index"
        private const val KEY_CURRENT = "current"
        private const val KEY_POSITION = "position"
        private const val KEY_SHUFFLE = "shuffle"
        private const val KEY_REPEAT = "repeat"
        private const val KEY_SPEED = "speed"

        /** Marks a song opened from another app (see PlayerConnection.playExternal). */
        const val EXTRA_EXTERNAL = "com.sonora.player.EXTERNAL"

        fun externalExtras(): Bundle = Bundle().apply { putBoolean(EXTRA_EXTERNAL, true) }

        private fun MediaItem.isExternal(): Boolean =
            mediaMetadata.extras?.getBoolean(EXTRA_EXTERNAL, false) == true
    }
}
