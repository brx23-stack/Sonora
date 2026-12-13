package com.sonora.player.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.util.LruCache
import com.sonora.player.playback.ArtworkSource

/** Makes the widget's pictures. Widgets can't round corners themselves, so it is done here. */
internal object WidgetArt {
    class Cover(val bitmap: Bitmap, val color: Int)

    private val cache = LruCache<String, Cover>(12)

    /** The rounded cover of a song, or null if it has none. Blocking. */
    fun cover(context: Context, uri: Uri, px: Int): Cover? {
        val key = "$uri@$px"
        cache.get(key)?.let { return it }
        var source = ArtworkSource.load(context, uri, px) ?: return null
        // Hardware bitmaps can't be drawn or read here.
        if (Build.VERSION.SDK_INT >= 26 && source.config == Bitmap.Config.HARDWARE) {
            source = source.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        }
        val cover = Cover(rounded(source, px), mainColor(source))
        cache.put(key, cover)
        return cover
    }

    /** A plain tile with a symbol, for songs without a cover. */
    fun placeholder(px: Int, symbol: String): Bitmap {
        val result = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.rgb(24, 24, 24)
        canvas.drawRoundRect(RectF(0f, 0f, px.toFloat(), px.toFloat()), px * 0.14f, px * 0.14f, paint)
        paint.color = Color.rgb(30, 215, 96)
        paint.textSize = px * 0.55f
        paint.textAlign = Paint.Align.CENTER
        canvas.drawText(symbol, px / 2f, px / 2f - (paint.ascent() + paint.descent()) / 2f, paint)
        return result
    }

    private fun rounded(source: Bitmap, px: Int): Bitmap {
        val result = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val scale = px.toFloat() / minOf(source.width, source.height)
        val matrix = Matrix()
        matrix.setScale(scale, scale)
        matrix.postTranslate((px - source.width * scale) / 2f, (px - source.height * scale) / 2f)
        val shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        shader.setLocalMatrix(matrix)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.shader = shader
        Canvas(result).drawRoundRect(RectF(0f, 0f, px.toFloat(), px.toFloat()), px * 0.14f, px * 0.14f, paint)
        return result
    }

    /** The average colour, leaning towards the colourful pixels, dark enough for white text. */
    private fun mainColor(source: Bitmap): Int {
        var r = 0L
        var g = 0L
        var b = 0L
        var total = 0L
        for (x in 0 until 16) {
            for (y in 0 until 16) {
                val c = source.getPixel(x * (source.width - 1) / 15, y * (source.height - 1) / 15)
                val high = maxOf(Color.red(c), Color.green(c), Color.blue(c))
                val low = minOf(Color.red(c), Color.green(c), Color.blue(c))
                val weight = 1L + (high - low)
                r += Color.red(c) * weight
                g += Color.green(c) * weight
                b += Color.blue(c) * weight
                total += weight
            }
        }
        return WidgetStyle.darkenForWhiteText(
            Color.rgb((r / total).toInt(), (g / total).toInt(), (b / total).toInt())
        )
    }
}
