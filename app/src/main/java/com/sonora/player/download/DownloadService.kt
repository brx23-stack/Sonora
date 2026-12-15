package com.sonora.player.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.sonora.player.MainActivity

/** Keeps Sonora running, with a progress notification, while something is downloading. */
class DownloadService : Service() {
    private val handler = Handler(Looper.getMainLooper())

    private val tick = object : Runnable {
        override fun run() {
            if (LinkDownloader.busy) {
                getSystemService(NotificationManager::class.java).notify(ID, notification())
                handler.postDelayed(this, 1000)
            } else {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == CANCEL) LinkDownloader.cancelAll()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW)
        )
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(ID, notification())
        }
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, 1000)
        return START_NOT_STICKY
    }

    // Android limits how long this kind of service may run.
    override fun onTimeout(startId: Int, fgsType: Int) {
        LinkDownloader.cancelAll()
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        super.onDestroy()
    }

    private fun notification(): Notification {
        val job = LinkDownloader.jobs.firstOrNull { it.status == DownloadStatus.RUNNING }
        val waiting = LinkDownloader.jobs.count { it.status == DownloadStatus.QUEUED }
        val percent = ((job?.progress ?: 0f) * 100).toInt()
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val cancel = PendingIntent.getService(
            this, 1, intent(this).setAction(CANCEL), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(if (LinkDownloader.updating) "Updating yt-dlp" else "Downloading")
            .setContentText(
                buildString {
                    append("$percent%")
                    if (job != null && job.total > 0) append(" • ${DownloadRules.size(job.downloaded)} of ${DownloadRules.size(job.total)}")
                    if (waiting > 0) append(" • $waiting waiting")
                }
            )
            .setProgress(100, percent, job == null || percent == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Cancel", cancel).build())
            .build()
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val ID = 4207
        private const val CANCEL = "com.sonora.player.CANCEL_DOWNLOADS"

        fun intent(context: Context) = Intent(context, DownloadService::class.java)
    }
}
