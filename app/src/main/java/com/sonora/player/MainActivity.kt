package com.sonora.player

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import com.sonora.player.download.DownloadRules
import com.sonora.player.playback.PlaybackSettings
import com.sonora.player.playback.PlayerConnection
import com.sonora.player.ui.MusicPlayerApp
import com.sonora.player.ui.MusicPlayerTheme
import com.sonora.player.ui.ThemeSettings
import com.sonora.player.widget.SonoraWidget

class MainActivity : ComponentActivity() {
    private lateinit var connection: PlayerConnection

    // Counts notification taps; the UI opens Now Playing whenever this goes up.
    private val openNowPlaying = mutableIntStateOf(0)

    // A file another app asked Sonora to play, until the UI has picked it up.
    private val openFile = mutableStateOf<Uri?>(null)

    // A link another app shared with Sonora.
    private val openLink = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Light, dark or system theme is chosen in the app; the theme also sets the system bar style.
        ThemeSettings.init(this)
        PlaybackSettings.init(this)
        enableEdgeToEdge()

        connection = PlayerConnection(this)
        connection.connect()

        // Only on a fresh start, so rotating the phone doesn't re-open the player.
        if (savedInstanceState == null) handleIntent(intent)

        setContent {
            MusicPlayerTheme {
                MusicPlayerApp(
                    connection,
                    openNowPlayingRequest = openNowPlaying.intValue,
                    openFile = openFile.value,
                    onFileOpened = { openFile.value = null },
                    openLink = openLink.value,
                    onLinkOpened = { openLink.value = null }
                )
            }
        }
    }

    // The activity is single-top: tapping the notification while Sonora is open lands here.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        // Reopening from Recents replays the old intent; don't restart that file.
        val fromHistory = (intent?.flags ?: 0) and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (intent?.action == Intent.ACTION_VIEW && !fromHistory) openFile.value = intent.data
        if (intent?.action == Intent.ACTION_SEND && !fromHistory) {
            openLink.value = DownloadRules.findLink(intent.getStringExtra(Intent.EXTRA_TEXT))
        }
        if (intent?.getBooleanExtra(EXTRA_OPEN_NOW_PLAYING, false) == true) {
            openNowPlaying.intValue++
        }
    }

    // Playlists and favourites may have changed while the app was open.
    override fun onStop() {
        super.onStop()
        SonoraWidget.redraw(this)
    }

    override fun onDestroy() {
        connection.release()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_OPEN_NOW_PLAYING = "com.sonora.player.OPEN_NOW_PLAYING"
    }
}
