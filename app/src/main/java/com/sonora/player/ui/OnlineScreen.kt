package com.sonora.player.ui

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sonora.player.download.DownloadRequest
import com.sonora.player.download.LinkDownloader
import com.sonora.player.model.Song
import com.sonora.player.online.OnlineResult
import com.sonora.player.online.OnlineRules
import com.sonora.player.online.OnlineSearch
import kotlinx.coroutines.launch

/** Search for a song online, play it right away, or save it to the phone. */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun OnlineScreen(onPlay: (Song) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current

    fun search() {
        keyboard?.hide()
        scope.launch { OnlineSearch.search(context, OnlineSearch.query) }
    }

    fun play(result: OnlineResult) {
        scope.launch { OnlineSearch.song(context, result)?.let(onPlay) }
    }

    fun save(result: OnlineResult) {
        scope.launch { LinkDownloader.start(context, DownloadRequest(result.pageUrl, false, 0, false)) }
        Toast.makeText(context, "Saving \"${result.title}\". Progress is in the Download tab.", Toast.LENGTH_SHORT).show()
    }

    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = OnlineSearch.query,
                    onValueChange = { OnlineSearch.query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                    placeholder = { Text("Search songs online") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { search() }),
                    trailingIcon = { TextButton(onClick = { search() }, enabled = !OnlineSearch.searching) { Text("Search") } }
                )
                if (OnlineSearch.searching || OnlineSearch.resolving != null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                if (OnlineSearch.problem.isNotEmpty()) {
                    Text(OnlineSearch.problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                }
                if (OnlineSearch.results.isEmpty() && !OnlineSearch.searching && OnlineSearch.problem.isEmpty()) {
                    Text(
                        "Songs play straight from the internet and aren't added to your library unless you press Save. " +
                            "Only save what you are allowed to keep.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }
        items(OnlineSearch.results, key = { it.id }) { result ->
            Row(
                Modifier.fillMaxWidth().clickable(enabled = OnlineSearch.resolving == null) { play(result) }.padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(result.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                    val length = OnlineRules.length(result.durationSec)
                    Text(
                        if (length.isEmpty()) result.artist else "${result.artist} • $length",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                TextButton(onClick = { save(result) }) { Text("Save") }
            }
        }
    }
}
