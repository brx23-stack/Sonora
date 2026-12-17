package com.sonora.player.convert

/** The parts of converting that don't need a phone, so they can be tested on their own. */
internal object ConversionRules {
    /** Position in microseconds from one of FFmpeg's `-progress` lines, or null for any other line. */
    fun progressMicros(line: String): Long? =
        line.removePrefix("out_time_us=").takeIf { it.length < line.length }?.trim()?.toLongOrNull()?.takeIf { it >= 0 }

    /** FFmpeg's error output shortened to something worth showing. */
    fun explain(errors: String): String {
        val last = errors.lines().lastOrNull { it.isNotBlank() }?.trim().orEmpty()
        return when {
            "Invalid data found" in errors -> "This file can't be read as audio"
            "does not contain any stream" in errors || "Stream map" in errors -> "No audio found in this file"
            last.isEmpty() -> "The conversion failed"
            else -> last.take(200)
        }
    }
}
