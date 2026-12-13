package com.sonora.player.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * "8D audio": the sound slowly circles the listener's head (for headphones).
 *
 * Four cues follow one rotating angle: the far ear gets quieter, hears the sound slightly later,
 * and the sound gets a little duller and softer when it is "behind". A faint echo adds space.
 * Plain Kotlin on 16-bit samples, so it can be tested on its own. Not thread safe.
 */
internal class EightDEffect(private val sampleRate: Int) {
    private var angle = 0.0
    private var mix = 0f // 0 = original sound, 1 = full effect; moves gradually to avoid clicks
    private var lowPass = 0f

    private val delay = FloatArray((sampleRate * MAX_EAR_DELAY_S).toInt() + 2)
    private var delayPos = 0
    private val echo = FloatArray((sampleRate * ECHO_S).toInt().coerceAtLeast(1))
    private var echoPos = 0

    private val mixStep = 1f / (sampleRate * FADE_S)
    private val out = ShortArray(2)

    /** True while the effect is off and fully faded out, so samples can be copied unchanged. */
    fun isIdle(enabled: Boolean): Boolean = !enabled && mix == 0f

    /** Processes one stereo frame. The returned array is reused by the next call. */
    fun process(left: Short, right: Short, enabled: Boolean, rotationSeconds: Int): ShortArray {
        mix = if (enabled) minOf(1f, mix + mixStep) else maxOf(0f, mix - mixStep)
        angle += 2 * PI / (rotationSeconds.coerceAtLeast(1) * sampleRate)
        if (angle >= 2 * PI) angle -= 2 * PI

        val pan = sin(angle).toFloat() // -1 = left, 1 = right
        val behind = maxOf(0f, -cos(angle).toFloat())

        var source = (left + right) * 0.5f
        lowPass += 0.35f * (source - lowPass)
        source += (lowPass - source) * behind * 0.7f
        source *= 1f - 0.2f * behind

        delay[delayPos] = source
        val lag = sampleRate * MAX_EAR_DELAY_S * kotlin.math.abs(pan)
        val late = delayed(lag)
        delayPos = (delayPos + 1) % delay.size

        val position = (pan * WIDTH + 1f) * (PI.toFloat() / 4f) // equal-power panning
        val gainLeft = cos(position) * LEVEL
        val gainRight = sin(position) * LEVEL

        val tail = echo[echoPos]
        echo[echoPos] = source + tail * 0.3f
        echoPos = (echoPos + 1) % echo.size

        val wetLeft = (if (pan > 0f) late else source) * gainLeft + tail * ECHO_LEVEL
        val wetRight = (if (pan < 0f) late else source) * gainRight + tail * ECHO_LEVEL

        out[0] = clip(left + (wetLeft - left) * mix)
        out[1] = clip(right + (wetRight - right) * mix)
        return out
    }

    /** Clears the delay and echo, e.g. after a seek. The rotation carries on. */
    fun flush() {
        delay.fill(0f)
        echo.fill(0f)
        lowPass = 0f
    }

    /** The source [lag] samples ago, interpolated so a moving delay stays smooth. */
    private fun delayed(lag: Float): Float {
        val whole = lag.toInt()
        val part = lag - whole
        val a = delay[(delayPos - whole + delay.size) % delay.size]
        val b = delay[(delayPos - whole - 1 + delay.size * 2) % delay.size]
        return a + (b - a) * part
    }

    private fun clip(value: Float): Short = value.coerceIn(-32768f, 32767f).toInt().toShort()

    private companion object {
        const val MAX_EAR_DELAY_S = 0.0006f
        const val ECHO_S = 0.045f
        const val ECHO_LEVEL = 0.12f
        const val FADE_S = 0.3f
        const val WIDTH = 0.92f // the far ear never goes completely silent
        val LEVEL = sqrt(2f) * 0.85f
    }
}
