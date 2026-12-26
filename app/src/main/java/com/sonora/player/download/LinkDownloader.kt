package com.sonora.player.download

import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate

enum class DownloadStatus { QUEUED, RUNNING, DONE, FAILED, CANCELLED }

data class DownloadRequest(val url: String, val video: Boolean, val maxHeight: Int, val playlist: Boolean)

class DownloadJob(val id: Long, val request: DownloadRequest) {
    var status by mutableStateOf(DownloadStatus.QUEUED)
    var progress by mutableFloatStateOf(0f)

    /** Bytes saved so far and the size of the part being fetched (0 while unknown). */
    var downloaded by mutableLongStateOf(0L)
    var total by mutableLongStateOf(0L)

    /** Where it was saved, or why it failed. */
    var message by mutableStateOf("")

    /** True when some items of a playlist failed. */
    var partial by mutableStateOf(false)

    val active get() = status == DownloadStatus.QUEUED || status == DownloadStatus.RUNNING
}

/**
 * Downloads from a link with yt-dlp, one at a time. Lives as long as the app process;
 * [DownloadService] keeps that process alive while something is downloading.
 */
object LinkDownloader {
    private const val PREFS = "sonora_downloads"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val gate = Semaphore(1)
    private var nextId = 0L
    private var ready = false

    val jobs = mutableStateListOf<DownloadJob>()

    /** Increases when a download finishes, so the library is scanned again. */
    var completedCount by mutableIntStateOf(0)
        private set

    var version by mutableStateOf<String?>(null)
        private set
    var updating by mutableStateOf(false)
        private set

    var checking by mutableStateOf(false)
        private set

    /** A newer yt-dlp that is waiting for the user's answer. */
    var offeredUpdate by mutableStateOf<String?>(null)
        private set

    /** A download that starts once that question is answered. */
    private var held: DownloadRequest? = null

    var autoUpdate by mutableStateOf(false)
        private set

    fun init(context: Context) {
        autoUpdate = prefs(context).getBoolean("autoUpdate", false)
    }

    fun setAutoUpdate(context: Context, on: Boolean) {
        autoUpdate = on
        prefs(context).edit().putBoolean("autoUpdate", on).apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    val busy get() = updating || jobs.any { it.active }

    @Synchronized
    internal fun prepare(context: Context) {
        if (ready) return
        YoutubeDL.getInstance().init(context)
        FFmpeg.getInstance().init(context)
        ready = true
    }

    private fun installedVersion(context: Context): String? {
        prepare(context)
        val request = YoutubeDLRequest(emptyList<String>()).addOption("--version")
        return YoutubeDL.getInstance().execute(request, null, null).out.trim().ifEmpty { null }
    }

    /** The newest release, read from where GitHub's "latest" page redirects to. */
    private fun latestVersion(): String {
        val connection = URL("https://github.com/yt-dlp/yt-dlp/releases/latest").openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.requestMethod = "HEAD"
        connection.connectTimeout = 15_000
        connection.readTimeout = 15_000
        try {
            connection.responseCode
            val tag = connection.getHeaderField("Location").orEmpty().substringAfterLast('/')
            check(tag.isNotEmpty() && tag.all { it.isDigit() || it == '.' })
            return tag
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Looks for a newer yt-dlp. With automatic updates on it is installed; otherwise it is offered
     * to the user. Unless [asked], this happens at most once a day.
     */
    suspend fun checkForUpdate(context: Context, asked: Boolean = false) {
        val app = context.applicationContext
        val today = LocalDate.now().toString()
        if (!asked && prefs(app).getString("checked", null) == today) return
        checking = true
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val installed = installedVersion(app)
                installed to latestVersion()
            }.getOrNull()
        }
        checking = false
        if (result == null) {
            if (asked) toast(app, "Couldn't check. Are you online?")
            return
        }
        val (installed, latest) = result
        version = installed
        prefs(app).edit().putString("checked", today).apply()
        when {
            installed == latest -> if (asked) toast(app, "yt-dlp is already the newest version")
            autoUpdate -> update(app)
            else -> offeredUpdate = latest
        }
    }

    /** Looks for a newer yt-dlp first, since an old one is the usual reason downloads fail. */
    suspend fun start(context: Context, request: DownloadRequest) {
        checkForUpdate(context)
        if (offeredUpdate != null) held = request else enqueue(context, request)
    }

    /** The user's answer to the update offer. */
    suspend fun answerUpdate(context: Context, accepted: Boolean) {
        val app = context.applicationContext
        val waiting = held
        held = null
        offeredUpdate = null
        if (accepted) update(app)
        if (waiting != null) enqueue(app, waiting)
    }

    /** Has the downloader been used? Until then Sonora never goes online to check anything. */
    fun used(context: Context) = prefs(context).getBoolean("used", false)

    suspend fun update(context: Context) {
        val app = context.applicationContext
        if (updating || jobs.any { it.status == DownloadStatus.RUNNING }) {
            toast(app, "Wait for the current download to finish")
            return
        }
        updating = true
        // Downloads that start now wait until the new version is in place.
        gate.withPermit {
            val done = withContext(Dispatchers.IO) {
                runCatching {
                    prepare(app)
                    YoutubeDL.getInstance().updateYoutubeDL(app, YoutubeDL.UpdateChannel.STABLE)
                    version = installedVersion(app)
                }.isSuccess
            }
            toast(app, if (done) "yt-dlp is up to date" else "Couldn't update yt-dlp. Try again later.")
        }
        updating = false
    }

    private fun enqueue(context: Context, request: DownloadRequest) {
        val app = context.applicationContext
        prefs(app).edit().putBoolean("used", true).apply()
        val job = DownloadJob(nextId++, request)
        jobs.add(0, job)
        // Not allowed if the app has just been left; the download still runs, only without the notification.
        runCatching { ContextCompat.startForegroundService(app, DownloadService.intent(app)) }
        scope.launch {
            gate.withPermit {
                if (job.status == DownloadStatus.QUEUED) run(app, job)
            }
        }
    }

    fun cancel(job: DownloadJob) {
        if (!job.active) return
        val running = job.status == DownloadStatus.RUNNING
        job.status = DownloadStatus.CANCELLED
        if (running) YoutubeDL.getInstance().destroyProcessById("sonora-${job.id}")
    }

    fun cancelAll() = jobs.toList().forEach(::cancel)

    fun retry(context: Context, job: DownloadJob) {
        jobs.remove(job)
        enqueue(context, job.request)
    }

    private suspend fun run(context: Context, job: DownloadJob) {
        job.status = DownloadStatus.RUNNING
        // Kept after a failure, so Retry carries on from where it stopped.
        val downloads = File(context.cacheDir, "downloads")
        downloads.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 7 * 86_400_000L }
            ?.forEach { it.deleteRecursively() }
        val request0 = job.request
        val folder = File(downloads, DownloadRules.folderName(request0.url, request0.video, request0.maxHeight, request0.playlist))
        try {
            var error: String? = null
            val saved = withContext(Dispatchers.IO) {
                prepare(context)
                folder.mkdirs()
                val request = YoutubeDLRequest(job.request.url)
                DownloadRules.options(job.request.video, job.request.maxHeight, job.request.playlist)
                    .forEach { (name, value) ->
                        if (value == null) request.addOption(name) else request.addOption(name, value)
                    }
                request.addOption("-o", "${folder.absolutePath}/%(title).100B [%(id)s].%(ext)s")
                val report: (Float, Long, String) -> Unit = { percent, _, line ->
                    if (percent >= 0) job.progress = percent / 100f
                    DownloadRules.totalBytes(line)?.let {
                        job.total = it
                        if (percent >= 0) job.downloaded = (it * percent / 100f).toLong()
                    }
                }
                // Cancel may have been pressed while the programs were being unpacked.
                if (job.status == DownloadStatus.CANCELLED) return@withContext emptyList()
                try {
                    YoutubeDL.getInstance().execute(request, "sonora-${job.id}", report)
                } catch (e: YoutubeDL.CanceledException) {
                    return@withContext emptyList()
                } catch (e: Exception) {
                    // Part of a playlist may still have been saved.
                    error = DownloadRules.explain(e.message.orEmpty())
                }
                if (job.status == DownloadStatus.CANCELLED) return@withContext emptyList()
                val files = folder.listFiles().orEmpty().filter { DownloadRules.isFinished(it.name) }
                val playable = files.filter(::playable)
                if (playable.size < files.size) {
                    error = error ?: "The file came out empty (0 seconds), so it was removed. Try again."
                }
                playable.map { save(context, it, job.request.video) }
            }
            if (job.status == DownloadStatus.CANCELLED) return
            if (saved.isEmpty()) {
                job.message = error ?: "Nothing was downloaded. Try again."
                job.status = DownloadStatus.FAILED
            } else {
                job.partial = error != null
                job.message = if (saved.size == 1) saved.first() else "${saved.size} files saved"
                job.progress = 1f
                job.status = DownloadStatus.DONE
                completedCount++
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            job.message = t.message ?: t.javaClass.simpleName
            job.status = DownloadStatus.FAILED
        } finally {
            // A failed download keeps its part files for the retry.
            if (job.status != DownloadStatus.FAILED) withContext(Dispatchers.IO) { folder.deleteRecursively() }
        }
    }

    /** True when the file really has some length, so a 0-second download is never reported as done. */
    private fun playable(file: File): Boolean {
        if (file.length() == 0L) return false
        val reader = MediaMetadataRetriever()
        return try {
            reader.setDataSource(file.absolutePath)
            (reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) > 0L
        } catch (e: Exception) {
            false
        } finally {
            runCatching { reader.release() }
        }
    }

    /** Puts a finished file in Music/Sonora or Movies/Sonora and says where it went. */
    private fun save(context: Context, file: File, video: Boolean): String {
        val directory = if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_MUSIC
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = context.contentResolver
            val collection: Uri =
                if (video) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                else MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase())
                    ?.let { put(MediaStore.MediaColumns.MIME_TYPE, it) }
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$directory/Sonora")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(collection, values) ?: error("Could not create the output file")
            try {
                val out = resolver.openOutputStream(uri) ?: error("Could not write the output file")
                out.use { o -> file.inputStream().use { it.copyTo(o) } }
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            return "$directory/Sonora/${file.name}"
        }
        // Android 8–9: the app's own folder, which needs no storage permission.
        val target = File(File(context.getExternalFilesDir(directory), "Sonora").apply { mkdirs() }, file.name)
        file.copyTo(target, overwrite = true)
        return target.absolutePath
    }

    private fun toast(context: Context, message: String) =
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
}
