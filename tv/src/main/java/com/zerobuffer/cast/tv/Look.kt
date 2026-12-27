package com.zerobuffer.cast.tv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat

/** Black, warm white and one red: the same as the home screen of the TV and the phone app. */
object Look {
    const val BONE = 0xFFF4EEEA.toInt()
    const val SOFT = 0xFFB9B1AD.toInt()
    const val FAINT = 0xFF7D7774.toInt()
    const val RED = 0xFFF01410.toInt()
    const val RED_TEXT = 0xFFFF4B42.toInt()
    const val CARD = 0xFF1A1213.toInt()
    const val GLASS = 0xF2120A0B.toInt()
    const val HAIR = 0x1FF4EEEA
    const val AMBER = 0xFFFFB020.toInt()
    const val GREEN = 0xFF30D158.toInt()

    /** Starts quickly and settles gently, like everything on the home screen. */
    val curve = PathInterpolator(0.2f, 0f, 0f, 1f)

    fun text(context: Context, sizeSp: Float, weight: Int, color: Int): TextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = ResourcesCompat.getFont(context, R.font.outfit)
        fontVariationSettings = "'wght' $weight"
        textSize = sizeSp * context.resources.displayMetrics.scaledDensity
        this.color = color
    }

    fun label(context: Context, sizeSp: Float, weight: Int, color: Int, lines: Int = 1): TextView = TextView(context).apply {
        typeface = ResourcesCompat.getFont(context, R.font.outfit)
        paint.fontVariationSettings = "'wght' $weight"
        textSize = sizeSp
        setTextColor(color)
        maxLines = lines
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
    }

    fun icon(context: Context, id: Int, color: Int = BONE): Drawable = context.getDrawable(id)!!.mutate().apply { setTint(color) }
}

fun View.dp(value: Float): Float = value * resources.displayMetrics.density
fun View.dp(value: Int): Int = Math.round(value * resources.displayMetrics.density)

fun joined(vararg parts: String?): String = parts.filterNot { it.isNullOrBlank() }.joinToString("  ·  ")

/** "48 min", "1 h 52 min". */
fun lengthOf(ms: Long): String {
    val min = ((ms + 30_000) / 60_000).toInt()
    return when {
        ms <= 0 -> ""
        min < 1 -> "${ms / 1000} s"
        min < 60 -> "$min min"
        min % 60 == 0 -> "${min / 60} h"
        else -> "${min / 60} h ${min % 60} min"
    }
}

/** "4:05", "1:52:03". */
fun clock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** The ribbed red glass of the wallpaper, drawn: for videos that have no picture yet. */
class Ribs(private val rib: Float, private val strength: Float = 1f) : Drawable() {
    private val glass = Paint()
    private val shade = Paint()

    override fun onBoundsChange(b: android.graphics.Rect) {
        glass.shader = LinearGradient(
            0f, 0f, rib, 0f, intArrayOf(0xFF3D0403.toInt(), 0xFFA40E0A.toInt(), 0xFFC9120D.toInt(), 0xFF4A0504.toInt()),
            floatArrayOf(0f, 0.42f, 0.66f, 1f), Shader.TileMode.REPEAT,
        )
        val dark = (255 * (1 - strength)).toInt()
        shade.shader = LinearGradient(
            0f, b.top.toFloat(), 0f, b.bottom.toFloat(),
            Color.argb(maxOf(dark, 40), 0, 0, 0), Color.argb(maxOf(dark, 225), 0, 0, 0), Shader.TileMode.CLAMP,
        )
    }

    override fun draw(canvas: Canvas) {
        canvas.drawRect(bounds, glass)
        canvas.drawRect(bounds, shade)
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(filter: ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}
