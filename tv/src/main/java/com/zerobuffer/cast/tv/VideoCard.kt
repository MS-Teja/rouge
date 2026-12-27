package com.zerobuffer.cast.tv

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.text.TextUtils
import android.view.View

/** One video: its picture, how far it got, and its name below. Selected, it grows, with a white ring over a red glow. */
@SuppressLint("ViewConstructor")
class VideoCard(context: Context, private val title: String, private val progress: Float, iconId: Int) : View(context) {
    companion object {
        const val WIDTH = 196
        const val HEIGHT = 110
        const val TEXT = 30
    }

    private val radius = dp(14f)
    private val box = RectF(0f, 0f, dp(WIDTH).toFloat(), dp(HEIGHT).toFloat())
    private val picturePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.5f)
        color = Look.BONE
    }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val words = Look.text(context, 14f, 500, Look.SOFT)
    private val shown = TextUtils.ellipsize(title, words, box.width(), TextUtils.TruncateAt.END).toString()
    private val icon = Look.icon(context, iconId, 0x99F4EEEA.toInt())
    private val ribs = Ribs(dp(16f), 0.55f)
    private var picture: Bitmap? = null
    private var arrived = 1f
    private var focus = 0f
    private var motion: ValueAnimator? = null

    init {
        isFocusable = true
        defaultFocusHighlightEnabled = false
        contentDescription = title
        pivotX = box.centerX()
        pivotY = box.centerY()
        glow.shader = RadialGradient(0f, 0f, 1f, intArrayOf(0x8CF01410.toInt(), 0x33F01410, 0x00F01410), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(box.width().toInt(), box.height().toInt() + dp(TEXT))

    fun setPicture(bitmap: Bitmap?, animate: Boolean) {
        if (bitmap === picture) return
        picture = bitmap
        picturePaint.shader = bitmap?.let {
            BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                val scale = maxOf(box.width() / it.width, box.height() / it.height)
                setLocalMatrix(Matrix().apply {
                    setScale(scale, scale)
                    postTranslate((box.width() - it.width * scale) / 2, (box.height() - it.height * scale) / 2)
                })
            }
        }
        if (animate && bitmap != null) {
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 240
                addUpdateListener {
                    arrived = it.animatedValue as Float
                    invalidate()
                }
            }.start()
        }
        invalidate()
    }

    override fun onFocusChanged(gained: Boolean, direction: Int, previous: android.graphics.Rect?) {
        super.onFocusChanged(gained, direction, previous)
        motion?.cancel()
        motion = ValueAnimator.ofFloat(focus, if (gained) 1f else 0f).apply {
            duration = if (gained) 220 else 160
            interpolator = Look.curve
            addUpdateListener {
                focus = it.animatedValue as Float
                scaleX = 1f + 0.07f * focus
                scaleY = scaleX
                invalidate()
            }
            start()
        }
        z = if (gained) 1f else 0f
        outlineProvider = null
    }

    override fun onDraw(canvas: Canvas) {
        if (focus > 0f) {
            canvas.save()
            canvas.translate(box.centerX(), box.centerY() + dp(8f))
            canvas.scale(box.width() * 0.68f, box.height() * 0.86f)
            glow.alpha = (255 * focus).toInt()
            canvas.drawCircle(0f, 0f, 1f, glow)
            canvas.restore()
        }
        if (picture == null || arrived < 1f) {
            canvas.save()
            canvas.clipPath(android.graphics.Path().apply { addRoundRect(box, radius, radius, android.graphics.Path.Direction.CW) })
            ribs.setBounds(0, 0, box.width().toInt(), box.height().toInt())
            ribs.draw(canvas)
            canvas.restore()
            val half = dp(14)
            icon.setBounds(box.centerX().toInt() - half, box.centerY().toInt() - half, box.centerX().toInt() + half, box.centerY().toInt() + half)
            icon.draw(canvas)
        }
        if (picture != null) {
            picturePaint.alpha = (255 * arrived).toInt()
            canvas.drawRoundRect(box, radius, radius, picturePaint)
        }
        if (progress > 0f) {
            val left = box.left + dp(12f)
            val right = box.right - dp(12f)
            val y = box.bottom - dp(13f)
            fill.color = 0x73000000
            canvas.drawRoundRect(left - dp(2f), y - dp(2f), right + dp(2f), y + dp(6f), dp(4f), dp(4f), fill)
            fill.color = 0x66F4EEEA
            canvas.drawRoundRect(left, y, right, y + dp(4f), dp(2f), dp(2f), fill)
            fill.color = Look.RED
            canvas.drawRoundRect(left, y, left + (right - left) * progress.coerceIn(0.04f, 1f), y + dp(4f), dp(2f), dp(2f), fill)
        }
        if (focus > 0f) {
            ring.alpha = (255 * focus).toInt()
            val out = dp(3.5f)
            canvas.drawRoundRect(box.left - out, box.top - out, box.right + out, box.bottom + out, radius + out, radius + out, ring)
        }
        words.color = if (focus > 0.5f) Look.BONE else Look.SOFT
        canvas.drawText(shown, dp(2f), box.bottom + dp(23f), words)
    }
}
