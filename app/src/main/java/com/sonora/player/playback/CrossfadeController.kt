package com.sonora.player.playback

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Crossfade between consecutive tracks, built around the one main player.
 *
 * The main player (the one the MediaSession, queue, shuffle, repeat, notification and equalizer
 * already use) keeps owning playback. A small second player exists only to play the *start of the
 * next track* during a transition, and is idle the rest of the time:
 *
 * 1. ARMED: a few seconds before the end, the helper loads the next queue item (respecting
 *    shuffle and repeat) and waits, paused.
 * 2. FADING: when the remaining time equals the crossfade length, the helper starts the next track
 *    while the main player keeps playing the current one. Equal-power curves fade the current
 *    track out and the next one in, so both are audible together.
 * 3. RESYNC: the main player reaches the end of the track and moves on to the next item exactly as
 *    it always does (gapless). It stays muted, seeks to where the helper is, and waits until the two
 *    are within a few milliseconds of each other.
 * 4. HANDOFF: a short linear overlap moves the sound from the helper back to the main player, and
 *    the helper stops. From here on it is normal single-player playback again.
 *
 * Anything unexpected (pause, audio-focus loss, skip, seek, queue change, setting turned off)
 * cancels the transition, restores full volume and leaves the rest to normal gapless playback.
 * Transitions that can't be crossfaded (Repeat one, last track, very short tracks, next track not
 * ready) simply stay gapless.
 *
 * Everything runs on the main thread.
 */
class CrossfadeController(private val context: Context, private val player: ExoPlayer) {
    private enum class Phase { IDLE, ARMED, FADING, RESYNC, HANDOFF }

    private val handler = Handler(Looper.getMainLooper())
    private val tickRunnable = Runnable { tick() }

    private var helper: ExoPlayer? = null
    private var helperEffects: EqualizerController? = null

    private var phase = Phase.IDLE
    private var armedFor: String? = null
    private var finishedKey: String? = null
    private var expectedNextId: String? = null
    private var fadeMs = 0L

    private var seekPending = false
    private var latencyMs = INITIAL_LATENCY_MS
    private var attempts = 0
    private var readySince = 0L
    private var phaseStartedAt = 0L

    private val listener = object : Player.Listener {
        // A new song's tags have been read: set its ReplayGain volume straight away.
        override fun onTracksChanged(tracks: Tracks) {
            if (phase == Phase.IDLE || phase == Phase.ARMED) applyGain()
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            when (phase) {
                Phase.ARMED -> disarm()
                Phase.FADING, Phase.RESYNC, Phase.HANDOFF -> abort(blockCurrent = false)
                Phase.IDLE -> Unit
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying && (phase == Phase.IDLE || phase == Phase.ARMED)) schedule(100L)
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            finishedKey = null
            when (phase) {
                Phase.FADING ->
                    if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO &&
                        mediaItem?.mediaId == expectedNextId
                    ) {
                        beginResync()
                    } else {
                        abort(blockCurrent = false)
                    }
                Phase.RESYNC, Phase.HANDOFF -> abort(blockCurrent = false)
                Phase.ARMED -> disarm()
                Phase.IDLE -> Unit
            }
            if (phase == Phase.IDLE && player.isPlaying) schedule(100L)
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady) return
            when (phase) {
                Phase.FADING -> abort(blockCurrent = true)
                Phase.RESYNC, Phase.HANDOFF -> abort(blockCurrent = false)
                Phase.ARMED -> disarm()
                Phase.IDLE -> Unit
            }
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            if (reason != Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) return
            when (phase) {
                Phase.ARMED -> disarm()
                Phase.FADING, Phase.RESYNC, Phase.HANDOFF -> abort(blockCurrent = false)
                Phase.IDLE -> Unit
            }
        }
    }

    init {
        player.addListener(listener)
        if (player.isPlaying) schedule(200L)
    }

    // ------------------------------------------------------------------------------------------
    // Polling loop
    // ------------------------------------------------------------------------------------------

    private fun schedule(delayMs: Long) {
        handler.removeCallbacks(tickRunnable)
        handler.postDelayed(tickRunnable, delayMs)
    }

    private fun tick() {
        when (phase) {
            Phase.IDLE, Phase.ARMED -> tickWaiting()
            Phase.FADING -> tickFading()
            Phase.RESYNC -> tickResync()
            Phase.HANDOFF -> tickHandoff()
        }
    }

    private fun tickWaiting() {
        // Safety net: the music must never stay muted outside a transition.
        applyGain()

        // Paused or buffering: stop polling; onIsPlayingChanged starts it again.
        if (!player.isPlaying) {
            if (phase == Phase.ARMED) disarm()
            return
        }
        // The hand-over timing assumes normal speed, and the second player has no 8D effect,
        // so both of those use plain gapless playback.
        if (!PlaybackSettings.crossfadeEnabled || PlaybackSettings.eightDEnabled ||
            player.playbackParameters.speed != 1f
        ) {
            if (phase == Phase.ARMED) disarm()
            schedule(IDLE_POLL_MS)
            return
        }

        val current = player.currentMediaItem
        val duration = player.duration
        val nextIndex = player.nextMediaItemIndex
        if (current == null || duration == C.TIME_UNSET || duration <= 0L ||
            player.repeatMode == Player.REPEAT_MODE_ONE ||
            nextIndex == C.INDEX_UNSET || nextIndex == player.currentMediaItemIndex
        ) {
            if (phase == Phase.ARMED) disarm()
            schedule(IDLE_POLL_MS)
            return
        }

        val key = "${player.currentMediaItemIndex}:${current.mediaId}"
        if (phase == Phase.ARMED && armedFor != key) disarm()
        if (key == finishedKey) {
            schedule(IDLE_POLL_MS)
            return
        }

        val fade = effectiveFadeMs(duration)
        if (fade < MIN_FADE_MS) {
            schedule(IDLE_POLL_MS)
            return
        }
        val remaining = duration - player.currentPosition

        if (phase == Phase.IDLE) {
            if (remaining > fade + ARM_LEAD_MS) {
                schedule((remaining - fade - ARM_LEAD_MS).coerceIn(50L, IDLE_POLL_MS))
                return
            }
            arm(nextIndex, key)
        }

        // ARMED
        if (remaining <= fade) {
            val ready = helper?.playbackState == Player.STATE_READY
            if (remaining < fade * 7 / 10 || !ready) {
                // Too late, or the next track isn't ready: leave this transition to gapless playback.
                finishedKey = key
                disarm()
                schedule(IDLE_POLL_MS)
                return
            }
            startFade(fade)
            return
        }
        schedule((remaining - fade - 20L).coerceIn(20L, 250L))
    }

    // ------------------------------------------------------------------------------------------
    // Phases
    // ------------------------------------------------------------------------------------------

    private fun arm(nextIndex: Int, key: String) {
        val h = ensureHelper()
        helperEffects?.refresh() // pick up equalizer changes made since the last transition
        val next = player.getMediaItemAt(nextIndex)
        h.volume = 0f
        h.setMediaItem(next)
        h.playWhenReady = false
        h.prepare()
        armedFor = key
        expectedNextId = next.mediaId
        phase = Phase.ARMED
    }

    private fun startFade(fade: Long) {
        val h = helper
        if (h == null) {
            disarm()
            return
        }
        fadeMs = fade
        h.volume = 0f
        h.playWhenReady = true
        phase = Phase.FADING
        phaseStartedAt = SystemClock.uptimeMillis()
        tickFading()
    }

    private fun tickFading() {
        val duration = player.duration
        if (!player.playWhenReady || !PlaybackSettings.crossfadeEnabled || PlaybackSettings.eightDEnabled ||
            duration == C.TIME_UNSET
        ) {
            abort(blockCurrent = true)
            return
        }
        val remaining = duration - player.currentPosition
        if (remaining > fadeMs + SEEK_TOLERANCE_MS) {
            // The user seeked back: forget this transition.
            abort(blockCurrent = true)
            return
        }
        // Equal-power curves keep the loudness steady while the two tracks overlap.
        val progress = (1f - remaining.toFloat() / fadeMs).coerceIn(0f, 1f)
        player.volume = cos(progress * HALF_PI) * ReplayGain.volume(player)
        helper?.let { it.volume = sin(progress * HALF_PI) * ReplayGain.volume(it) }
        schedule(FRAME_MS)
    }

    private fun beginResync() {
        phase = Phase.RESYNC
        player.volume = 0f
        helper?.let { it.volume = ReplayGain.volume(it) }
        seekPending = true
        attempts = 0
        latencyMs = INITIAL_LATENCY_MS
        readySince = 0L
        phaseStartedAt = SystemClock.uptimeMillis()
        schedule(0L)
    }

    private fun tickResync() {
        val h = helper
        if (h == null || !player.playWhenReady || player.currentMediaItem?.mediaId != expectedNextId) {
            abort(blockCurrent = false)
            return
        }
        val now = SystemClock.uptimeMillis()
        player.volume = 0f

        if (seekPending) {
            seekPending = false
            player.seekTo((h.currentPosition + latencyMs).coerceAtLeast(0L))
            readySince = 0L
            schedule(FRAME_MS)
            return
        }
        if (player.playbackState != Player.STATE_READY || !player.isPlaying) {
            readySince = 0L
            if (now - phaseStartedAt > RESYNC_TIMEOUT_MS) startHandoff() else schedule(FRAME_MS)
            return
        }
        if (readySince == 0L) readySince = now
        if (now - readySince < SETTLE_MS) {
            schedule(FRAME_MS)
            return
        }
        // Positive drift: the main player is ahead of the helper. Adjust and try again (a few times).
        val drift = player.currentPosition - h.currentPosition
        if (abs(drift) <= DRIFT_OK_MS || attempts >= MAX_ATTEMPTS) {
            startHandoff()
            return
        }
        attempts++
        latencyMs = (latencyMs - drift).coerceIn(0L, 800L)
        seekPending = true
        schedule(0L)
    }

    private fun startHandoff() {
        phase = Phase.HANDOFF
        phaseStartedAt = SystemClock.uptimeMillis()
        tickHandoff()
    }

    private fun tickHandoff() {
        val h = helper
        if (h == null || !player.playWhenReady || player.currentMediaItem?.mediaId != expectedNextId) {
            abort(blockCurrent = false)
            return
        }
        // Both are playing nearly the same audio now, so a plain linear overlap keeps it level.
        val t = ((SystemClock.uptimeMillis() - phaseStartedAt).toFloat() / HANDOFF_MS).coerceIn(0f, 1f)
        player.volume = t * ReplayGain.volume(player)
        h.volume = (1f - t) * ReplayGain.volume(h)
        if (t >= 1f) finish() else schedule(FRAME_MS)
    }

    private fun finish() {
        stopHelper()
        phase = Phase.IDLE
        applyGain()
        armedFor = null
        expectedNextId = null
        schedule(100L)
    }

    /** Cancels a running transition and restores normal playback. */
    private fun abort(blockCurrent: Boolean) {
        val key = "${player.currentMediaItemIndex}:${player.currentMediaItem?.mediaId}"
        stopHelper()
        phase = Phase.IDLE
        applyGain()
        armedFor = null
        expectedNextId = null
        if (blockCurrent) finishedKey = key
        if (player.isPlaying) schedule(IDLE_POLL_MS)
    }

    private fun applyGain() {
        val volume = ReplayGain.volume(player)
        if (player.volume != volume) player.volume = volume
    }

    private fun disarm() {
        stopHelper()
        phase = Phase.IDLE
        armedFor = null
        expectedNextId = null
    }

    private fun stopHelper() {
        helper?.let {
            it.volume = 0f
            it.stop()
            it.clearMediaItems()
        }
    }

    // ------------------------------------------------------------------------------------------
    // Helper player
    // ------------------------------------------------------------------------------------------

    /**
     * Created on first use. It does not take audio focus (the main player owns it) and uses its own
     * audio session, which gets the same equalizer and bass boost settings as the main player.
     */
    private fun ensureHelper(): ExoPlayer {
        helper?.let { return it }
        val attributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        val h = ExoPlayer.Builder(context)
            .setAudioAttributes(attributes, /* handleAudioFocus = */ false)
            .setHandleAudioBecomingNoisy(false)
            .build()
        val sessionId = context.getSystemService(AudioManager::class.java)?.generateAudioSessionId() ?: -1
        if (sessionId > 0) h.setAudioSessionId(sessionId)
        h.volume = 0f
        helperEffects = EqualizerController(context, h)
        helper = h
        return h
    }

    private fun effectiveFadeMs(durationMs: Long): Long =
        minOf(PlaybackSettings.crossfadeSeconds * 1000L, durationMs / 3L)

    fun release() {
        handler.removeCallbacks(tickRunnable)
        player.removeListener(listener)
        try {
            player.volume = 1f
        } catch (e: Exception) {
            // Player already gone.
        }
        helperEffects?.release()
        helperEffects = null
        helper?.release()
        helper = null
        phase = Phase.IDLE
    }

    private companion object {
        const val MIN_FADE_MS = 1000L
        const val ARM_LEAD_MS = 4000L
        const val IDLE_POLL_MS = 1000L
        const val FRAME_MS = 40L
        const val HANDOFF_MS = 250L
        const val SETTLE_MS = 150L
        const val DRIFT_OK_MS = 30L
        const val MAX_ATTEMPTS = 3
        const val INITIAL_LATENCY_MS = 100L
        const val RESYNC_TIMEOUT_MS = 3000L
        const val SEEK_TOLERANCE_MS = 1500L
        val HALF_PI = (PI / 2.0).toFloat()
    }
}
