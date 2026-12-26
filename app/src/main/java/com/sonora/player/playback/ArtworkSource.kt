package com.sonora.player.playback

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size

/**
 * Finds the cover for a song. Used by the song list, the Now Playing screen and the media
 * notification, so they all show the same picture.
 *
 * 1. Android's own thumbnail for the song (Android 10+). Fast, but some phones never generate it.
 * 2. The picture stored inside the audio file (ID3 / MP4 / FLAC tags), read directly.
 */
internal object ArtworkSource {
    fun load(context: Context, songUri: Uri, px: Int): Bitmap? {
        // A song streamed from the internet has no local file to read a cover from.
        if (songUri.scheme == "http" || songUri.scheme == "https") return null
        if (Build.VERSION.SDK_INT >= 29 && songUri.authority == MediaStore.AUTHORITY) {
            try {
                return context.contentResolver.loadThumbnail(songUri, Size(px, px), null)
            } catch (e: Exception) {
                // No thumbnail from the media database: fall through to the file itself.
            }
        }
        return embeddedPicture(context, songUri, px)
    }

    private fun embeddedPicture(context: Context, songUri: Uri, px: Int): Bitmap? {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, songUri)
            val data = retriever.embeddedPicture ?: return null

            // Decode at roughly the size we need rather than the full (often huge) cover.
            val bounds = BitmapFactory.Options()
            bounds.inJustDecodeBounds = true
            BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= px && bounds.outHeight / (sample * 2) >= px) {
                sample *= 2
            }
            val options = BitmapFactory.Options()
            options.inSampleSize = sample
            return BitmapFactory.decodeByteArray(data, 0, data.size, options)
        } catch (e: Exception) {
            return null
        } finally {
            try {
                retriever.release()
            } catch (e: Exception) {
                // Nothing to do.
            }
        }
    }
}
