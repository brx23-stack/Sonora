package com.sonora.player.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.sonora.player.MainActivity
import com.sonora.player.R
import com.sonora.player.playback.MusicPlaybackService

/** Home-screen widget: song title with previous, play/pause and next. */
class SonoraWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetIds.forEach { appWidgetManager.updateAppWidget(it, views(context)) }
    }

    companion object {
        const val ACTION_PREFIX = "com.sonora.player.widget."
        const val ACTION_TOGGLE = ACTION_PREFIX + "TOGGLE"
        const val ACTION_NEXT = ACTION_PREFIX + "NEXT"
        const val ACTION_PREVIOUS = ACTION_PREFIX + "PREVIOUS"

        private const val PREFS = "sonora_widget"

        /** Called by the playback service whenever the song or play state changes. */
        fun save(context: Context, title: String?, artist: String?, playing: Boolean) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("title", title)
                .putString("artist", artist)
                .putBoolean("playing", playing)
                .apply()
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, SonoraWidget::class.java))
            if (ids.isNotEmpty()) manager.updateAppWidget(ids, views(context))
        }

        private fun views(context: Context): RemoteViews {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val title = prefs.getString("title", null)
            val playing = prefs.getBoolean("playing", false)
            val views = RemoteViews(context.packageName, R.layout.widget_sonora)
            views.setTextViewText(R.id.widget_title, title ?: "Sonora")
            views.setTextViewText(R.id.widget_artist, if (title == null) "Tap to choose a song" else prefs.getString("artist", ""))
            views.setImageViewResource(R.id.widget_toggle, if (playing) R.drawable.ic_widget_pause else R.drawable.ic_widget_play)

            val openApp = PendingIntent.getActivity(
                context,
                1,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            views.setOnClickPendingIntent(R.id.widget_root, openApp)

            // With nothing to play, the buttons just open the app.
            fun button(id: Int, action: String) {
                val intent = if (title == null) openApp else PendingIntent.getService(
                    context,
                    0,
                    Intent(context, MusicPlaybackService::class.java).setAction(action),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                views.setOnClickPendingIntent(id, intent)
            }
            button(R.id.widget_toggle, ACTION_TOGGLE)
            button(R.id.widget_next, ACTION_NEXT)
            button(R.id.widget_previous, ACTION_PREVIOUS)
            return views
        }
    }
}
