package com.zerobuffer.cast.tv

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.text.StaticLayout
import android.text.TextUtils
import android.view.KeyEvent
import android.view.View
import com.zerobuffer.cast.protocol.PlayRequest

/**
 * A list that slides in at the bottom right, as tall as it needs to be: options, subtitles, episodes. One bar of light moves from line to line. Only
 * the lines on screen are drawn, so a hundred episodes are as light as three.
 */
class Panel(context: Context) : View(context) {
    class Row(
        val text: String,
        val detail: String? = null,
        val icon: Int = 0,
        val chosen: Boolean = false,
        val danger: Boolean = false,
        val dim: Boolean = false,
        val progress: Float = 0f,
        /** Shown with its picture. */
        val video: PlayRequest? = null,
        /** Left and right change a value; returns the new wording for [detail]. */
        val adjust: ((Int) -> String)? = null,
        /** The panel stays open afterwards. */
        val stay: Boolean = false,
        val act: (() -> Unit)? = null,
    )

    /** Asks for the picture of a video; it comes back through [pictureArrived]. */
    var wantPicture: ((PlayRequest) -> Unit)? = null
    var onClosed: (() -> Unit)? = null
    var isOpen = false
        private set

    private var title = ""
    private var note: StaticLayout? = null
    private var rows = emptyList<Row>()
    private var details = arrayOfNulls<String>(0)
    private var at = 0
    private var shown = 0f // 0 = away, 1 = in place
    private var slide: ValueAnimator? = null
    private var bar = 0f
    private var top = 0f
    private var move: ValueAnimator? = null
    private var pressed = false

    private val wide get() = dp(392f)
    private val rowHeight get() = if (rows.any { it.video != null }) dp(76f) else if (rows.any { it.detail != null || it.adjust != null }) dp(62f) else dp(54f)
    private val glass = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Look.GLASS }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = Look.HAIR
    }
    private val light = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Look.BONE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dark = Paint()
    private val picturePaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val heading = Look.text(context, 22f, 600, Look.BONE)
    private val main = Look.text(context, 17f, 500, Look.BONE)
    private val small = Look.text(context, 13.5f, 400, Look.SOFT)
    private val icons = HashMap<Int, Drawable>()
    private val clip = Path()

    init {
        visibility = INVISIBLE
    }

    fun open(title: String, rows: List<Row>, at: Int = 0, note: String? = null) {
        if (rows.isEmpty()) return
        this.title = title
        this.rows = rows
        this.note = note?.let { StaticLayout.Builder.obtain(it, 0, it.length, Look.text(context, 13.5f, 400, Look.SOFT), (wide - dp(56f)).toInt()).build() }
        details = Array(rows.size) { rows[it].detail }
        this.at = at.coerceIn(0, rows.lastIndex)
        move?.cancel()
        bar = this.at.toFloat()
        top = scrollFor(this.at)
        pressed = false
        if (!isOpen) slideTo(1f)
        isOpen = true
        visibility = VISIBLE
        say()
        invalidate()
    }

    fun close() {
        if (!isOpen) return
        isOpen = false
        slideTo(0f)
        onClosed?.invoke()
    }

    private fun slideTo(to: Float) {
        slide?.cancel()
        slide = ValueAnimator.ofFloat(shown, to).apply {
            duration = if (to > shown) 300 else 200
            interpolator = Look.curve
            addUpdateListener {
                shown = it.animatedValue as Float
                if (shown == 0f && !isOpen) visibility = INVISIBLE
                invalidate()
            }
            start()
        }
    }

    fun pictureArrived() = invalidate()

    /** Everything goes here while the panel is open, except the volume and media keys. */
    fun key(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> if (down) select(at - 1)
            KeyEvent.KEYCODE_DPAD_DOWN -> if (down) select(at + 1)
            KeyEvent.KEYCODE_DPAD_LEFT -> if (down) adjust(-1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) adjust(1)
            // The key that opened the panel may still be held: only a press that began here counts.
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> if (down) {
                if (event.repeatCount == 0) pressed = true
            } else if (pressed) {
                pressed = false
                val row = rows[at]
                if (row.adjust != null) adjust(1)
                else if (row.act != null) {
                    if (!row.stay) close()
                    row.act.invoke()
                }
            }
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> if (!down) close()
            KeyEvent.KEYCODE_MENU -> if (down && event.repeatCount == 0) close()
            else -> return false
        }
        return true
    }

    private fun adjust(by: Int) {
        val change = rows[at].adjust ?: return
        details[at] = change(by)
        say()
        invalidate()
    }

    private fun select(to: Int) {
        if (to !in rows.indices) return
        at = to
        say()
        val barFrom = bar
        val topFrom = top
        val topTo = scrollFor(to)
        move?.cancel()
        move = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 170
            interpolator = Look.curve
            addUpdateListener {
                val t = it.animatedValue as Float
                bar = barFrom + (to - barFrom) * t
                top = topFrom + (topTo - topFrom) * t
                invalidate()
            }
            start()
        }
    }

    private fun say() {
        contentDescription = joined(rows[at].text, details[at], if (rows[at].chosen) "Selected" else null)
        announceForAccessibility(contentDescription)
    }

    private fun listTop() = dp(24f) + dp(66f) + (note?.let { it.height + dp(12f) } ?: 0f)
    private fun full() = (if (height > 0) height else resources.displayMetrics.heightPixels) - dp(48f)
    private fun boxHeight() = minOf(full(), listTop() - dp(24f) + rows.size * rowHeight + dp(14f))
    private fun listHeight() = boxHeight() - (listTop() - dp(24f)) - dp(14f)

    /** Keeps the selected line in the middle of long lists. */
    private fun scrollFor(row: Int): Float {
        val all = rows.size * rowHeight
        val room = listHeight()
        return if (all <= room + 1f) 0f else (row * rowHeight + rowHeight / 2 - room / 2).coerceIn(0f, all - room)
    }

    override fun onDraw(canvas: Canvas) {
        if (shown <= 0f) return
        dark.shader = LinearGradient(width - wide * 2f, 0f, width.toFloat(), 0f, 0, 0xCC000000.toInt(), Shader.TileMode.CLAMP)
        dark.alpha = (255 * shown).toInt()
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dark)
        canvas.save()
        val tall = boxHeight()
        canvas.translate(width - (wide + dp(24f)) * shown, height - dp(24f) - tall)
        val box = RectF(0f, 0f, wide, tall)
        val r = dp(28f)
        canvas.drawRoundRect(box, r, r, glass)
        canvas.drawRoundRect(box, r, r, edge)
        canvas.drawText(ellipsized(title, heading, wide - dp(56f)), dp(28f), dp(46f), heading)
        note?.let {
            canvas.save()
            canvas.translate(dp(28f), dp(64f))
            it.draw(canvas)
            canvas.restore()
        }
        val start = listTop() - dp(24f)
        clip.rewind()
        clip.addRoundRect(RectF(0f, start, wide, box.bottom - dp(10f)), r / 2, r / 2, Path.Direction.CW)
        canvas.clipPath(clip)
        canvas.translate(0f, start - top)
        val h = rowHeight
        canvas.drawRoundRect(dp(12f), bar * h + dp(2f), wide - dp(12f), (bar + 1) * h - dp(2f), dp(18f), dp(18f), light)
        val first = (top / h).toInt().coerceAtLeast(0)
        val last = ((top + listHeight()) / h).toInt().coerceAtMost(rows.lastIndex)
        for (i in first..last) drawRow(canvas, i, i * h, h, on = Math.abs(bar - i) < 0.5f)
        canvas.restore()
    }

    private fun drawRow(canvas: Canvas, i: Int, y: Float, h: Float, on: Boolean) {
        val row = rows[i]
        val ink = if (on) 0xFF0B0304.toInt() else if (row.danger) Look.RED_TEXT else if (row.dim) Look.FAINT else Look.BONE
        var x = dp(28f)
        if (row.video != null) {
            val box = RectF(x - dp(4f), y + dp(10f), x - dp(4f) + dp(100f), y + dp(66f))
            val picture = Pictures.peek(row.video)
            canvas.save()
            canvas.clipPath(Path().apply { addRoundRect(box, dp(9f), dp(9f), Path.Direction.CW) })
            if (picture != null) {
                picturePaint.alpha = if (row.dim && !on) 120 else 255
                canvas.drawBitmap(picture, crop(picture, box), box, picturePaint)
            } else {
                Ribs(dp(12f), 0.55f).apply { setBounds(box.left.toInt(), box.top.toInt(), box.right.toInt() + 1, box.bottom.toInt() + 1) }.draw(canvas)
                wantPicture?.invoke(row.video)
            }
            if (row.progress > 0f) {
                fill.color = 0x66F4EEEA
                canvas.drawRect(box.left, box.bottom - dp(4f), box.right, box.bottom, fill)
                fill.color = Look.RED
                canvas.drawRect(box.left, box.bottom - dp(4f), box.left + box.width() * row.progress.coerceIn(0.03f, 1f), box.bottom, fill)
            }
            canvas.restore()
            x = box.right + dp(14f)
        } else if (row.icon != 0) {
            drawIcon(canvas, row.icon, x, y + h / 2, ink)
            x += dp(42f)
        }
        val end = wide - dp(28f) - if (row.chosen) dp(34f) else 0f
        val detail = details[i]
        main.color = ink
        small.color = if (on) 0xFF5A4A49.toInt() else Look.SOFT
        val middle = y + h / 2
        if (detail.isNullOrEmpty()) {
            canvas.drawText(ellipsized(row.text, main, end - x), x, middle + dp(6f), main)
        } else {
            canvas.drawText(ellipsized(row.text, main, end - x), x, middle - dp(3f), main)
            canvas.drawText(ellipsized(if (row.adjust != null && on) "‹  $detail  ›" else detail, small, end - x), x, middle + dp(17f), small)
        }
        if (row.chosen) drawIcon(canvas, R.drawable.g_check, wide - dp(28f) - dp(22f), middle, if (on) Look.RED else Look.RED_TEXT)
    }

    private fun crop(b: Bitmap, box: RectF): Rect {
        val scale = minOf(b.width / box.width(), b.height / box.height())
        val w = (box.width() * scale).toInt()
        val h = (box.height() * scale).toInt()
        return Rect((b.width - w) / 2, (b.height - h) / 2, (b.width + w) / 2, (b.height + h) / 2)
    }

    private fun drawIcon(canvas: Canvas, id: Int, x: Float, middle: Float, color: Int) {
        val icon = icons.getOrPut(id) { Look.icon(context, id) }
        val size = dp(24f)
        icon.setTint(color)
        icon.setBounds(x.toInt(), (middle - size / 2).toInt(), (x + size).toInt(), (middle + size / 2).toInt())
        icon.draw(canvas)
    }

    private fun ellipsized(text: String, paint: android.text.TextPaint, room: Float) = TextUtils.ellipsize(text, paint, room, TextUtils.TruncateAt.END).toString()
}
