package com.sonora.player.download

/** The parts of the link downloader that don't need a phone, so they can be tested on their own. */
internal object DownloadRules {
    private val link = Regex("""https?://\S+""")

    /** The first web link in shared text such as "Look at this https://…". */
    fun findLink(text: String?): String? =
        text?.let { link.find(it)?.value?.trimEnd('.', ',', ')', ']', '"', '\'') }

    fun isLink(text: String): Boolean = link.matches(text)

    /** yt-dlp options as name/value pairs; a null value means the option takes none. */
    fun options(video: Boolean, maxHeight: Int, playlist: Boolean): List<Pair<String, String?>> {
        val list = mutableListOf<Pair<String, String?>>(
            "--ignore-config" to null,
            // An incomplete download is a failure, not a short file.
            "--abort-on-unavailable-fragments" to null,
            // Switching between Wi-Fi and mobile data breaks the connection for a moment: wait and carry on
            // from the part file instead of giving up.
            "--retries" to "30",
            "--fragment-retries" to "30",
            "--socket-timeout" to "20",
            "--retry-sleep" to "http:exp=1:30",
            "--retry-sleep" to "fragment:exp=1:30",
            "--continue" to null,
            "--embed-metadata" to null,
            (if (playlist) "--yes-playlist" else "--no-playlist") to null
        )
        if (video) {
            val limit = if (maxHeight > 0) "[height<=$maxHeight]" else ""
            list += "-f" to "bv*$limit+ba/b$limit/bv*+ba/b"
            list += "-S" to "vcodec:h264,res,acodec:m4a"
            list += "--merge-output-format" to "mp4"
            list += "--remux-video" to "mp4"
        } else {
            list += "-f" to "ba/b"
            list += "-x" to null
            list += "--audio-format" to "mp3"
            list += "--audio-quality" to "0"
            list += "--embed-thumbnail" to null
            list += "--convert-thumbnails" to "jpg"
        }
        return list
    }

    private val sizeText = Regex("""\bof\s+~?\s*([\d.]+)\s*([KMGT]?)i?B""")

    /** The size of the part being fetched, from a line such as "[download]  42.3% of ~ 10.50MiB at …". */
    fun totalBytes(line: String): Long? {
        val match = sizeText.find(line) ?: return null
        val number = match.groupValues[1].toDoubleOrNull() ?: return null
        val power = "KMGT".indexOf(match.groupValues[2]) + 1
        return (number * Math.pow(1024.0, power.toDouble())).toLong().takeIf { it > 0 }
    }

    /** 1536 -> "1.5 KB", up to GB. */
    fun size(bytes: Long): String {
        val units = listOf("B", "KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var i = 0
        while (value >= 1024 && i < units.lastIndex) { value /= 1024; i++ }
        return if (value >= 100 || i == 0) "${value.toLong()} ${units[i]}" else "%.1f %s".format(java.util.Locale.US, value, units[i])
    }

    /** The same request always uses the same folder, so a retry finds the half-finished file. */
    fun folderName(url: String, video: Boolean, maxHeight: Int, playlist: Boolean): String =
        Integer.toHexString("$url|$video|$maxHeight|$playlist".hashCode())

    private val mediaTypes = setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "mp4", "mkv", "webm", "mov")

    /** Finished media, not the half-downloaded or temporary files yt-dlp leaves next to it. */
    fun isFinished(fileName: String): Boolean {
        val extension = fileName.substringAfterLast('.', "").lowercase()
        // "name.f137.mp4" and "name.temp.mp3" are pieces still waiting to be joined or converted.
        val middle = fileName.substringBeforeLast('.').substringAfterLast('.', "")
        return extension in mediaTypes && middle != "temp" && !Regex("""f\d+(-\w+)?""").matches(middle)
    }

    /** yt-dlp's error output, shortened to something worth showing. */
    fun explain(errors: String): String {
        val line = errors.lines().lastOrNull { it.startsWith("ERROR:") }.orEmpty()
        return when {
            "DRM" in errors -> "This is protected (DRM) and can't be downloaded."
            "Unsupported URL" in line -> "That site or link isn't supported."
            line.isEmpty() -> "The download failed. Try again, or update yt-dlp."
            else -> line.removePrefix("ERROR:").trim().take(240)
        }
    }
}
