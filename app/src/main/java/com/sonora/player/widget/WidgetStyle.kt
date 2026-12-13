package com.sonora.player.widget

import kotlin.math.pow

/** Colour and size rules for the widget. Plain Kotlin, so it can be tested on its own. */
internal object WidgetStyle {
    /** Height (dp) from which there is room for the shortcuts row under the player. */
    const val SHORTCUTS_MIN_HEIGHT = 165

    /** Darkens a colour until white text on it is easy to read (contrast of at least 4.5 to 1). */
    fun darkenForWhiteText(color: Int): Int {
        var r = (color shr 16) and 0xFF
        var g = (color shr 8) and 0xFF
        var b = color and 0xFF
        while (contrastWithWhite(r, g, b) < 5.0) {
            r = r * 9 / 10
            g = g * 9 / 10
            b = b * 9 / 10
        }
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun contrastWithWhite(r: Int, g: Int, b: Int): Double {
        fun linear(channel: Int): Double {
            val c = channel / 255.0
            return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        val luminance = 0.2126 * linear(r) + 0.7152 * linear(g) + 0.0722 * linear(b)
        return 1.05 / (luminance + 0.05)
    }

    /** A height of 0 means the launcher didn't say; assume the default size. */
    fun showShortcuts(heightDp: Int): Boolean = heightDp == 0 || heightDp >= SHORTCUTS_MIN_HEIGHT
}
