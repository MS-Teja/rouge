package com.zerobuffer.cast.tv

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.view.Display
import android.view.KeyEvent
import android.view.SurfaceView
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.core.content.res.ResourcesCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import com.zerobuffer.cast.protocol.ControlAction
import com.zerobuffer.cast.protocol.ControlRequest
import com.zerobuffer.cast.protocol.HomeShelf
import com.zerobuffer.cast.protocol.PlayRequest
import com.zerobuffer.cast.protocol.PlaybackState
import com.zerobuffer.cast.protocol.PlayerStatus
import com.zerobuffer.cast.protocol.TrackType
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Full-screen video. Shares the player owned by [PlayerHub].
 *
 * The remote: OK pauses, Left and Right skip 10 seconds (hold to go further), Up reaches the buttons, Back closes
 * what is open and then leaves.
 */
@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {
    private companion object {
        const val FIRST_STILL_MS = 20_000L
    }

    private lateinit var playerView: PlayerView
    private lateinit var controls: PlayerOverlay
    private lateinit var panel: Panel
    private var wifiLock: WifiManager.WifiLock? = null
    private var attachedPlayer: ExoPlayer? = null
    private var lastStatus = PlayerStatus()
    /** The video whose picture has been on screen; anything else is still loading. */
    private var shownUrl: String? = null
    private val onPlayerCreated: (ExoPlayer) -> Unit = { attach(it) }
    private var closing: Runnable? = null
    private val onLeavingVideo: () -> Unit = { captureStill() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PlayerHub.init(this)
        ReceiverService.start(this)

        playerView = PlayerView(this).apply {
            useController = false
            isFocusable = false
            setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
        }
        controls = PlayerOverlay(this).apply {
            onSeek = { control(ControlAction.SEEK, it) }
            wantPicture = { video, use -> lifecycleScope.launch { Pictures.load(this@PlayerActivity, video)?.let(use) } }
        }
        panel = Panel(this).apply {
            wantPicture = { video -> lifecycleScope.launch { if (Pictures.load(this@PlayerActivity, video) != null) pictureArrived() } }
            onClosed = { controls.stay() }
        }
        setContentView(
            FrameLayout(this).apply {
                setBackgroundColor(Color.BLACK)
                addView(playerView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                addView(controls, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                addView(panel, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            },
        )
        styleSubtitles(PlayerHub.subtitleSize.value)

        PlayerHub.onPlayerCreated = onPlayerCreated
        PlayerHub.onLeavingVideo = onLeavingVideo
        PlayerHub.player?.let { attach(it) }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { PlayerHub.status.collect(::render) }
                launch { PlayerHub.subtitleSize.collect(::styleSubtitles) }
            }
        }
    }

    private fun control(action: ControlAction, value: Long = 0) = PlayerHub.control(ControlRequest(action, value))

    private fun render(status: PlayerStatus) {
        lastStatus = status
        val request = PlayerHub.currentRequest
        if (status.state == PlaybackState.PLAYING) shownUrl = status.url
        controls.render(status, request, line(request, status), loading = status.state == PlaybackState.BUFFERING && shownUrl != status.url, next = PlayerHub.queue.value.firstOrNull())
        keepAwake(status)
        closeWhenDone(status)
    }

    /** Under the title: which episode, or where it comes from. */
    private fun line(request: PlayRequest?, status: PlayerStatus): String {
        val list = request?.playlistId?.let { id -> PlayerHub.playlists.value.firstOrNull { it.id == id } }
        val at = list?.items?.indexOfFirst { it.key == request.key } ?: -1
        return joined(
            if (list != null && at >= 0) "${list.name}, ${at + 1} of ${list.items.size}" else null,
            if (status.speed != 1f) "${if (status.speed % 1f == 0f) status.speed.toInt() else status.speed}×" else null,
        )
    }

    /** Only a running video keeps the TV awake; paused, stopped or failed ones let it sleep as usual. */
    private fun keepAwake(status: PlayerStatus) {
        val busy = status.state == PlaybackState.PLAYING || status.state == PlaybackState.BUFFERING || status.upNext != null
        if (busy) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /** Goes back to where you were once a cast is stopped or over, instead of sitting on a blank player. */
    private fun closeWhenDone(status: PlayerStatus) {
        val delayMs = when {
            status.upNext != null -> null
            status.state == PlaybackState.IDLE -> 1_500L
            status.state == PlaybackState.ENDED -> 8_000L
            else -> null
        }
        if (delayMs == null) {
            closing?.let(playerView::removeCallbacks)
            closing = null
        } else if (closing == null) {
            closing = Runnable { finish() }.also { playerView.postDelayed(it, delayMs) }
        }
    }

    /** Bigger, outlined subtitles that stay readable from the couch. */
    private fun styleSubtitles(sizePercent: Int) {
        val view: SubtitleView = playerView.subtitleView ?: return
        view.setApplyEmbeddedStyles(false)
        view.setApplyEmbeddedFontSizes(false)
        view.setStyle(CaptionStyleCompat(Color.WHITE, 0x66000000, Color.TRANSPARENT, CaptionStyleCompat.EDGE_TYPE_OUTLINE, Color.BLACK, ResourcesCompat.getFont(this, R.font.outfit)))
        view.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * sizePercent / 100f)
    }

    private fun attach(player: ExoPlayer) {
        if (attachedPlayer === player) return
        attachedPlayer?.removeListener(frameRateMatcher)
        attachedPlayer?.removeListener(stillTaker)
        playerView.player = player
        player.addListener(frameRateMatcher)
        player.addListener(stillTaker)
        attachedPlayer = player
    }

    override fun onStart() {
        super.onStart()
        acquireWifiLock()
        PlayerHub.player?.let { attach(it) }
        PlayerHub.onUiStarted(this)
    }

    override fun onPause() {
        // Home button and the like; finish() has its own capture, taken before playback stops.
        if (!isFinishing && PlayerHub.isUiOwner(this)) captureStill()
        super.onPause()
    }

    override fun onStop() {
        PlayerHub.onUiStopped(this)
        wifiLock?.takeIf { it.isHeld }?.release()
        super.onStop()
    }

    override fun onDestroy() {
        if (PlayerHub.onPlayerCreated === onPlayerCreated) PlayerHub.onPlayerCreated = null
        if (PlayerHub.onLeavingVideo === onLeavingVideo) PlayerHub.onLeavingVideo = null
        playerView.removeCallbacks(timedStill)
        attachedPlayer?.removeListener(stillTaker)
        closing?.let(playerView::removeCallbacks)
        attachedPlayer?.removeListener(frameRateMatcher)
        playerView.player = null
        super.onDestroy()
    }

    // ---------------------------------------------------------------- remote

    private var okPressed = false

    // Overriding the public Activity method; lint mistakes it for androidx's restricted variant.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        val first = down && event.repeatCount == 0
        when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_SPACE -> return true.also { if (first) toggle() }
            KeyEvent.KEYCODE_MEDIA_PLAY -> return true.also { if (first) control(ControlAction.PLAY) }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> return true.also { if (first) control(ControlAction.PAUSE) }
            KeyEvent.KEYCODE_MEDIA_STOP -> return true.also { if (first) finish() }
            KeyEvent.KEYCODE_MEDIA_NEXT -> return true.also { if (first) if (lastStatus.queueIds.isNotEmpty()) PlayerHub.next() else skip(1, 0) }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> return true.also { if (first) control(ControlAction.SEEK, 0) }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> return true.also { if (down) skip(1, event.repeatCount) }
            KeyEvent.KEYCODE_MEDIA_REWIND -> return true.also { if (down) skip(-1, event.repeatCount) }
        }
        if (panel.isOpen && panel.key(event)) return true
        when (event.keyCode) {
            KeyEvent.KEYCODE_CAPTIONS -> if (first && lastStatus.state != PlaybackState.ERROR) subtitles()
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO -> if (first) controls.showButtons()
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER ->
                if (first) okPressed = true
                else if (!down && okPressed) {
                    okPressed = false
                    ok()
                }
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> if (!down && !event.isCanceled) {
                when {
                    lastStatus.upNextInSec != null -> PlayerHub.cancelUpNext()
                    controls.back() -> Unit
                    else -> finish()
                }
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> if (down) if (controls.onButtons) controls.moveButton(-1) else skip(-1, event.repeatCount)
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) if (controls.onButtons) controls.moveButton(1) else skip(1, event.repeatCount)
            KeyEvent.KEYCODE_DPAD_UP -> if (first && lastStatus.state != PlaybackState.ERROR) controls.up()
            KeyEvent.KEYCODE_DPAD_DOWN -> if (first) controls.down()
            else -> return super.dispatchKeyEvent(event)
        }
        return true
    }

    private fun ok() {
        val button = controls.selectedButton
        when {
            lastStatus.upNextInSec != null -> PlayerHub.next()
            lastStatus.state == PlaybackState.ERROR -> control(ControlAction.PLAY)
            controls.commit() -> Unit // the place you were moving to
            button != null -> press(button)
            else -> toggle()
        }
    }

    private fun toggle() {
        controls.commit()
        control(ControlAction.TOGGLE)
        controls.show()
    }

    /** One press is 10 seconds. The longer you hold, the bigger the steps. */
    private fun skip(direction: Int, repeats: Int) {
        val player = attachedPlayer ?: return
        if (lastStatus.durationMs <= 0 || (lastStatus.isLive && !player.isCurrentMediaItemSeekable)) return controls.show()
        val step = when {
            repeats < 8 -> 10_000L
            repeats < 24 -> 20_000L
            else -> 60_000L
        }
        controls.move(direction * step)
    }

    private fun press(button: PlayerOverlay.Button) = when (button) {
        PlayerOverlay.Button.QUEUE -> queue()
        PlayerOverlay.Button.SUBTITLES -> subtitles()
        PlayerOverlay.Button.SOUND -> sound()
        PlayerOverlay.Button.SPEED -> speed()
        PlayerOverlay.Button.LIVE -> control(ControlAction.GO_LIVE)
    }

    private fun open(title: String, rows: List<Panel.Row>, at: Int, note: String? = null) {
        controls.hold()
        panel.open(title, rows, at, note)
    }

    private fun queue() {
        val request = PlayerHub.currentRequest
        val list = request?.playlistId?.let { id -> PlayerHub.playlists.value.firstOrNull { it.id == id } }
        val waiting = PlayerHub.queue.value
        val rows = waiting.map { q ->
            Panel.Row(HomeShelf.displayTitle(q.title, "Video"), detail = lengthOf(q.durationMs).ifEmpty { null }, video = q) { PlayerHub.playQueued(q) }
        } + listOfNotNull(list?.let { p ->
            Panel.Row("All of ${p.name}", icon = R.drawable.g_playlist, stay = true) { panel.openEpisodes(p) { i -> PlayerHub.playPlaylist(p, i) } }
        })
        if (rows.isEmpty()) open("Up next", listOf(Panel.Row("Nothing after this", detail = "Add videos from your phone", icon = R.drawable.g_phone) { }), 0)
        else open("Up next", rows, 0)
    }

    private fun subtitles() {
        val s = lastStatus
        val tracks = s.tracks.filter { it.type == TrackType.TEXT }
        val onPhone = PlayerHub.currentRequest?.subtitle?.url?.contains("/sub/") == true
        val rows = listOf(Panel.Row("Off", chosen = !s.subtitlesOn) { control(ControlAction.SELECT_TRACK, -1) }) +
            tracks.map { t -> Panel.Row(t.label, chosen = s.subtitlesOn && t.selected) { control(ControlAction.SELECT_TRACK, t.id) } } +
            listOfNotNull(
                if (tracks.isEmpty()) null else Panel.Row("Size", detail = "${s.subtitleSizePercent}%", adjust = { by ->
                    val size = (PlayerHub.subtitleSize.value + by * 10).coerceIn(50, 200)
                    control(ControlAction.SUBTITLE_SIZE, size.toLong())
                    "$size%"
                }),
                if (!onPhone) null else Panel.Row("Timing", detail = timing(s.subtitleDelayMs), adjust = delayBy(s.subtitleDelayMs)),
            )
        open("Subtitles", rows, rows.indexOfFirst { it.chosen }, if (tracks.isEmpty()) "This video has none. Your phone can find some online: open what's playing there and tap Subtitles." else null)
    }

    private fun delayBy(start: Long): (Int) -> String {
        var delay = start
        return { by ->
            delay = (delay + by * 250).coerceIn(-60_000, 60_000)
            control(ControlAction.SUBTITLE_DELAY, delay)
            timing(delay)
        }
    }

    private fun timing(ms: Long) = if (ms == 0L) "In step" else "%.2f s %s".format(abs(ms) / 1000f, if (ms > 0) "later" else "earlier")

    private fun sound() {
        val s = lastStatus
        val audio = s.tracks.filter { it.type == TrackType.AUDIO }
        val video = s.tracks.filter { it.type == TrackType.VIDEO }.sortedByDescending { it.label.removeSuffix("p").toIntOrNull() ?: 0 }
        val fixed = video.count { it.selected } == 1
        // One soundtrack is no choice.
        val rows = audio.takeIf { it.size > 1 }.orEmpty().map { t -> Panel.Row(t.label, icon = R.drawable.g_audio, chosen = t.selected) { control(ControlAction.SELECT_TRACK, t.id) } } +
            if (video.size < 2) emptyList() else listOf(Panel.Row("Best picture", icon = R.drawable.g_film, chosen = !fixed) { control(ControlAction.SELECT_TRACK, -2) }) +
                video.map { t -> Panel.Row(t.label, icon = R.drawable.g_film, chosen = fixed && t.selected) { control(ControlAction.SELECT_TRACK, t.id) } }
        val name = if (audio.size > 1 && video.size > 1) "Sound and picture" else if (audio.size > 1) "Sound" else "Picture"
        if (rows.isEmpty()) open(name, listOf(Panel.Row("This video has one picture and one sound") { }), 0, s.videoInfo)
        else open(name, rows, rows.indexOfFirst { it.chosen }.coerceAtLeast(0), s.videoInfo)
    }

    private fun speed() {
        val steps = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)
        open(
            "Speed",
            steps.map { v -> Panel.Row(if (v == 1f) "Normal" else "${if (v % 1f == 0f) v.toInt() else v}×", chosen = abs(lastStatus.speed - v) < 0.01f) { control(ControlAction.SPEED, (v * 100).toLong()) } },
            steps.indexOfFirst { abs(lastStatus.speed - it) < 0.01f }.coerceAtLeast(0),
        )
    }

    private fun acquireWifiLock() {
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        else @Suppress("DEPRECATION") WifiManager.WIFI_MODE_FULL_HIGH_PERF
        if (wifiLock == null) {
            wifiLock = wifi.createWifiLock(mode, "ZeroBufferTv:playback").apply { setReferenceCounted(false) }
        }
        wifiLock?.acquire()
    }

    // ---- Stills for the home screen shelf: 20 s into a video, on pause and on the way out ----

    private var frameShown = false
    private var timedStillTaken = false
    private val timedStill = Runnable {
        timedStillTaken = true
        captureStill()
    }

    private val stillTaker = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            frameShown = true
            shownUrl = PlayerHub.currentRequest?.url
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            frameShown = false
            timedStillTaken = false
            playerView.removeCallbacks(timedStill)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            playerView.removeCallbacks(timedStill)
            if (isPlaying && !timedStillTaken) playerView.postDelayed(timedStill, FIRST_STILL_MS)
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady) captureStill()
        }
    }

    private fun captureStill() {
        val player = attachedPlayer ?: return
        val request = PlayerHub.currentRequest ?: return
        // Nothing to picture before the first frame; after the end it is only credits or black.
        if (!frameShown || player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) return
        val surface = playerView.videoSurfaceView as? SurfaceView ?: return
        Stills.capture(surface, HomeShelf.stillName(request))
    }

    // ---- Match the TV refresh rate to the video (24p films on a 24 Hz mode, no judder) ----

    private val frameRateMatcher = object : Player.Listener {
        override fun onTracksChanged(tracks: Tracks) {
            val format = selectedVideoFormat(tracks) ?: return
            if (format.frameRate != Format.NO_VALUE.toFloat() && format.frameRate > 0f) matchDisplayMode(format.frameRate)
        }
    }

    private fun selectedVideoFormat(tracks: Tracks): Format? {
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_VIDEO) continue
            for (i in 0 until group.length) if (group.isTrackSelected(i)) return group.getTrackFormat(i)
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun currentDisplay(): Display? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display else windowManager.defaultDisplay

    private fun matchDisplayMode(fps: Float) {
        val display = currentDisplay() ?: return
        val current = display.mode
        val sameSize = display.supportedModes.filter {
            it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight
        }
        fun score(refresh: Float): Int? {
            val ratio = refresh / fps
            val multiple = ratio.roundToInt()
            if (multiple < 1 || multiple > 4) return null
            if (abs(ratio - multiple) > 0.01f) return null
            return multiple // 1x is best, then 2x, ...
        }
        val best = sameSize.mapNotNull { mode -> score(mode.refreshRate)?.let { mode to it } }
            .minByOrNull { it.second }?.first ?: return
        if (best.modeId == current.modeId) return
        window.attributes = window.attributes.apply { preferredDisplayModeId = best.modeId }
    }

    override fun finish() {
        // Restore the default display mode when leaving.
        window.attributes = window.attributes.apply { preferredDisplayModeId = 0 }
        // Hand the player back now: a cast arriving while this screen closes opens a fresh one.
        PlayerHub.onUiFinished(this)
        super.finish()
    }
}
