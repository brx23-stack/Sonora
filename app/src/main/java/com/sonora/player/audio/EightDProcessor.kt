package com.sonora.player.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import com.sonora.player.playback.PlaybackSettings
import java.nio.ByteBuffer

/**
 * Puts [EightDEffect] into the player's audio pipeline. It is always in the chain, so switching
 * 8D on or off works in the middle of a song. Mono is turned into stereo so it can move too.
 */
internal class EightDProcessor : BaseAudioProcessor() {
    private var effect: EightDEffect? = null
    private var channels = 2

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || inputAudioFormat.channelCount !in 1..2) {
            return AudioProcessor.AudioFormat.NOT_SET // leave other formats alone
        }
        return AudioProcessor.AudioFormat(inputAudioFormat.sampleRate, 2, C.ENCODING_PCM_16BIT)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val frames = inputBuffer.remaining() / (2 * channels)
        if (frames == 0) return
        val output = replaceOutputBuffer(frames * 4)
        val enabled = PlaybackSettings.eightDEnabled
        val seconds = PlaybackSettings.eightDSeconds
        val fx = effect
        repeat(frames) {
            val left = inputBuffer.short
            val right = if (channels == 2) inputBuffer.short else left
            if (fx == null || fx.isIdle(enabled)) {
                output.putShort(left)
                output.putShort(right)
            } else {
                val result = fx.process(left, right, enabled, seconds)
                output.putShort(result[0])
                output.putShort(result[1])
            }
        }
        output.flip()
    }

    override fun onFlush() {
        if (inputAudioFormat == AudioProcessor.AudioFormat.NOT_SET) return
        channels = inputAudioFormat.channelCount
        val rate = inputAudioFormat.sampleRate
        if (rate != effectRate) {
            effect = EightDEffect(rate)
            effectRate = rate
        } else {
            effect?.flush()
        }
    }

    override fun onReset() {
        effect = null
        effectRate = 0
    }

    private var effectRate = 0
}
