package com.sonora.player.playback

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.extractor.metadata.id3.InternalFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame

/** Reads the ReplayGain tag of whatever a player is playing. */
internal object ReplayGain {
    /** The volume (0..1) that this player's current song should play at. */
    fun volume(player: Player): Float {
        if (!PlaybackSettings.replayGainEnabled) return 1f
        for (group in player.currentTracks.groups) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until group.length) {
                val metadata = group.getTrackFormat(i).metadata ?: continue
                for (j in 0 until metadata.length()) {
                    val db = when (val entry = metadata.get(j)) {
                        // MP3 (ID3 TXXX frames)
                        is TextInformationFrame -> entry.description?.let { name ->
                            entry.values.firstOrNull()?.let { ReplayGainTags.gainDb(name, it) }
                        }
                        // M4A (iTunes free-form atoms)
                        is InternalFrame -> ReplayGainTags.gainDb(entry.description, entry.text)
                        // FLAC, OGG and Opus comments print as "VC: NAME=value"
                        else -> entry.toString().takeIf { it.startsWith("VC: ") }?.removePrefix("VC: ")
                            ?.let { ReplayGainTags.gainDb(it.substringBefore('='), it.substringAfter('=', "")) }
                    }
                    if (db != null) return ReplayGainTags.volumeFor(db)
                }
            }
        }
        return 1f
    }
}
