package com.sonora.player.convert

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.media.MediaMetadataRetriever
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import java.io.File

/**
 * Converts any audio file FFmpeg can read (Opus, M4A/AAC, OGG, FLAC, WAV, WMA...) to MP3
 * using the LAME encoder, then saves the result in Music/Sonora.
 */
object Mp3Converter {
    /** Blocking. Call from a background thread. Returns a human-readable save location. */
    fun convert(
        context: Context,
        source: Uri,
        displayName: String,
        bitrateKbps: Int,
        onProgress: (Float) -> Unit
    ): String {
        val baseName = displayName
            .substringBeforeLast('.', displayName)
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .trim()
            .ifEmpty { "audio" }
        val extension = displayName.substringAfterLast('.', "bin")
            .filter { it.isLetterOrDigit() }
            .take(6)
            .ifEmpty { "bin" }

        val stamp = System.nanoTime()
        val input = File(context.cacheDir, "convert_in_$stamp.$extension")
        val output = File(context.cacheDir, "convert_out_$stamp.mp3")
        try {
            // Copy to a real file first: FFmpeg needs a seekable file, and M4A files often
            // keep their index at the end.
            val stream = context.contentResolver.openInputStream(source)
                ?: error("Could not open the selected file")
            stream.use { ins -> input.outputStream().use { out -> ins.copyTo(out) } }

            transcode(context, input, output, bitrateKbps, onProgress)
            return saveToMusicFolder(context, output, "$baseName.mp3")
        } finally {
            input.delete()
            output.delete()
        }
    }

    /**
     * Runs the FFmpeg that comes with the downloader (one copy for the whole app), so Sonora doesn't
     * need a second one. `-map_metadata 0` keeps tags; `-vn` drops embedded cover art.
     */
    private fun transcode(context: Context, input: File, output: File, bitrateKbps: Int, onProgress: (Float) -> Unit) {
        val app = context.applicationContext
        // Unpacks the helper libraries FFmpeg needs (some, like libexpat, live in the Python package).
        YoutubeDL.getInstance().init(app)
        FFmpeg.getInstance().init(app)
        val program = File(app.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        val packages = File(app.noBackupFilesDir, "youtubedl-android/packages")
        // Same search path the downloader gives its own FFmpeg.
        val libraries = listOf("python", "ffmpeg", "aria2c").joinToString(":") { File(packages, "$it/usr/lib").absolutePath }
        check(program.isFile) { "The converter is missing from this build" }

        val rate = if (bitrateKbps in setOf(128, 192, 256, 320)) bitrateKbps else 192
        val builder = ProcessBuilder(
            program.absolutePath, "-nostdin", "-y", "-loglevel", "error", "-progress", "pipe:1", "-nostats",
            "-i", input.absolutePath, "-vn", "-map_metadata", "0",
            "-codec:a", "libmp3lame", "-b:a", "${rate}k", output.absolutePath
        )
        builder.environment()["LD_LIBRARY_PATH"] = libraries
        val process = builder.start()
        process.outputStream.close()

        // FFmpeg's error text is read on its own thread so neither pipe can fill up and stall it.
        val errors = StringBuilder()
        val errorReader = Thread { process.errorStream.bufferedReader().forEachLine { errors.appendLine(it) } }
        errorReader.start()
        val total = durationMicros(input)
        try {
            process.inputStream.bufferedReader().forEachLine { line ->
                val micros = ConversionRules.progressMicros(line)
                if (micros != null && total > 0) onProgress((micros.toFloat() / total).coerceIn(0f, 1f))
            }
            val code = process.waitFor()
            errorReader.join(2000)
            if (code != 0 || !output.isFile || output.length() == 0L) {
                error(ConversionRules.explain(errors.toString()))
            }
        } finally {
            process.destroy()
        }
    }

    /** The length of the song, so progress can be shown. 0 when it can't be read. */
    private fun durationMicros(file: File): Long {
        val reader = MediaMetadataRetriever()
        return try {
            reader.setDataSource(file.absolutePath)
            (reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) * 1000
        } catch (e: Exception) {
            0L
        } finally {
            runCatching { reader.release() }
        }
    }

    private fun saveToMusicFolder(context: Context, file: File, fileName: String): String {
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/mpeg")
                put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/Sonora")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                values
            ) ?: error("Could not create the output file")
            try {
                val out = resolver.openOutputStream(uri) ?: error("Could not write the output file")
                out.use { o -> file.inputStream().use { it.copyTo(o) } }
                val done = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            return "Music/Sonora/$fileName"
        }

        // Android 8–9: save in the app's own music folder (no storage permission needed).
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC), "Sonora")
        dir.mkdirs()
        var target = File(dir, fileName)
        var n = 1
        while (target.exists()) {
            target = File(dir, fileName.removeSuffix(".mp3") + " ($n).mp3")
            n++
        }
        file.copyTo(target)
        return target.absolutePath
    }
}
