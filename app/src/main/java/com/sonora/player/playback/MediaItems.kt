package com.sonora.player.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.sonora.player.model.Song

/** How a song is handed to the player, from the app or from the widget. */
internal fun Song.toMediaItem(): MediaItem =
    MediaItem.Builder()
        .setMediaId(id.toString())
        .setUri(uri)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album)
                // SonoraBitmapLoader reads the cover from the song itself (see ArtworkSource).
                .setArtworkUri(uri)
                .build()
        )
        .build()
