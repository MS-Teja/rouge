package com.zerobuffer.cast.tv

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.net.ConnectivityManager
import android.net.Network
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.zerobuffer.cast.protocol.HomeShelf
import com.zerobuffer.cast.protocol.PlayRequest
import com.zerobuffer.cast.protocol.Playlist
import com.zerobuffer.cast.protocol.SavedVideo
import com.zerobuffer.cast.protocol.Shows
import com.zerobuffer.cast.protocol.Series
import com.zerobuffer.cast.protocol.WatchMark
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * The TV app's own screen, for the remote alone: carry on watching, what's queued, and the playlists. The selected
 * video fills the top of the screen; Up and Down move one row, Left and Right one video.
 */
class HomeActivity : ComponentActivity() {
    private class Item(
        val id: String,
        val video: PlayRequest?,
        val title: String,
        val over: String,
        val meta: String,
        val progress: Float,
        val icon: Int,
        val open: () -> Unit,
        val more: () -> Unit,
    )

    private class Shelf(val name: String, val items: List<Item>, val box: LinearLayout, val strip: LinearLayout, val cards: List<VideoCard>, val heading: TextView) {
        var at = 0
        var asked = -1
    }

    private lateinit var root: FrameLayout
    private lateinit var backdrop: Backdrop
    private lateinit var over: TextView
    private lateinit var title: TextView
    private lateinit var meta: TextView
    private lateinit var hero: LinearLayout
    private lateinit var shelvesBox: FrameLayout
    private lateinit var welcome: LinearLayout
    private lateinit var status: TextView
    private lateinit var panel: Panel
    private var shelves = emptyList<Shelf>()
    private var row = 0
    private var held = false
    private var pressed = false
    private val shelfHeight get() = root.dp(VideoCard.HEIGHT + VideoCard.TEXT + 52)

    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = root.post { showStatus() }.let { }
        override fun onLost(network: Network) = root.post { showStatus() }.let { }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PlayerHub.init(this)
        ReceiverService.start(this)
        build()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(PlayerHub.saved, PlayerHub.queue, PlayerHub.playlists, PlayerHub.marks, ::Lists).collect(::show)
            }
        }
    }

    private class Lists(val saved: List<SavedVideo>, val queue: List<PlayRequest>, val playlists: List<Playlist>, val marks: Map<String, WatchMark>)

    override fun onStart() {
        super.onStart()
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(network)
        showStatus()
    }

    override fun onStop() {
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(network)
        super.onStop()
    }

    private fun build() {
        root = FrameLayout(this).apply {
            setBackgroundColor(0xFF000000.toInt())
            clipChildren = false
        }
        backdrop = Backdrop(this)
        root.addView(backdrop, FrameLayout.LayoutParams(MATCH_PARENT, root.dp(392), Gravity.TOP))
        over = Look.label(this, 15f, 500, Look.SOFT)
        title = Look.label(this, 36f, 600, Look.BONE, 2)
        meta = Look.label(this, 17f, 400, Look.SOFT)
        hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM
            addView(over)
            addView(title, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = root.dp(6) })
            addView(meta, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = root.dp(10) })
        }
        root.addView(hero, FrameLayout.LayoutParams(root.dp(500), root.dp(178)).apply { setMargins(root.dp(48), root.dp(62), 0, 0) })
        shelvesBox = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
        }
        root.addView(shelvesBox, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { topMargin = root.dp(SHELVES_TOP) })
        status = Look.label(this, 14f, 500, Look.BONE).apply {
            setPadding(dp(16), dp(8), dp(16), dp(9))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(20f)
                setColor(Look.GLASS)
            }
        }
        root.addView(status, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { setMargins(0, root.dp(28), root.dp(48), 0) })
        welcome = welcome()
        root.addView(welcome, FrameLayout.LayoutParams(root.dp(620), WRAP_CONTENT, Gravity.CENTER_VERTICAL).apply { marginStart = root.dp(72) })
        panel = Panel(this).apply {
            wantPicture = { video -> picture(video) { pictureArrived() } }
        }
        root.addView(panel, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setContentView(root)
    }

    private fun welcome() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        addView(Look.label(context, 44f, 600, Look.BONE, 2).apply { text = "Play something\nfrom your phone" })
        listOf("Open Rouge on your phone, on the same Wi-Fi as this TV", "Find a video on a website, or pick one from the phone", "Tap Play. Next time you can carry on from here").forEachIndexed { i, line ->
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(Look.label(context, 20f, 600, Look.RED_TEXT).apply { text = "${i + 1}" }, LinearLayout.LayoutParams(dp(34), WRAP_CONTENT))
                addView(Look.label(context, 19f, 400, Look.BONE, 2).apply { text = line })
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(if (i == 0) 30 else 16) })
        }
    }

    /**
     * On the welcome screen, where phones find this TV; the address is for the rare network where they can't find it by
     * themselves. With videos on screen it only speaks up when something is wrong.
     */
    private fun showStatus() {
        val ip = TvNetwork.lanIp()
        val overlay = Settings.canDrawOverlays(this)
        status.text = when {
            ip == null -> "No network"
            !overlay -> "Videos only start while Rouge is open"
            else -> joined(TvNetwork.deviceName(this), ip)
        }
        val light = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(if (ip != null && overlay) Look.GREEN else Look.AMBER)
            setSize(root.dp(8), root.dp(8))
        }
        status.setCompoundDrawablesRelativeWithIntrinsicBounds(light, null, null, null)
        status.compoundDrawablePadding = root.dp(9)
        status.visibility = if (shelves.isEmpty() || ip == null || !overlay) View.VISIBLE else View.GONE
    }

    // ---------------------------------------------------------------- what there is

    private fun show(lists: Lists) {
        val before = shelves.getOrNull(row)?.let { it.name to it.items.getOrNull(it.at)?.id }
        val columns = shelves.associate { it.name to it.at }
        shelvesBox.removeAllViews()
        shelves = listOfNotNull(
            shelf("Continue", Shows.current(lists.saved, lists.marks.values).sortedByDescending { it.updatedAt }.map(::resumeItem)),
            shelf("Up next", lists.queue.map(::queueItem)),
            shelf("Playlists", lists.playlists.filter { it.items.isNotEmpty() }.map { playlistItem(it, lists.marks) }),
        )
        shelves.forEachIndexed { i, s ->
            shelvesBox.addView(s.box, FrameLayout.LayoutParams(MATCH_PARENT, shelfHeight))
            s.box.translationY = (i * shelfHeight).toFloat()
        }
        val empty = shelves.isEmpty()
        welcome.visibility = if (empty) View.VISIBLE else View.GONE
        hero.visibility = if (empty) View.GONE else View.VISIBLE
        showStatus()
        if (empty) {
            backdrop.show(null, ribs = true)
            return
        }
        shelves.forEach { s -> s.at = (columns[s.name] ?: 0).coerceIn(0, s.items.lastIndex) }
        // Stay on the same video if it is still there.
        row = shelves.indexOfFirst { it.name == before?.first }.takeIf { it >= 0 } ?: 0
        shelves[row].let { s -> s.items.indexOfFirst { it.id == before?.second }.takeIf { it >= 0 }?.let { s.at = it } }
        shelves.forEach { place(it, animate = false) }
        focus(animate = false)
    }

    private fun name(request: PlayRequest) = HomeShelf.displayTitle(request.title, "Video")

    private fun resumeItem(v: SavedVideo) = Item(
        HomeShelf.resumeId(v), v.request, Shows.split(name(v.request)).first, "Continue",
        listOfNotNull(Shows.split(name(v.request)).second, if (v.durationMs > 0) "${lengthOf(v.durationMs - v.positionMs)} left" else null).joinToString(" · "), v.progress, R.drawable.g_film,
        open = { play { PlayerHub.submit(v.resumed()) } },
        more = {
            panel.open(
                name(v.request),
                listOf(
                    Panel.Row("Resume", icon = R.drawable.g_play_line) { play { PlayerHub.submit(v.resumed()) } },
                    Panel.Row("Play from the start", icon = R.drawable.g_reload) { play { PlayerHub.submit(v.request.copy(startPositionMs = 0)) } },
                    Panel.Row("Remove", icon = R.drawable.g_trash, danger = true) { PlayerHub.forget(v) },
                ),
            )
        },
    )

    private fun queueItem(q: PlayRequest) = Item(
        q.itemId ?: HomeShelf.queuedId(q), q, name(q), "Up next", lengthOf(q.durationMs), 0f, R.drawable.g_queue,
        open = { play { PlayerHub.playQueued(q) } },
        more = {
            panel.open(
                name(q),
                listOfNotNull(
                    Panel.Row("Play now", icon = R.drawable.g_play_line) { play { PlayerHub.playQueued(q) } },
                    if (PlayerHub.queue.value.firstOrNull() == q) null else Panel.Row("Play next", icon = R.drawable.g_play_next) { PlayerHub.playNextInQueue(q) },
                    Panel.Row("Remove from queue", icon = R.drawable.g_trash, danger = true) { PlayerHub.removeQueued(q) },
                ),
            )
        },
    )

    private fun playlistItem(p: Playlist, marks: Map<String, WatchMark>): Item {
        val keys = p.items.map { it.key }
        val next = Series.nextIndex(keys, marks::get)
        val count = if (p.items.size == 1) "1 video" else "${p.items.size} videos"
        val mark = p.items[next].key?.let(marks::get)
        val names = Series.episodeNames(p.items.map { it.title })
        return Item(
            p.id, p.items[next], p.name, "Playlist",
            if (Series.started(keys, marks::get)) joined(names[next], "${next + 1} of ${p.items.size}") else count,
            if (mark != null && !mark.finished && mark.durationMs > 0) mark.positionMs.toFloat() / mark.durationMs else 0f, R.drawable.g_playlist,
            open = { panel.openEpisodes(p) { i -> play { PlayerHub.playPlaylist(p, i) } } },
            more = {
                panel.open(
                    p.name,
                    listOf(
                        Panel.Row(if (Series.started(keys, marks::get)) "Resume ${names[next]}" else "Play", icon = R.drawable.g_play_line) { play { PlayerHub.playPlaylist(p) } },
                        Panel.Row("Start the series over", icon = R.drawable.g_reload) {
                            PlayerHub.forgetProgress(p)
                            play { PlayerHub.playPlaylist(p, 0, fromStart = true) }
                        },
                    ),
                )
            },
        )
    }

    private fun play(load: () -> Unit) {
        load()
        startActivity(Intent(this, PlayerActivity::class.java))
    }

    private fun shelf(name: String, all: List<Item>): Shelf? {
        if (all.isEmpty()) return null
        val items = all.take(MAX_CARDS)
        val heading = Look.label(this, 19f, 600, Look.BONE).apply {
            text = name
            setPadding(dp(48), 0, 0, 0)
        }
        val cards = items.map { VideoCard(this, it.title, it.progress, it.icon) }
        val strip = LinearLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            setPadding(dp(48), 0, dp(48), 0)
            cards.forEach { addView(it, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(GAP) }) }
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            addView(heading)
            addView(strip, LinearLayout.LayoutParams(items.size * dp(VideoCard.WIDTH + GAP) + dp(96), WRAP_CONTENT).apply { topMargin = dp(14) })
        }
        return Shelf(name, items, box, strip, cards, heading)
    }

    // ---------------------------------------------------------------- moving around

    private fun place(s: Shelf, animate: Boolean) {
        val step = root.dp(VideoCard.WIDTH + GAP)
        val most = (s.cards.size * step - root.dp(GAP) + root.dp(96) - resources.displayMetrics.widthPixels).coerceAtLeast(0)
        val x = -(s.at * step).coerceAtMost(most).toFloat()
        s.strip.animate().cancel()
        if (animate) s.strip.animate().translationX(x).setDuration(260).setInterpolator(Look.curve).start() else s.strip.translationX = x
        // Pictures only for what can be seen soon.
        for (i in (s.at - 5).coerceAtLeast(0)..(s.at + 7).coerceAtMost(s.cards.lastIndex)) {
            if (i <= s.asked) continue
            val video = s.items[i].video ?: continue
            Pictures.peek(video)?.let { s.cards[i].setPicture(it, animate = false) } ?: picture(video) { s.cards[i].setPicture(it, animate = true) }
            s.asked = i
        }
    }

    private fun picture(video: PlayRequest, use: (Bitmap) -> Unit) {
        lifecycleScope.launch { Pictures.load(this@HomeActivity, video)?.let(use) }
    }

    private fun focus(animate: Boolean) {
        val s = shelves.getOrNull(row) ?: return
        shelves.forEachIndexed { i, other ->
            val y = ((i - row) * shelfHeight).toFloat()
            val alpha = if (i < row) 0f else if (i == row) 1f else 0.55f
            other.box.animate().cancel()
            if (animate) other.box.animate().translationY(y).alpha(alpha).setDuration(300).setInterpolator(Look.curve).start()
            else {
                other.box.translationY = y
                other.box.alpha = alpha
            }
        }
        s.cards[s.at].requestFocus()
        val item = s.items[s.at]
        val changed = title.text.toString() != item.title || over.text.toString() != item.over
        over.text = item.over
        title.text = item.title
        meta.text = item.meta
        if (changed && animate) {
            hero.animate().cancel()
            hero.alpha = 0f
            hero.translationX = root.dp(14f)
            hero.animate().alpha(1f).translationX(0f).setDuration(240).setInterpolator(Look.curve).start()
        }
        val known = item.video?.let(Pictures::peek)
        backdrop.show(known, ribs = known == null)
        if (known == null && item.video != null) picture(item.video) { if (shelves.getOrNull(row)?.let { r -> r.items[r.at].id } == item.id) backdrop.show(it, ribs = false) }
    }

    // Overriding the public Activity method; lint mistakes it for androidx's restricted variant.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (panel.isOpen && panel.key(event)) return true
        val s = shelves.getOrNull(row) ?: return super.dispatchKeyEvent(event)
        val down = event.action == KeyEvent.ACTION_DOWN
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) {
                val to = s.at + if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
                if (to in s.cards.indices) {
                    s.at = to
                    place(s, animate = true)
                    focus(animate = true)
                }
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> if (down) {
                val to = row + if (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) 1 else -1
                if (to in shelves.indices) {
                    row = to
                    focus(animate = true)
                }
            }
            // A short press opens; holding it, or Menu, shows what else can be done.
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> if (down) {
                if (event.repeatCount == 0) {
                    pressed = true
                    held = false
                } else if (pressed && !held && event.eventTime - event.downTime > HOLD_MS) {
                    held = true
                    s.items[s.at].more()
                }
            } else {
                if (pressed && !held) s.items[s.at].open()
                pressed = false
            }
            KeyEvent.KEYCODE_MENU -> if (down && event.repeatCount == 0) s.items[s.at].more()
            KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (down && event.repeatCount == 0) s.items[s.at].open()
            else -> return super.dispatchKeyEvent(event)
        }
        return true
    }

    private companion object {
        const val SHELVES_TOP = 268
        const val GAP = 20
        const val MAX_CARDS = 40
        const val HOLD_MS = 500L
    }
}

/** The episodes of a playlist, on the one that is next. */
fun Panel.openEpisodes(p: Playlist, onPick: (Int) -> Unit) {
    val marks = PlayerHub.marks.value
    val next = PlayerHub.nextIn(p)
    val names = Series.episodeNames(p.items.map { it.title })
    open(
        p.name,
        p.items.mapIndexed { i, e ->
            val mark = e.key?.let(marks::get)
            val length = lengthOf(e.durationMs.takeIf { it > 0 } ?: mark?.durationMs ?: 0)
            val part = if (mark != null && !mark.finished && mark.durationMs > 0) mark.positionMs.toFloat() / mark.durationMs else 0f
            Panel.Row(
                names[i],
                detail = if (mark?.finished == true) "Watched" else if (part > 0.01f) "${lengthOf(mark!!.durationMs - mark.positionMs)} left" else length,
                dim = mark?.finished == true, progress = if (part > 0.01f) part else 0f, video = e,
            ) { onPick(i) }
        },
        at = next,
    )
}

/** The picture of the selected video behind everything, melting into the black on the left and below. */
@SuppressLint("ViewConstructor")
private class Backdrop(context: Context) : View(context) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val sideways = Paint()
    private val down = Paint()
    private val ribs = Ribs(dp(26f), 0.62f)
    private val matrix = Matrix()
    private var now: Bitmap? = null
    private var before: Bitmap? = null
    private var ribsNow = true
    private var ribsBefore = true
    private var t = 1f
    private var change: ValueAnimator? = null

    fun show(bitmap: Bitmap?, ribs: Boolean) {
        if (bitmap === now && ribs == ribsNow) return
        before = now
        ribsBefore = ribsNow
        now = bitmap
        ribsNow = ribs
        change?.cancel()
        change = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 380
            addUpdateListener {
                t = it.animatedValue as Float
                if (t == 1f) before = null
                invalidate()
            }
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) {
        val left = w * 0.3f
        sideways.shader = LinearGradient(left, 0f, w * 0.78f, 0f, intArrayOf(0xFF000000.toInt(), 0xB3000000.toInt(), 0x1A000000), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        down.shader = LinearGradient(0f, h * 0.3f, 0f, h.toFloat(), intArrayOf(0x00000000, 0xA6000000.toInt(), 0xFF000000.toInt()), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
        ribs.setBounds(left.toInt(), 0, w, h)
    }

    override fun onDraw(canvas: Canvas) {
        if (t < 1f) paint(canvas, before, ribsBefore, 1f)
        paint(canvas, now, ribsNow, t)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), sideways)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), down)
    }

    private fun paint(canvas: Canvas, bitmap: Bitmap?, withRibs: Boolean, alpha: Float) {
        val left = width * 0.3f
        if (bitmap != null) {
            val scale = maxOf((width - left) / bitmap.width, height.toFloat() / bitmap.height)
            matrix.setScale(scale, scale)
            matrix.postTranslate(left + (width - left - bitmap.width * scale) / 2, (height - bitmap.height * scale) * 0.3f)
            paint.alpha = (255 * alpha).toInt()
            canvas.save()
            canvas.clipRect(left, 0f, width.toFloat(), height.toFloat())
            canvas.drawBitmap(bitmap, matrix, paint)
            canvas.restore()
        } else if (withRibs) {
            if (alpha >= 1f) return ribs.draw(canvas)
            val layer = canvas.saveLayerAlpha(left, 0f, width.toFloat(), height.toFloat(), (255 * alpha).toInt())
            ribs.draw(canvas)
            canvas.restoreToCount(layer)
        }
    }
}
