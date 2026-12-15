package com.sonora.player.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sonora.player.download.DownloadJob
import com.sonora.player.download.DownloadRequest
import com.sonora.player.download.DownloadRules
import com.sonora.player.download.DownloadStatus
import com.sonora.player.download.LinkDownloader
import kotlinx.coroutines.launch

private val qualities = listOf(0 to "Best", 2160 to "4K", 1080 to "1080p", 720 to "720p", 480 to "480p")

/** Paste a link and save it as music or video. */
@Composable
internal fun DownloadScreen(link: String, onLinkChange: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var video by rememberSaveable { mutableStateOf(false) }
    var height by rememberSaveable { mutableIntStateOf(1080) }
    var playlist by rememberSaveable { mutableStateOf(false) }
    var problem by rememberSaveable { mutableStateOf("") }

    fun start() {
        val url = DownloadRules.findLink(link)
        if (url == null) {
            problem = "Paste a link that starts with http:// or https://"
            return
        }
        problem = ""
        onLinkChange("")
        scope.launch { LinkDownloader.start(context, DownloadRequest(url, video, height, playlist)) }
    }

    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = link,
                    onValueChange = onLinkChange,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                    placeholder = { Text("Paste a link (https://…)") },
                    trailingIcon = {
                        TextButton(onClick = { onLinkChange(clipboard.getText()?.text.orEmpty()) }) { Text("Paste") }
                    }
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !video, onClick = { video = false }, label = { Text("Audio (MP3)") })
                    FilterChip(selected = video, onClick = { video = true }, label = { Text("Video (MP4)") })
                }
                if (video) {
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        qualities.forEach { (value, label) ->
                            FilterChip(selected = height == value, onClick = { height = value }, label = { Text(label) })
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = playlist, onCheckedChange = { playlist = it })
                    Text("Get the whole playlist", color = Sonora.colors.text)
                }
                Button(onClick = ::start, modifier = Modifier.fillMaxWidth()) { Text("Download") }
                if (problem.isNotEmpty()) Text(problem, color = MaterialTheme.colorScheme.error)
                Text(
                    "Audio goes to Music/Sonora and video to Movies/Sonora. Only download what you are allowed to save.",
                    color = Sonora.colors.textSecondary,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
        items(LinkDownloader.jobs, key = { it.id }) { job -> JobCard(job) }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        LinkDownloader.updating -> "Updating yt-dlp…"
                        LinkDownloader.checking -> "Getting ready…"
                        else -> LinkDownloader.version?.let { "yt-dlp $it" } ?: "yt-dlp"
                    },
                    color = Sonora.colors.textSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = { scope.launch { LinkDownloader.checkForUpdate(context, asked = true) } },
                    enabled = !LinkDownloader.updating && !LinkDownloader.checking
                ) { Text("Check for update") }
            }
        }
    }
}

@Composable
private fun JobCard(job: DownloadJob) {
    val context = LocalContext.current
    Column(
        Modifier
            .fillMaxWidth()
            .background(Sonora.colors.elevated, RoundedCornerShape(14.dp))
            .padding(12.dp)
    ) {
        Text(
            job.request.url,
            color = Sonora.colors.text,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            when (job.status) {
                DownloadStatus.QUEUED -> "Waiting…"
                DownloadStatus.RUNNING -> "${(job.progress * 100).toInt()}%" +
                    if (job.total > 0) " • ${DownloadRules.size(job.downloaded)} of ${DownloadRules.size(job.total)}" else ""
                DownloadStatus.DONE ->
                    "Saved: ${job.message}" + if (job.partial) ". Some items failed." else ""
                DownloadStatus.FAILED -> job.message
                DownloadStatus.CANCELLED -> "Cancelled"
            },
            color = if (job.status == DownloadStatus.FAILED) MaterialTheme.colorScheme.error
            else Sonora.colors.textSecondary,
            style = MaterialTheme.typography.bodySmall
        )
        if (job.status == DownloadStatus.RUNNING) {
            LinearProgressIndicator(
                progress = { job.progress },
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
            )
        }
        Row {
            if (job.active) TextButton(onClick = { LinkDownloader.cancel(job) }) { Text("Cancel") }
            if (job.status == DownloadStatus.FAILED || job.status == DownloadStatus.CANCELLED || job.partial) {
                TextButton(onClick = { LinkDownloader.retry(context, job) }) { Text("Retry") }
            }
        }
    }
}

/** Asks before replacing yt-dlp, unless automatic updates are on. */
@Composable
internal fun UpdateOfferDialog() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val version = LinkDownloader.offeredUpdate ?: return
    AlertDialog(
        onDismissRequest = { scope.launch { LinkDownloader.answerUpdate(context, false) } },
        title = { Text("Update yt-dlp?") },
        text = {
            Text(
                "Version $version is available. Updating keeps downloads working when sites change. " +
                    "Sonora itself isn't changed."
            )
        },
        confirmButton = {
            TextButton(onClick = { scope.launch { LinkDownloader.answerUpdate(context, true) } }) { Text("Update") }
        },
        dismissButton = {
            TextButton(onClick = { scope.launch { LinkDownloader.answerUpdate(context, false) } }) { Text("Not now") }
        }
    )
}
