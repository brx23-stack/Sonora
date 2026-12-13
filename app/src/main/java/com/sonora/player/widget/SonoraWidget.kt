package com.sonora.player.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import com.sonora.player.MainActivity
import com.sonora.player.R
import com.sonora.player.playback.MusicPlaybackService
import java.util.concurrent.Executors

/**
 * Home-screen widget: cover, title and controls on a background taken from the cover,
 * with a row of shortcuts to Favourites and playlists when there is room.
 */
class SonoraWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val pending = goAsync()
        redraw(context) { pending.finish() }
    }

    // Resizing shows or hides the shortcuts row.
    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        val pending = goAsync()
        redraw(context) { pending.finish() }
    }

    companion object {
        const val ACTION_PREFIX = "com.sonora.player.widget."
        const val ACTION_TOGGLE = ACTION_PREFIX + "TOGGLE"
        const val ACTION_NEXT = ACTION_PREFIX + "NEXT"
        const val ACTION_PREVIOUS = ACTION_PREFIX + "PREVIOUS"
        const val ACTION_PLAY_LIST = ACTION_PREFIX + "PLAY_LIST"
        const val EXTRA_LIST = "list"

        private const val PREFS = "sonora_widget"
        private const val DEFAULT_COLOR = 0xFF202020.toInt()
        private const val ART_PX = 240
        private const val TILE_PX = 120

        // Pictures are loaded off the main thread, one redraw at a time.
        private val worker = Executors.newSingleThreadExecutor()

        private val SLOTS = intArrayOf(R.id.widget_slot1, R.id.widget_slot2, R.id.widget_slot3, R.id.widget_slot4, R.id.widget_slot5)
        private val TILES = intArrayOf(R.id.widget_tile1, R.id.widget_tile2, R.id.widget_tile3, R.id.widget_tile4, R.id.widget_tile5)
        private val LABELS = intArrayOf(R.id.widget_label1, R.id.widget_label2, R.id.widget_label3, R.id.widget_label4, R.id.widget_label5)

        /** Called by the playback service whenever the song or play state changes. */
        fun save(context: Context, title: String?, artist: String?, art: Uri?, playing: Boolean) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("title", title)
                .putString("artist", artist)
                .putString("art", art?.toString())
                .putBoolean("playing", playing)
                .apply()
            redraw(context)
        }

        /** Draws every placed widget again, e.g. after playlists have changed. */
        fun redraw(context: Context, done: () -> Unit = {}) {
            val app = context.applicationContext
            worker.execute {
                try {
                    val manager = AppWidgetManager.getInstance(app)
                    val ids = manager?.getAppWidgetIds(ComponentName(app, SonoraWidget::class.java))
                    ids?.forEach { id ->
                        // In portrait the widget's height is the "max" height.
                        val height = manager.getAppWidgetOptions(id)
                            .getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)
                        manager.updateAppWidget(id, views(app, height))
                    }
                } catch (e: Exception) {
                    // A widget that can't be drawn must never stop the music.
                    Log.w("SonoraWidget", "Couldn't draw the widget", e)
                } finally {
                    done()
                }
            }
        }

        private fun views(context: Context, heightDp: Int): RemoteViews {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val title = prefs.getString("title", null)
            val playing = prefs.getBoolean("playing", false)
            val views = RemoteViews(context.packageName, R.layout.widget_sonora)

            views.setTextViewText(R.id.widget_title, title ?: "Sonora")
            views.setTextViewText(
                R.id.widget_artist,
                if (title == null) "Tap to choose a song" else prefs.getString("artist", "")
            )

            val cover = prefs.getString("art", null)?.let { WidgetArt.cover(context, Uri.parse(it), ART_PX) }
            views.setImageViewBitmap(R.id.widget_art, cover?.bitmap ?: WidgetArt.placeholder(ART_PX, "♪"))
            val color = cover?.color ?: DEFAULT_COLOR
            views.setInt(R.id.widget_background, "setColorFilter", color)

            views.setImageViewResource(R.id.widget_toggle, if (playing) R.drawable.ic_widget_pause else R.drawable.ic_widget_play)
            views.setInt(R.id.widget_toggle, "setColorFilter", color)
            views.setContentDescription(R.id.widget_toggle, if (playing) "Pause" else "Play")

            val openApp = PendingIntent.getActivity(
                context,
                1,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            views.setOnClickPendingIntent(R.id.widget_root, openApp)

            // With nothing to play, the buttons just open the app.
            fun button(id: Int, action: String) {
                val intent = if (title == null) openApp else command(context, 0, Intent().setAction(action))
                views.setOnClickPendingIntent(id, intent)
            }
            button(R.id.widget_toggle, ACTION_TOGGLE)
            button(R.id.widget_next, ACTION_NEXT)
            button(R.id.widget_previous, ACTION_PREVIOUS)

            val shortcuts = if (WidgetStyle.showShortcuts(heightDp)) WidgetShortcuts.list(context) else emptyList()
            views.setViewVisibility(R.id.widget_shortcuts, if (shortcuts.isEmpty()) View.GONE else View.VISIBLE)
            for (i in SLOTS.indices) {
                val shortcut = shortcuts.getOrNull(i)
                views.setViewVisibility(SLOTS[i], if (shortcut == null) View.INVISIBLE else View.VISIBLE)
                if (shortcut == null) continue
                val art = WidgetShortcuts.songUri(context, shortcut.coverId)
                    ?.let { WidgetArt.cover(context, it, TILE_PX) }
                val symbol = if (shortcut.label == "Favourites") "♥" else "♪"
                views.setImageViewBitmap(TILES[i], art?.bitmap ?: WidgetArt.placeholder(TILE_PX, symbol))
                views.setTextViewText(LABELS[i], shortcut.label)
                views.setContentDescription(SLOTS[i], "Play ${shortcut.label}")
                val intent = Intent()
                    .setAction(ACTION_PLAY_LIST)
                    // A different address per tile keeps their intents separate.
                    .setData(Uri.parse("sonora://widget/$i"))
                    .putExtra(EXTRA_LIST, shortcut.key)
                views.setOnClickPendingIntent(SLOTS[i], command(context, 10 + i, intent))
            }
            return views
        }

        private fun command(context: Context, requestCode: Int, intent: Intent): PendingIntent =
            PendingIntent.getService(
                context,
                requestCode,
                intent.setClass(context, MusicPlaybackService::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
    }
}
