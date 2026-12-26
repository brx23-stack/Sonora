package com.sonora.player.online

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateListOf
import com.sonora.player.download.LinkDownloader
import com.sonora.player.model.Song
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Finds songs online with yt-dlp and turns a result into something the player can stream. */
object OnlineSearch {
    var query by mutableStateOf("")
    var searching by mutableStateOf(false)
        private set
    var resolving by mutableStateOf<String?>(null)
        private set
    var problem by mutableStateOf("")
        private set
    val results = mutableStateListOf<OnlineResult>()

    suspend fun search(context: Context, text: String) {
        val clean = OnlineRules.cleanQuery(text) ?: return
        if (searching) return
        searching = true
        problem = ""
        try {
            val found = withContext(Dispatchers.IO) {
                LinkDownloader.prepare(context.applicationContext)
                val request = YoutubeDLRequest(OnlineRules.searchTerm(clean))
                    .addOption("--flat-playlist")
                    .addOption("--no-warnings")
                    .addOption("--print", OnlineRules.TEMPLATE)
                    .addOption("--socket-timeout", "15")
                YoutubeDL.getInstance().execute(request, null, null).out
            }
            val parsed = OnlineRules.parseResults(found)
            results.clear()
            results.addAll(parsed)
            if (parsed.isEmpty()) problem = "Nothing found for \"$clean\""
        } catch (e: Exception) {
            problem = OnlineRules.explain(e.message.orEmpty())
        } finally {
            searching = false
        }
    }

    /** Looks up the address the audio can be streamed from. It stops working after a few hours. */
    suspend fun song(context: Context, result: OnlineResult): Song? {
        if (resolving != null) return null
        resolving = result.id
        problem = ""
        return try {
            val address = withContext(Dispatchers.IO) {
                LinkDownloader.prepare(context.applicationContext)
                val request = YoutubeDLRequest(result.pageUrl)
                    .addOption("-f", "bestaudio[ext=m4a]/bestaudio/best")
                    .addOption("-g")
                    .addOption("--no-playlist")
                    .addOption("--no-warnings")
                    .addOption("--socket-timeout", "15")
                OnlineRules.streamAddress(YoutubeDL.getInstance().execute(request, null, null).out)
            }
            if (address == null) {
                problem = "Couldn't find a stream for this one"
                null
            } else {
                Song(
                    id = OnlineRules.songId(result.id),
                    title = result.title,
                    artist = result.artist,
                    album = "Online",
                    albumId = 0L,
                    durationMs = result.durationSec * 1000,
                    uri = Uri.parse(address),
                    displayName = result.title
                )
            }
        } catch (e: Exception) {
            problem = OnlineRules.explain(e.message.orEmpty())
            null
        } finally {
            resolving = null
        }
    }
}
