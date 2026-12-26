package com.sonora.player.online

/** One song found by an online search. */
data class OnlineResult(val id: String, val title: String, val artist: String, val durationSec: Long) {
    /** The page the song lives on, which the player and the downloader both understand. */
    val pageUrl: String get() = "https://www.youtube.com/watch?v=$id"
}

/** The parts of searching online that don't need a phone, so they can be tested on their own. */
internal object OnlineRules {
    /** What yt-dlp prints for each search hit: id, title, channel and length, separated by tabs. */
    const val TEMPLATE = "%(id)s\t%(title)s\t%(channel,uploader)s\t%(duration)s"

    private val ID = Regex("[A-Za-z0-9_-]{11}")

    /** The text to search for, or null when there is nothing to search for. */
    fun cleanQuery(text: String): String? =
        text.replace(Regex("\\s+"), " ").trim().takeIf { it.isNotEmpty() }

    fun searchTerm(query: String, count: Int = 20) = "ytsearch$count:$query"

    fun parseResults(output: String): List<OnlineResult> =
        output.lines().mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size < 4 || !ID.matches(parts[0])) return@mapNotNull null
            OnlineResult(
                id = parts[0],
                title = parts[1].trim().ifEmpty { "Unknown title" },
                artist = parts[2].trim().takeIf { it.isNotEmpty() && it != "NA" } ?: "Unknown artist",
                durationSec = parts[3].trim().toDoubleOrNull()?.toLong() ?: 0L
            )
        }.distinctBy { it.id }

    /** The first web address in what yt-dlp printed for "give me the stream address". */
    fun streamAddress(output: String): String? =
        output.lines().map { it.trim() }.firstOrNull { it.startsWith("https://") || it.startsWith("http://") }

    /** A stable negative number for the song, so it can never be mistaken for one in the library. */
    fun songId(videoId: String): Long = -((videoId.hashCode().toLong() and 0x7fffffffL) + 1)

    fun length(seconds: Long): String {
        if (seconds <= 0) return ""
        val h = seconds / 3600
        val m = seconds % 3600 / 60
        val s = seconds % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    /** yt-dlp's error output shortened to something worth showing. */
    fun explain(errors: String): String {
        val last = errors.lines().lastOrNull { it.contains("ERROR", ignoreCase = true) }
            ?: errors.lines().lastOrNull { it.isNotBlank() }
            ?: return "Something went wrong"
        val text = last.substringAfter("ERROR:").trim()
        return when {
            "Unable to download" in text || "Temporary failure" in text || "Network is unreachable" in text ->
                "Couldn't reach the internet"
            "Video unavailable" in text || "not available" in text -> "This one isn't available. Try another."
            else -> text.take(160)
        }
    }
}
