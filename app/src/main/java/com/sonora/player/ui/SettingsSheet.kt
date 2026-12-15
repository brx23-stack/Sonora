package com.sonora.player.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sonora.player.download.LinkDownloader
import com.sonora.player.playback.PlaybackSettings
import kotlin.math.roundToInt

/**
 * Settings sheet (same style as the equalizer sheet).
 *
 * Playback transitions are explicit here: gapless playback is the always-on baseline, and crossfade
 * is an optional mode that takes priority for the transitions it can handle.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsSheet(
    onDismiss: () -> Unit,
    onExport: () -> Unit,
    onImport: () -> Unit,
    canBackUp: Boolean
) {
    val context = LocalContext.current
    val enabled = PlaybackSettings.crossfadeEnabled
    val seconds = PlaybackSettings.crossfadeSeconds
    // The slider moves freely while dragging and saves once, when the finger lifts.
    var draft by remember { mutableFloatStateOf(seconds.toFloat()) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Sonora.colors.elevated
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp)
        ) {
            Text(
                "Settings",
                color = Sonora.colors.text,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )

            Spacer(Modifier.height(20.dp))
            Text(
                "Playback transitions",
                color = Sonora.colors.accent,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold
            )

            // Gapless: always on, shown so the behaviour is explicit.
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    Icons.Default.Check,
                    contentDescription = "Always on",
                    tint = Sonora.colors.accent,
                    modifier = Modifier.padding(top = 2.dp)
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "Gapless playback",
                        color = Sonora.colors.text,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        "Always on. Tracks in the queue play back to back with no added silence when the files allow it (MP3 with encoder info, AAC/M4A, FLAC, Opus, WAV).",
                        color = Sonora.colors.textSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            // Crossfade toggle.
            Spacer(Modifier.height(20.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        "Crossfade",
                        color = Sonora.colors.text,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        if (enabled) {
                            "On. The end of each track fades out while the next one fades in."
                        } else {
                            "Off. Gapless playback is used between tracks."
                        },
                        color = Sonora.colors.textSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = { PlaybackSettings.setCrossfadeEnabled(context, it) },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Sonora.colors.onAccent,
                        checkedTrackColor = Sonora.colors.accentFill
                    ),
                    modifier = Modifier.semantics { contentDescription = "Crossfade on or off" }
                )
            }

            if (enabled) {
                Spacer(Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Crossfade length",
                        color = Sonora.colors.text,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        "${draft.roundToInt()} s",
                        color = Sonora.colors.accent,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
                Slider(
                    value = draft,
                    onValueChange = { draft = it },
                    onValueChangeFinished = {
                        PlaybackSettings.setCrossfadeSeconds(context, draft.roundToInt())
                    },
                    valueRange = PlaybackSettings.MIN_CROSSFADE_SECONDS.toFloat()..
                        PlaybackSettings.MAX_CROSSFADE_SECONDS.toFloat(),
                    steps = PlaybackSettings.MAX_CROSSFADE_SECONDS - PlaybackSettings.MIN_CROSSFADE_SECONDS - 1,
                    colors = SliderDefaults.colors(
                        thumbColor = Sonora.colors.accent,
                        activeTrackColor = Sonora.colors.accent,
                        inactiveTrackColor = Sonora.colors.inactive
                    ),
                    modifier = Modifier.semantics { contentDescription = "Crossfade length in seconds" }
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("1 s", color = Sonora.colors.textSecondary, style = MaterialTheme.typography.labelSmall)
                    Text("12 s", color = Sonora.colors.textSecondary, style = MaterialTheme.typography.labelSmall)
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    "Crossfade takes priority over gapless for the transitions it can handle. Repeat one, the last track of the queue, very short tracks and tracks that aren't ready in time stay gapless. Skipping or seeking cancels the fade.",
                    color = Sonora.colors.textSecondary,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            // ReplayGain.
            Spacer(Modifier.height(24.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Even out volume", color = Sonora.colors.text, style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Turns loud songs down using their ReplayGain tags. Songs without tags don't change.",
                        color = Sonora.colors.textSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(
                    checked = PlaybackSettings.replayGainEnabled,
                    onCheckedChange = { PlaybackSettings.setReplayGainEnabled(context, it) },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Sonora.colors.onAccent,
                        checkedTrackColor = Sonora.colors.accentFill
                    ),
                    modifier = Modifier.semantics { contentDescription = "Even out volume on or off" }
                )
            }

            // 8D audio.
            Spacer(Modifier.height(24.dp))
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("8D audio", color = Sonora.colors.text, style = MaterialTheme.typography.titleMedium)
                    Text(
                        "The sound circles around your head. Use headphones. Crossfade pauses while this is on.",
                        color = Sonora.colors.textSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(
                    checked = PlaybackSettings.eightDEnabled,
                    onCheckedChange = { PlaybackSettings.setEightDEnabled(context, it) },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Sonora.colors.onAccent,
                        checkedTrackColor = Sonora.colors.accentFill
                    ),
                    modifier = Modifier.semantics { contentDescription = "8D audio on or off" }
                )
            }
            if (PlaybackSettings.eightDEnabled) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "One circle every ${PlaybackSettings.eightDSeconds} s",
                    color = Sonora.colors.text,
                    style = MaterialTheme.typography.bodyMedium
                )
                Slider(
                    value = PlaybackSettings.eightDSeconds.toFloat(),
                    onValueChange = { PlaybackSettings.setEightDSeconds(context, it.roundToInt()) },
                    valueRange = PlaybackSettings.MIN_EIGHT_D_SECONDS.toFloat()..
                        PlaybackSettings.MAX_EIGHT_D_SECONDS.toFloat(),
                    steps = PlaybackSettings.MAX_EIGHT_D_SECONDS - PlaybackSettings.MIN_EIGHT_D_SECONDS - 1,
                    colors = SliderDefaults.colors(
                        thumbColor = Sonora.colors.accent,
                        activeTrackColor = Sonora.colors.accent,
                        inactiveTrackColor = Sonora.colors.inactive
                    ),
                    modifier = Modifier.semantics { contentDescription = "Seconds for one 8D circle" }
                )
            }

            // Backup.
            Spacer(Modifier.height(24.dp))
            Text(
                "Playlist backup",
                color = Sonora.colors.accent,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "Save playlists, favourites and play counts to a file. Restoring adds them to what you have. Music files are not included.",
                color = Sonora.colors.textSecondary,
                style = MaterialTheme.typography.bodySmall
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onExport, enabled = canBackUp) { Text("Back up") }
                OutlinedButton(onClick = onImport, enabled = canBackUp) { Text("Restore") }
            }

            // Downloader.
            Spacer(Modifier.height(24.dp))
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Update yt-dlp automatically", color = Sonora.colors.text, style = MaterialTheme.typography.titleMedium)
                    Text(
                        "When off, Sonora asks before updating. It looks once a day, and only after you have downloaded something.",
                        color = Sonora.colors.textSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(
                    checked = LinkDownloader.autoUpdate,
                    onCheckedChange = { LinkDownloader.setAutoUpdate(context, it) },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Sonora.colors.onAccent,
                        checkedTrackColor = Sonora.colors.accentFill
                    ),
                    modifier = Modifier.semantics { contentDescription = "Update yt-dlp automatically on or off" }
                )
            }

            AboutSection()
        }
    }
}
