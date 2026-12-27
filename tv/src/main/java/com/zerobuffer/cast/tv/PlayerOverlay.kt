package com.zerobuffer.cast.tv

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.text.format.DateFormat
import android.view.View
import com.zerobuffer.cast.protocol.HomeShelf
import com.zerobuffer.cast.protocol.PlayRequest
import com.zerobuffer.cast.protocol.PlaybackState
import com.zerobuffer.cast.protocol.PlayerStatus
import java.util.Date
import kotlin.math.abs

/** Everything drawn over the video: the title and the line of time, loading, a failure, and what comes next. */
class PlayerOverlay(context: Context) : View(context) {
    enum class Button(val icon: Int, val label: String) {
        LIVE(R.drawable.g_play_line, "Go live"),
        QUEUE(R.drawable.g_queue, "Up next"),
        SUBTITLES(R.drawable.g_subtitles, "Subtitles"),
        SOUND(R.drawable.g_audio, "Sound and picture"),
        SPEED(R.drawable.g_speed, "Speed"),
    }

    var onSeek: ((Long) -> Unit)? = null
    var wantPicture: ((PlayRequest, (Bitmap) -> Unit) -> Unit)? = null

    private companion object {
        const val HIDE_MS = 4_000L
        /** On the buttons there is something to read and choose. */
        const val HIDE_BUTTONS_MS = 8_000L
        const val COMMIT_MS = 650L
        const val SLOW_MS = 600L
    }

    // ---- what is going on
    private var status = PlayerStatus()
    private var request: PlayRequest? = null
    private var title = ""
    private var line = ""
    private var next: PlayRequest? = null
    private var picture: Bitmap? = null
    private var nextPicture: Bitmap? = null
    private var buttons = listOf(Button.QUEUE, Button.SUBTITLES, Button.SOUND, Button.SPEED)

    // ---- where the remote is
    private var open = false
    private var held = false
    private var selected = -1
    private var lastSelected = 0
    /** Where Left and Right have moved to; the video jumps there once you stop. */
    private var pending: Long? = null
    /** Where the video was sent, until it says it is there. */
    private var asked: Long? = null
    private var bufferingSince = 0L

    val onButtons: Boolean get() = open && selected >= 0
    val selectedButton: Button? get() = if (onButtons) buttons.getOrNull(selected) else null

    private inner class Fade(private val inMs: Long, private val outMs: Long) {
        var value = 0f
        private var target = 0f
        private var motion: ValueAnimator? = null

        fun to(shown: Boolean, now: Boolean = false) {
            val goal = if (shown) 1f else 0f
            if (goal == target && !now) return
            target = goal
            motion?.cancel()
            if (now) {
                value = goal
                return invalidate()
            }
            motion = ValueAnimator.ofFloat(value, goal).apply {
                duration = if (shown) inMs else outMs
                interpolator = Look.curve
                addUpdateListener {
                    value = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }
    }

    private val controls = Fade(220, 260)
    private val cover = Fade(120, 420)
    private val card = Fade(320, 200)
    private var knob = 0f

    private val big = Look.text(context, 40f, 600, Look.BONE)
    private val name = Look.text(context, 27f, 600, Look.BONE)
    private val body = Look.text(context, 17f, 400, Look.SOFT)
    private val time = Look.text(context, 15f, 500, Look.BONE)
    private val bubble = Look.text(context, 26f, 600, Look.BONE)
    private val small = Look.text(context, 14f, 500, Look.BONE)
    private val action = Look.text(context, 17f, 600, 0xFF0B0304.toInt())
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val scrim = Paint()
    private val topScrim = Paint()
    private val picturePaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val spinner = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = dp(3.5f)
        color = Look.BONE
    }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = Look.HAIR
    }
    private val ribs = Ribs(dp(26f), 0.62f)
    private val cardRibs = Ribs(dp(16f), 0.62f)
    private val icons = HashMap<Int, Drawable>()
    private val matrix = Matrix()

    private val hide = Runnable {
        if (!held && pending == null && status.state == PlaybackState.PLAYING) close()
    }
    private val commitLater = Runnable { commit() }

    // ---------------------------------------------------------------- the remote

    fun show() {
        if (failed) return // the message has the screen to itself, with its own button
        open = true
        controls.to(true)
        removeCallbacks(hide)
        postDelayed(hide, if (selected >= 0) HIDE_BUTTONS_MS else HIDE_MS)
        invalidate()
    }

    private val failed get() = status.state == PlaybackState.ERROR

    private fun close() {
        open = false
        selected = -1
        controls.to(false)
    }

    /** A panel is open: don't hide behind it. */
    fun hold() {
        held = true
        show()
    }

    fun stay() {
        held = false
        show()
    }

    fun showButtons() {
        if (buttons.isEmpty() || failed) return
        selected = lastSelected.coerceIn(0, buttons.lastIndex)
        show()
        say()
    }

    /** From the line of time up to the buttons. */
    fun up() = if (!open) show() else showButtons()

    fun down() {
        when {
            !open -> show()
            selected >= 0 -> {
                selected = -1
                show()
            }
            status.state != PlaybackState.PAUSED -> close()
        }
    }

    fun moveButton(by: Int) {
        val to = selected + by
        if (to in buttons.indices) {
            selected = to
            lastSelected = to
            say()
        }
        show()
    }

    private fun say() = announceForAccessibility(buttons.getOrNull(selected)?.label ?: title)

    /** Back. False when there was nothing to put away. */
    fun back(): Boolean {
        if (pending != null) {
            pending = null
            removeCallbacks(commitLater)
            show()
            return true
        }
        if (!open) return false
        close()
        return true
    }

    fun move(by: Long) {
        selected = -1
        val from = pending ?: position()
        pending = (from + by).coerceIn(0L, (status.durationMs - 1_000).coerceAtLeast(0))
        show()
        removeCallbacks(commitLater)
        postDelayed(commitLater, COMMIT_MS)
    }

    fun commit(): Boolean {
        val to = pending ?: return false
        removeCallbacks(commitLater)
        pending = null
        asked = to
        postDelayed({ if (asked == to) asked = null }, 3_000)
        onSeek?.invoke(to)
        show()
        return true
    }

    private fun position() = asked ?: status.positionMs

    // ---------------------------------------------------------------- the video

    fun render(status: PlayerStatus, request: PlayRequest?, line: String, loading: Boolean, next: PlayRequest?) {
        val before = this.status
        this.status = status
        if (failed && open) close()
        this.line = line
        if (request !== this.request && request != null) {
            val other = request.url != this.request?.url
            this.request = request
            title = HomeShelf.displayTitle(request.title, "Video")
            if (other) {
                close()
                lastSelected = 0
                pending = null
                asked = null
                removeCallbacks(commitLater)
                picture = Pictures.peek(request)
                if (picture == null) wantPicture?.invoke(request) { if (this.request === request) { picture = it; invalidate() } }
            }
        }
        if (next != this.next) {
            this.next = next
            nextPicture = next?.let(Pictures::peek)
            if (next != null && nextPicture == null) wantPicture?.invoke(next) { if (this.next == next) { nextPicture = it; invalidate() } }
        }
        asked?.let { if (abs(status.positionMs - it) < 3_000) asked = null }
        buttons = if (status.isLive) listOf(Button.LIVE, Button.SUBTITLES, Button.SOUND) else listOf(Button.QUEUE, Button.SUBTITLES, Button.SOUND, Button.SPEED)
        if (selected > buttons.lastIndex) selected = buttons.lastIndex

        val failed = status.state == PlaybackState.ERROR
        cover.to((loading && request != null) || failed, now = loading && before.url != status.url)
        card.to(status.upNextInSec != null)
        if (status.upNextInSec != null) close()
        if (failed || loading) controls.to(false) else controls.to(open)
        val pausedOrResumed = (status.state == PlaybackState.PAUSED && before.state == PlaybackState.PLAYING) ||
            (status.state == PlaybackState.PLAYING && before.state == PlaybackState.PAUSED && open)
        if (pausedOrResumed) show()
        if (status.state != PlaybackState.BUFFERING) bufferingSince = 0 else if (bufferingSince == 0L) bufferingSince = SystemClock.uptimeMillis()
        if (controls.value > 0f || cover.value > 0f || card.value > 0f || bufferingSince != 0L || before.state == PlaybackState.BUFFERING) invalidate()
    }

    // ---------------------------------------------------------------- drawing

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) {
        ribs.setBounds(0, 0, w, h)
        scrim.shader = LinearGradient(0f, h - dp(300f), 0f, h.toFloat(), intArrayOf(0, 0x99000000.toInt(), 0xE6000000.toInt()), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        topScrim.shader = LinearGradient(0f, 0f, 0f, dp(130f), 0xB3000000.toInt(), 0, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        if (cover.value > 0f) {
            drawCover(canvas, cover.value)
        } else if (bufferingSince != 0L) {
            val waited = SystemClock.uptimeMillis() - bufferingSince
            if (waited > SLOW_MS) drawSpinner(canvas, width / 2f, height / 2f, dp(24f)) else postInvalidateDelayed(SLOW_MS - waited + 20)
        }
        if (controls.value > 0f) drawControls(canvas, controls.value)
        if (card.value > 0f) drawNext(canvas, card.value)
    }

    /** Loading, or it didn't play: the video's own picture in the dark, or the red glass. */
    private fun drawCover(canvas: Canvas, t: Float) {
        val layer = if (t < 1f) canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (255 * t).toInt()) else -1
        canvas.drawColor(Color.BLACK)
        val b = picture
        if (b != null) {
            fit(b, 0f, 0f, width.toFloat(), height.toFloat())
            picturePaint.alpha = 120
            canvas.drawBitmap(b, matrix, picturePaint)
        } else {
            ribs.draw(canvas)
        }
        scrim.alpha = 255
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrim)
        body.color = Look.SOFT
        val left = dp(48f)
        if (status.state == PlaybackState.ERROR) {
            val message = status.error.orEmpty()
            // With a next video waiting, its card has the buttons and the right-hand side.
            val waiting = status.upNextInSec != null
            val text = StaticLayout.Builder.obtain(message, 0, message.length, body, dp(if (waiting) 400 else 560)).setLineSpacing(dp(4f), 1f).build()
            val y = height - dp(if (waiting) 56f else 142f) - text.height
            canvas.drawText("It didn't play", left, y - dp(18f), big)
            canvas.save()
            canvas.translate(left, y)
            text.draw(canvas)
            canvas.restore()
            if (!waiting) {
                val label = "Try again"
                val w = action.measureText(label) + dp(48f)
                fill.color = Look.BONE
                canvas.drawRoundRect(left, height - dp(112f), left + w, height - dp(64f), dp(24f), dp(24f), fill)
                canvas.drawText(label, left + dp(24f), height - dp(82f), action)
                canvas.drawText("Back to leave", left + w + dp(20f), height - dp(82f), body)
            }
        } else {
            val heading = StaticLayout.Builder.obtain(title, 0, title.length, big, dp(640)).setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END).build()
            canvas.save()
            canvas.translate(left, height - dp(100f) - heading.height)
            heading.draw(canvas)
            canvas.restore()
            drawSpinner(canvas, left + dp(11f), height - dp(66f), dp(10f))
            canvas.drawText(joined("Loading", line), left + dp(34f), height - dp(60f), body)
        }
        if (layer >= 0) canvas.restoreToCount(layer)
    }

    private fun fit(b: Bitmap, left: Float, top: Float, w: Float, h: Float) {
        val scale = maxOf(w / b.width, h / b.height)
        matrix.setScale(scale, scale)
        matrix.postTranslate(left + (w - b.width * scale) / 2, top + (h - b.height * scale) / 2)
    }

    private fun drawSpinner(canvas: Canvas, x: Float, y: Float, r: Float) {
        spinner.alpha = 60
        canvas.drawCircle(x, y, r, spinner)
        spinner.alpha = 255
        canvas.drawArc(x - r, y - r, x + r, y + r, SystemClock.uptimeMillis() % 900 * 0.4f, 90f, false, spinner)
        postInvalidateOnAnimation()
    }

    private fun drawControls(canvas: Canvas, t: Float) {
        val a = (255 * t).toInt()
        scrim.alpha = a
        topScrim.alpha = a
        canvas.drawRect(0f, height - dp(300f), width.toFloat(), height.toFloat(), scrim)
        canvas.drawRect(0f, 0f, width.toFloat(), dp(130f), topScrim)
        canvas.save()
        canvas.translate(0f, dp(14f) * (1 - t))
        val left = dp(48f)
        val right = width - dp(48f)
        val live = status.isLive
        val duration = status.durationMs
        val at = pending ?: position()

        // The time now, and when this ends: the two things you want to know late at night.
        val now = System.currentTimeMillis()
        val format = DateFormat.getTimeFormat(context)
        val clockText = format.format(Date(now))
        time.alpha = a
        body.color = Look.BONE
        body.alpha = a
        time.textAlign = Paint.Align.RIGHT
        body.textAlign = Paint.Align.RIGHT
        canvas.drawText(clockText, right, dp(48f), time)
        if (!live && duration > 0) {
            val end = format.format(Date(now + ((duration - at) / status.speed.coerceAtLeast(0.25f)).toLong()))
            canvas.drawText("Ends at $end", right - time.measureText(clockText) - dp(16f), dp(48f), body)
        }
        time.textAlign = Paint.Align.LEFT
        body.textAlign = Paint.Align.LEFT
        body.color = Look.SOFT
        body.alpha = a

        // Buttons, on the right above the line of time.
        val size = dp(50f)
        val gap = dp(12f)
        val buttonsLeft = right - buttons.size * size - (buttons.size - 1) * gap
        val y = height - dp(150f)
        buttons.forEachIndexed { i, b ->
            val on = selected == i
            val x = buttonsLeft + i * (size + gap) + size / 2
            val r = size / 2 * if (on) 1.08f else 1f
            fill.color = if (on) Look.BONE else Look.CARD
            fill.alpha = if (on) a else (204 * t).toInt()
            canvas.drawCircle(x, y, r, fill)
            if (!on) {
                edge.alpha = (31 * t).toInt()
                canvas.drawCircle(x, y, r, edge)
            }
            val lit = b == Button.SUBTITLES && status.subtitlesOn || b == Button.SPEED && status.speed != 1f
            icon(canvas, b.icon, x, y, dp(24f), if (on) 0xFF0B0304.toInt() else if (lit) Look.RED_TEXT else Look.BONE, a)
            if (on) {
                small.color = Look.BONE
                small.alpha = a
                small.textAlign = Paint.Align.CENTER
                canvas.drawText(b.label, x.coerceAtMost(right - small.measureText(b.label) / 2), y - dp(38f), small)
                small.textAlign = Paint.Align.LEFT
            }
        }

        val room = buttonsLeft - left - dp(28f)
        name.alpha = a
        canvas.drawText(cut(title, name, room), left, y + if (line.isEmpty()) dp(10f) else dp(2f), name)
        if (line.isNotEmpty()) canvas.drawText(cut(line, body, room), left, y + dp(27f), body)

        // The line of time.
        val barY = height - dp(88f)
        val moving = pending != null
        val goal = if (moving) 1f else 0f
        knob += (goal - knob) * 0.35f
        if (abs(knob - goal) > 0.01f) postInvalidateOnAnimation() else knob = goal
        val half = dp(3f) + dp(1.5f) * knob
        fill.color = Look.BONE
        fill.alpha = (70 * t).toInt()
        canvas.drawRoundRect(left, barY - half, right, barY + half, half, half, fill)
        if (duration > 0) {
            fun x(ms: Long) = left + (right - left) * (ms.toFloat() / duration).coerceIn(0f, 1f)
            fill.alpha = (60 * t).toInt()
            canvas.drawRoundRect(left, barY - half, x(status.bufferedPositionMs), barY + half, half, half, fill)
            fill.color = Look.RED
            fill.alpha = a
            canvas.drawRoundRect(left, barY - half, x(at).coerceAtLeast(left + half * 2), barY + half, half, half, fill)
            if (selected < 0) {
                fill.color = Look.BONE
                fill.alpha = a
                canvas.drawCircle(x(at).coerceIn(left + dp(8f), right - dp(8f)), barY, dp(8f) + dp(3f) * knob, fill)
            }
            if (moving) {
                bubble.alpha = a
                bubble.textAlign = Paint.Align.CENTER
                val text = clock(at)
                val w = bubble.measureText(text) / 2 + dp(18f)
                val cx = x(at).coerceIn(left + w, right - w)
                fill.color = Look.GLASS
                canvas.drawRoundRect(cx - w, barY - dp(66f), cx + w, barY - dp(22f), dp(22f), dp(22f), fill)
                canvas.drawText(text, cx, barY - dp(35f), bubble)
            }
        }
        val timeY = height - dp(54f)
        var x = left
        if (status.state == PlaybackState.PAUSED) {
            icon(canvas, R.drawable.g_pause, x + dp(8f), timeY - dp(5f), dp(18f), Look.BONE, a)
            x += dp(24f)
        }
        if (live) {
            fill.color = Look.RED
            fill.alpha = a
            canvas.drawCircle(x + dp(5f), timeY - dp(5f), dp(5f), fill)
            val behind = duration - status.positionMs
            canvas.drawText(if (duration > 0 && behind > 20_000) "Live, ${clock(behind)} behind" else "Live", x + dp(18f), timeY, time)
        } else {
            canvas.drawText(clock(at), x, timeY, time)
            if (duration > 0) {
                time.textAlign = Paint.Align.RIGHT
                canvas.drawText("-" + clock(duration - at), right, timeY, time)
                time.textAlign = Paint.Align.LEFT
            }
        }
        canvas.restore()
    }

    /** The next video, with a line that runs out. */
    private fun drawNext(canvas: Canvas, t: Float) {
        val video = next ?: return
        val w = dp(430f)
        val h = dp(132f)
        canvas.save()
        canvas.translate(width - dp(48f) - w + (w + dp(48f)) * (1 - t), height - dp(48f) - h)
        val box = RectF(0f, 0f, w, h)
        fill.color = Look.GLASS
        canvas.drawRoundRect(box, dp(26f), dp(26f), fill)
        edge.alpha = 31
        canvas.drawRoundRect(box, dp(26f), dp(26f), edge)
        val art = RectF(dp(14f), dp(14f), dp(186f), dp(111f))
        canvas.save()
        canvas.clipPath(Path().apply { addRoundRect(art, dp(14f), dp(14f), Path.Direction.CW) })
        val b = nextPicture
        if (b != null) {
            fit(b, art.left, art.top, art.width(), art.height())
            picturePaint.alpha = 255
            canvas.drawBitmap(b, matrix, picturePaint)
        } else {
            canvas.translate(art.left, art.top)
            cardRibs.setBounds(0, 0, art.width().toInt() + 1, art.height().toInt() + 1)
            cardRibs.draw(canvas)
        }
        canvas.restore()
        val left = art.right + dp(18f)
        val sec = status.upNextInSec ?: 0
        small.color = Look.RED_TEXT
        canvas.drawText("Up next in $sec", left, dp(36f), small)
        val titlePaint = TextPaint(action).apply { color = Look.BONE }
        val text = HomeShelf.displayTitle(video.title, "Video")
        val lines = StaticLayout.Builder.obtain(text, 0, text.length, titlePaint, (w - left - dp(20f)).toInt()).setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END).build()
        canvas.save()
        canvas.translate(left, dp(44f))
        lines.draw(canvas)
        canvas.restore()
        small.color = Look.SOFT
        canvas.drawText("OK to play, Back to stop", left, dp(107f), small)
        fill.color = 0x33F4EEEA
        canvas.drawRoundRect(dp(16f), h - dp(11f), w - dp(16f), h - dp(8f), dp(2f), dp(2f), fill)
        fill.color = Look.RED
        canvas.drawRoundRect(dp(16f), h - dp(11f), dp(16f) + (w - dp(32f)) * (sec / 10f).coerceIn(0f, 1f), h - dp(8f), dp(2f), dp(2f), fill)
        canvas.restore()
    }

    private fun icon(canvas: Canvas, id: Int, x: Float, y: Float, size: Float, color: Int, alpha: Int) {
        val d = icons.getOrPut(id) { Look.icon(context, id) }
        d.setTint(color)
        d.alpha = alpha
        d.setBounds((x - size / 2).toInt(), (y - size / 2).toInt(), (x + size / 2).toInt(), (y + size / 2).toInt())
        d.draw(canvas)
    }

    private fun cut(text: String, paint: TextPaint, room: Float) = TextUtils.ellipsize(text, paint, room, TextUtils.TruncateAt.END).toString()
}
