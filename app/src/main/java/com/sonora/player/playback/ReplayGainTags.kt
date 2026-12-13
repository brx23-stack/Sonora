package com.sonora.player.playback

import kotlin.math.pow

/** The maths and tag names for ReplayGain. Plain Kotlin, so it can be tested on its own. */
internal object ReplayGainTags {
    private val NUMBER = Regex("[-+]?\\d+(\\.\\d+)?")

    /**
     * Gain in dB from one tag, or null if the tag isn't a track gain.
     * R128_TRACK_GAIN (Opus) is in 1/256 dB and aims 5 dB lower than ReplayGain.
     */
    fun gainDb(name: String, value: String): Float? {
        val number = NUMBER.find(value)?.value?.toFloatOrNull() ?: return null
        return when {
            name.equals("REPLAYGAIN_TRACK_GAIN", ignoreCase = true) -> number
            name.equals("R128_TRACK_GAIN", ignoreCase = true) -> number / 256f + 5f
            else -> null
        }
    }

    /** Player volume for a gain. Volume can't go above 1, so songs are only ever turned down. */
    fun volumeFor(db: Float): Float = 10f.pow(db / 20f).coerceIn(0.05f, 1f)
}
