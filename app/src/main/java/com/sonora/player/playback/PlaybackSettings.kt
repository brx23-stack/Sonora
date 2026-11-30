package com.sonora.player.playback

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Transition settings, shared by the Settings screen and the playback service (same process).
 *
 * Gapless playback is not a setting: ExoPlayer joins consecutive tracks without silence whenever
 * the files allow it. Crossfade is the optional mode on top: while it is on, it takes priority for
 * the transitions it can handle, and everything else stays gapless.
 */
object PlaybackSettings {
    const val MIN_CROSSFADE_SECONDS = 1
    const val MAX_CROSSFADE_SECONDS = 12
    private const val DEFAULT_CROSSFADE_SECONDS = 5

    private const val PREFS = "sonora_playback"
    private const val KEY_CROSSFADE = "crossfade"
    private const val KEY_SECONDS = "crossfade_seconds"

    var crossfadeEnabled by mutableStateOf(false)
        private set

    var crossfadeSeconds by mutableIntStateOf(DEFAULT_CROSSFADE_SECONDS)
        private set

    /** Loads the saved values. Safe to call more than once. */
    fun init(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        crossfadeEnabled = prefs.getBoolean(KEY_CROSSFADE, false)
        crossfadeSeconds = prefs.getInt(KEY_SECONDS, DEFAULT_CROSSFADE_SECONDS)
            .coerceIn(MIN_CROSSFADE_SECONDS, MAX_CROSSFADE_SECONDS)
    }

    fun setCrossfadeEnabled(context: Context, enabled: Boolean) {
        crossfadeEnabled = enabled
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_CROSSFADE, enabled).apply()
    }

    fun setCrossfadeSeconds(context: Context, seconds: Int) {
        val value = seconds.coerceIn(MIN_CROSSFADE_SECONDS, MAX_CROSSFADE_SECONDS)
        crossfadeSeconds = value
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY_SECONDS, value).apply()
    }
}
