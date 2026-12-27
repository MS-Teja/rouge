package com.zerobuffer.cast.tv

import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.edit
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import com.zerobuffer.cast.protocol.ContinueWatching
import com.zerobuffer.cast.protocol.ControlAction
import com.zerobuffer.cast.protocol.ControlRequest
import com.zerobuffer.cast.protocol.MediaTypes
import com.zerobuffer.cast.protocol.PlayRequest
import com.zerobuffer.cast.protocol.Playlist
import com.zerobuffer.cast.protocol.PlaylistsRequest
import com.zerobuffer.cast.protocol.ResumePolicy
import com.zerobuffer.cast.protocol.Series
import com.zerobuffer.cast.protocol.WatchMark
import com.zerobuffer.cast.protocol.PlaybackState
import com.zerobuffer.cast.protocol.PlayerStatus
import com.zerobuffer.cast.protocol.Protocol
import com.zerobuffer.cast.protocol.QueueRequest
import com.zerobuffer.cast.protocol.SavedVideo
import com.zerobuffer.cast.protocol.TrackInfo
import com.zerobuffer.cast.protocol.TrackType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer

/**
 * Process-wide owner of the single ExoPlayer. Shared by [ReceiverService] (network side) and
 * [PlayerActivity] (UI side). All player access happens on the main thread.
 */
@OptIn(UnstableApi::class)
object PlayerHub {
    private const val TAG = "ZbPlayerHub"
    private const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Mobile Safari/537.36"
    private const val MAX_RETRIES = 3
    private const val FROZEN_MS = 8_000L
    private const val MAX_REVIVALS = 2
    /** SELECT_TRACK value that returns video to adaptive quality. */
    private const val AUTO_QUALITY = -2L
    private const val COUNTDOWN_SEC = 10
    private const val SAVE_EVERY_MS = 10_000L
    private const val PREFS = "receiver"
    private const val PREF_CONTINUE = "continue_watching"
    private const val PREF_QUEUE = "queue"
    /** In files of their own: "receiver" is rewritten every few seconds while a video plays. */
    private const val PLAYLIST_PREFS = "playlists"
    private const val PREF_PLAYLISTS = "all"
    private const val PREF_MARKS = "marks"
    private const val MARKS_EVERY_MS = 60_000L
    private val savedSerializer = ListSerializer(SavedVideo.serializer())

    private val main = Handler(Looper.getMainLooper())
    private lateinit var appContext: Context
    private lateinit var httpFactory: DefaultHttpDataSource.Factory
    private var ticking = false

    var player: ExoPlayer? = null
        private set

    private val _status = MutableStateFlow(PlayerStatus())
    val status: StateFlow<PlayerStatus> = _status.asStateFlow()

    /** Subtitle size (percent of default) for [PlayerActivity] to apply to its SubtitleView. */
    private val _subtitleSize = MutableStateFlow(115)
    val subtitleSize: StateFlow<Int> = _subtitleSize.asStateFlow()

    /** True while [PlayerActivity] is started (video surface available). */
    @Volatile var playerUiVisible = false
        private set

    private var current: PlayRequest? = null
    /** A new item was prepared in the background; start playing as soon as the UI is visible. */
    private var startWhenVisible = false
    private var waitingMessage: String? = null
    private var lastError: String? = null
    private var retries = 0
    private var subtitleDelayMs = 0L
    private var upNext: String? = null

    // ---- queue and "Continue watching", kept on the TV so neither needs the phone to stay awake
    private val _queue = MutableStateFlow<List<PlayRequest>>(emptyList())
    val queue: StateFlow<List<PlayRequest>> = _queue.asStateFlow()
    private var autoPlay = true
    private var queueRev = 0L
    private var countdownSec: Int? = null
    private val _saved = MutableStateFlow<List<SavedVideo>>(emptyList())
    val saved: StateFlow<List<SavedVideo>> = _saved.asStateFlow()
    private var lastSavedAt = 0L

    /** Copies of the phone's playlists, and how far everything was watched. */
    private val _playlists = MutableStateFlow<List<Playlist>>(emptyList())
    val playlists: StateFlow<List<Playlist>> = _playlists.asStateFlow()
    private val _marks = MutableStateFlow<Map<String, WatchMark>>(emptyMap())
    val marks: StateFlow<Map<String, WatchMark>> = _marks.asStateFlow()
    private var marksStoredAt = 0L

    /** The video being played or loaded. */
    val currentRequest: PlayRequest? get() = current

    /** Set by [PlayerActivity]: the video on screen is about to be replaced or stopped. */
    var onLeavingVideo: (() -> Unit)? = null

    /** The [PlayerActivity] on screen. A closing one must not stop what a newer one is playing. */
    private var uiOwner: Any? = null

    /** Brings [PlayerActivity] to the front; set by [ReceiverService]. */
    var launchUi: (() -> Unit)? = null

    /** Called whenever the player instance is (re)created so the activity can attach to it. */
    var onPlayerCreated: ((ExoPlayer) -> Unit)? = null

    fun init(context: Context) {
        load(context)
        if (ticking) return
        ticking = true
        main.post(ticker)
    }

    /** Main thread. Reads the lists only, for callers that don't play anything (the home screen shelf). */
    fun load(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        runCatching {
            prefs().getString(PREF_CONTINUE, null)?.let { _saved.value = Protocol.json.decodeFromString(savedSerializer, it) }
        }.onFailure { Log.w(TAG, "Ignoring an unreadable watch list", it) }
        runCatching {
            prefs().getString(PREF_QUEUE, null)?.let { json ->
                val stored = Protocol.json.decodeFromString(QueueRequest.serializer(), json)
                _queue.value = stored.items
                autoPlay = stored.autoPlay
                queueRev = stored.rev
            }
        }.onFailure { Log.w(TAG, "Ignoring an unreadable queue", it) }
        runCatching {
            val stored = playlistPrefs()
            stored.getString(PREF_PLAYLISTS, null)?.let { _playlists.value = Protocol.json.decodeFromString(ListSerializer(Playlist.serializer()), it) }
            stored.getString(PREF_MARKS, null)?.let { json ->
                _marks.value = Protocol.json.decodeFromString(ListSerializer(WatchMark.serializer()), json).associateBy { it.key }
            }
        }.onFailure { Log.w(TAG, "Ignoring unreadable playlists", it) }
        ShelfChanges.start(appContext)
    }

    /** Any thread. Blocks until the stored lists are in memory, so a following [load] does no disk work. */
    fun preload(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains(PREF_QUEUE)
        context.getSharedPreferences(PLAYLIST_PREFS, Context.MODE_PRIVATE).contains(PREF_MARKS)
    }

    private fun prefs() = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun playlistPrefs() = appContext.getSharedPreferences(PLAYLIST_PREFS, Context.MODE_PRIVATE)

    // ---------------------------------------------------------------- network side (any thread)

    /**
     * Starts loading right away (overlapping the network fetch with the activity launch) and plays as
     * soon as the player UI is visible. Returns true if the UI is already showing.
     */
    fun submit(request: PlayRequest): Boolean {
        val visible = playerUiVisible
        main.post { start(request) }
        return visible
    }

    fun control(request: ControlRequest) = main.post { handleControl(request) }

    fun queueSnapshot() = QueueRequest(_queue.value, autoPlay, queueRev)

    /** Main thread. Replaces the "Up next" list; starts counting down if the current video is already over. */
    fun setQueue(request: QueueRequest) {
        autoPlay = request.autoPlay
        queueRev = request.rev
        // The phone may not know yet that we moved on to one of these.
        val playing = current?.itemId
        updateQueue(if (playing == null) request.items else request.items.filterNot { it.itemId == playing })
        if (_queue.value.isEmpty() || !autoPlay) cancelCountdown() else if (current != null && isOver()) startCountdown()
        publish()
    }

    // ---------------------------------------------------------------- playlists (main thread)

    fun setPlaylists(request: PlaylistsRequest) {
        _playlists.value = request.playlists
        var all = _marks.value
        request.marks.forEach { all = Series.record(all, it) }
        _marks.value = Series.forget(all, request.forgotten, request.playlists.flatMapTo(HashSet()) { p -> p.items.mapNotNull { it.key } })
        store(_saved.value.filterNot { request.forgotten.covers(it.request.key, it.updatedAt) })
        playlistPrefs().edit {
            putString(PREF_PLAYLISTS, Protocol.json.encodeToString(ListSerializer(Playlist.serializer()), request.playlists))
        }
        storeMarks()
        ShelfChanges.schedule()
    }

    private fun storeMarks() {
        marksStoredAt = System.currentTimeMillis()
        playlistPrefs().edit { putString(PREF_MARKS, Protocol.json.encodeToString(ListSerializer(WatchMark.serializer()), _marks.value.values.toList())) }
    }

    /** Where to carry on in [list]. */
    fun nextIn(list: Playlist): Int = Series.nextIndex(list.items.map { it.key }, _marks.value::get)

    /** Plays [list] from [index]: that episode from where it was left, then the others, then whatever was queued by hand. */
    fun playPlaylist(list: Playlist, index: Int = nextIn(list), fromStart: Boolean = false) {
        var id = System.currentTimeMillis()
        // Ids are numbers because the phone reads them as such.
        val episodes = list.items.map { it.copy(itemId = (id++).toString(), playlistId = list.id) }
        val episode = episodes.getOrNull(index) ?: return
        val mark = episode.key?.let(_marks.value::get)
        val from = if (fromStart || mark == null) 0L else ResumePolicy.resumeFrom(mark.positionMs, mark.durationMs, isLive = false) ?: 0L
        changeQueue(Series.queueAfter(episodes, index, _queue.value) { it.playlistId != null })
        start(episode.copy(startPositionMs = from))
    }

    fun forgetProgress(list: Playlist) {
        // Kept as "not started", so the phone learns of it too.
        val now = System.currentTimeMillis()
        _marks.value = _marks.value + list.items.mapNotNull { it.key }.associateWith { WatchMark(it, 0, _marks.value[it]?.durationMs ?: 0, now) }
        storeMarks()
        ShelfChanges.schedule()
    }

    /** A change made with the TV's remote. The new number tells the phone to fetch the list. */
    private fun changeQueue(items: List<PlayRequest>) {
        queueRev = System.currentTimeMillis()
        updateQueue(items)
        publish()
    }

    fun playNextInQueue(request: PlayRequest) = main.post { changeQueue(listOf(request) + (_queue.value - request)) }

    /** Plays the next queued video now. */
    fun next() = main.post { playNext() }

    fun removeQueued(request: PlayRequest) = main.post {
        updateQueue(_queue.value - request)
        if (_queue.value.isEmpty()) cancelCountdown()
        publish()
    }

    private fun updateQueue(items: List<PlayRequest>) {
        _queue.value = items
        prefs().edit { putString(PREF_QUEUE, Protocol.json.encodeToString(QueueRequest.serializer(), queueSnapshot())) }
        ShelfChanges.schedule()
    }

    /** Plays one queued video now; the ones before it stay queued. */
    fun playQueued(request: PlayRequest) = main.post { start(request) }

    fun cancelUpNext() = main.post {
        cancelCountdown()
        publish()
    }

    fun forget(video: SavedVideo) = main.post { store(ContinueWatching.remove(_saved.value, video.id)) }

    /** Shown to the phone while a request waits because the TV could not bring the player up by itself. */
    fun setWaitingForUi(message: String) = main.post {
        if (startWhenVisible && !playerUiVisible) {
            waitingMessage = message
            publish()
        }
    }

    // ---------------------------------------------------------------- UI lifecycle (main thread)

    fun onUiStarted(owner: Any) {
        uiOwner = owner
        playerUiVisible = true
        waitingMessage = null
        if (startWhenVisible) {
            startWhenVisible = false
            player?.playWhenReady = true
        }
        publish()
    }

    fun onUiStopped(owner: Any) {
        if (uiOwner !== owner) return
        playerUiVisible = false
        saveProgress()
        player?.pause()
        ShelfChanges.schedule(stopped = true)
    }

    /** True if [owner] is the player screen currently in charge. */
    fun isUiOwner(owner: Any) = uiOwner === owner

    /** The user left the player (Back), or it closed itself. Stop and free decoders. */
    fun onUiFinished(owner: Any) {
        if (uiOwner !== owner) return
        uiOwner = null
        playerUiVisible = false
        cancelCountdown()
        stopPlayback()
        publish()
    }

    private fun stopPlayback() {
        saveProgress()
        if (current != null) onLeavingVideo?.invoke()
        player?.let {
            it.stop()
            it.clearMediaItems()
        }
        current = null
        lastError = null
        startWhenVisible = false
        ShelfChanges.schedule(stopped = true)
    }

    // ---------------------------------------------------------------- queue

    /** The current video has nothing left to play: it ended, or failed for good. */
    private fun isOver() = lastError != null || player?.let(::ended) == true

    /** Some videos never say they are over: this TV's decoder can swallow the last frames. See [watch]. */
    private var overran = false

    private fun ended(exo: ExoPlayer) = overran || exo.playbackState == Player.STATE_ENDED

    private fun startCountdown() {
        if (countdownSec != null || !autoPlay || _queue.value.isEmpty()) return
        countdownSec = COUNTDOWN_SEC
        main.postDelayed(countdown, 1_000L)
        publish()
    }

    private fun cancelCountdown() {
        main.removeCallbacks(countdown)
        countdownSec = null
        upNext = null
    }

    private val countdown = object : Runnable {
        override fun run() {
            val left = (countdownSec ?: return) - 1
            if (left <= 0) return playNext()
            countdownSec = left
            main.postDelayed(this, 1_000L)
            publish()
        }
    }

    private fun queueIds() = _queue.value.map { it.itemId ?: ContinueWatching.idOf(it) }

    private fun playNext() {
        val request = _queue.value.firstOrNull() ?: return cancelCountdown()
        start(request)
        if (!playerUiVisible) launchUi?.invoke()
    }

    // ---------------------------------------------------------------- continue watching

    private fun saveProgress() {
        val request = current ?: return
        val exo = player ?: return
        val duration = exo.duration
        if (exo.currentMediaItem == null || duration == C.TIME_UNSET || duration <= 0) return
        lastSavedAt = System.currentTimeMillis()
        val position = if (ended(exo)) duration else exo.currentPosition
        store(ContinueWatching.update(_saved.value, request, position, duration, exo.isCurrentMediaItemLive, lastSavedAt))
        val key = request.key ?: return
        if (exo.isCurrentMediaItemLive) return
        _marks.value = Series.record(_marks.value, WatchMark(key, position, duration, lastSavedAt))
        if (!exo.isPlaying || lastSavedAt - marksStoredAt > MARKS_EVERY_MS) storeMarks()
    }

    private fun store(list: List<SavedVideo>) {
        if (list == _saved.value) return
        _saved.value = list
        prefs().edit { putString(PREF_CONTINUE, Protocol.json.encodeToString(savedSerializer, list)) }
        ShelfChanges.schedule()
    }

    // ---------------------------------------------------------------- player

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }

        // Start fast (1.5 s), keep up to 60 s ahead, but never more bytes than the heap can take:
        // ExoPlayer's buffer lives on the Java heap and TVs often have 2 GB RAM in total.
        val heap = Runtime.getRuntime().maxMemory()
        val targetBytes = (heap / 3).coerceIn(32L * 1024 * 1024, 200L * 1024 * 1024).toInt()
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(30_000, 60_000, 1_500, 3_000)
            .setTargetBufferBytes(targetBytes)
            .setPrioritizeTimeOverSizeThresholds(false)
            .setBackBuffer(10_000, true)
            .build()

        // Platform HTTP stack (HTTP/1.1, as in v1): some streaming CDNs reject other clients' fingerprints.
        httpFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(20_000)
            .setUserAgent(DEFAULT_USER_AGENT)

        // Assume a fast LAN/Wi-Fi link so adaptive streams open in HD instead of climbing up from 240p.
        val bandwidthMeter = DefaultBandwidthMeter.Builder(appContext)
            .setInitialBitrateEstimate(20_000_000L)
            .build()

        val renderers = DefaultRenderersFactory(appContext)
            // Prefer the TV's hardware decoders; fall back to FFmpeg audio only when needed.
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)

        val exo = ExoPlayer.Builder(appContext, renderers)
            .setLoadControl(loadControl)
            .setBandwidthMeter(bandwidthMeter)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(appContext, httpFactory)))
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .setHandleAudioBecomingNoisy(true)
            .build()
        exo.addListener(listener)
        player = exo
        onPlayerCreated?.invoke(exo)
        return exo
    }

    private fun start(request: PlayRequest) {
        saveProgress() // of the video this one replaces
        if (current != null) onLeavingVideo?.invoke()
        cancelCountdown()
        val exo = ensurePlayer()
        current = request
        if (request.itemId != null && _queue.value.any { it.itemId == request.itemId }) {
            updateQueue(_queue.value.filterNot { it.itemId == request.itemId })
        } else if (request in _queue.value) {
            updateQueue(_queue.value - request)
        }
        lastSavedAt = System.currentTimeMillis()
        lastError = null
        retries = 0
        subtitleDelayMs = 0
        waitingMessage = null

        // Headers go on the shared HTTP factory; every new DataSource (manifest, segments, subtitles) uses them.
        val headers = request.headers.filterKeys { !it.equals("User-Agent", true) }
        val userAgent = request.headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
        httpFactory.setDefaultRequestProperties(headers)
        httpFactory.setUserAgent(userAgent ?: DEFAULT_USER_AGENT)

        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .clearOverrides()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setPreferredTextLanguage(request.subtitle?.language?.takeIf { it != "und" })
            .build()
        exo.setPlaybackSpeed(1f)
        open(exo, request, 0, request.startPositionMs.coerceAtLeast(0L))
        revivals = 0
        stillSince = 0L
        // Load now, play when the screen is up (or immediately if it already is).
        startWhenVisible = !playerUiVisible
        exo.playWhenReady = playerUiVisible
        Log.i(TAG, "Loading '${request.title}' (ui visible=$playerUiVisible)")
        publish()
    }

    /**
     * Stopping first gives the video decoder back. Handed a new video while it still held the last one, the Realtek
     * decoder in a TCL never came out of its flush, and the screen stayed on "Loading".
     */
    private fun open(exo: ExoPlayer, request: PlayRequest, subtitleOffsetMs: Long, position: Long) {
        overran = false
        exo.stop()
        exo.setMediaItem(buildItem(request, subtitleOffsetMs), position)
        exo.prepare()
    }

    /** When the video last stood still with enough of it loaded to go on; 0 while it moves. */
    private var stillSince = 0L
    private var stillAt = 0L
    private var framesAt = 0
    private var framesSince = 0L
    private var revivals = 0

    /** A decoder that hangs says nothing: the picture just stops. Start over with a new player at the same place. */
    private fun watch() {
        val exo = player ?: return
        val at = exo.currentPosition
        if (exo.isPlaying && !exo.isCurrentMediaItemLive && exo.duration > 0 && at > exo.duration + 1_500) {
            Log.w(TAG, "Past the end at $at ms, calling it over")
            overran = true
            saveProgress()
            exo.stop()
            startCountdown()
            return
        }
        val stuck = current != null && lastError == null && exo.playWhenReady && at == stillAt &&
            (exo.playbackState == Player.STATE_READY || exo.playbackState == Player.STATE_BUFFERING) &&
            (exo.totalBufferedDuration > 4_000 || exo.duration.let { it > 0 && exo.bufferedPosition >= it - 500 && at < it - 500 })
        stillAt = at
        val now = SystemClock.elapsedRealtime()
        // The sound can go on over a picture that has stopped.
        val frames = exo.videoDecoderCounters?.let { it.ensureUpdated(); it.renderedOutputBufferCount } ?: 0
        if (!exo.isPlaying || frames == 0 || frames != framesAt) framesSince = now
        framesAt = frames
        if (!stuck && now - framesSince >= FROZEN_MS && revivals < MAX_REVIVALS) {
            framesSince = now
            Log.w(TAG, "The picture froze at $at ms, starting it again")
            revivals++
            return revive(exo, at)
        }
        if (!stuck) {
            stillSince = 0L
            return
        }
        if (stillSince == 0L) stillSince = now
        if (now - stillSince < FROZEN_MS) return
        stillSince = 0L
        Log.w(TAG, "The player froze at $at ms, starting it again")
        if (revivals++ >= MAX_REVIVALS) {
            lastError = "The TV's video decoder stopped answering. Try again, or restart the TV."
            exo.stop()
            startCountdown()
            return publish()
        }
        revive(exo, at)
    }

    private fun revive(exo: ExoPlayer, at: Long) {
        val request = current ?: return
        val tracks = exo.trackSelectionParameters
        val speed = exo.playbackParameters.speed
        player = null
        exo.removeListener(listener)
        exo.release()
        val fresh = ensurePlayer()
        fresh.trackSelectionParameters = tracks
        fresh.setPlaybackSpeed(speed)
        open(fresh, request, subtitleDelayMs, at)
        fresh.playWhenReady = true
        publish()
    }

    private fun buildItem(request: PlayRequest, subtitleOffsetMs: Long): MediaItem {
        val mime = when (request.mimeType ?: MediaTypes.guessVideoMime(request.url)) {
            MediaTypes.HLS, "application/vnd.apple.mpegurl" -> MimeTypes.APPLICATION_M3U8
            MediaTypes.DASH -> MimeTypes.APPLICATION_MPD
            else -> null // progressive: let ExoPlayer sniff the container (MP4, MKV, WebM, TS, ...)
        }
        val builder = MediaItem.Builder()
            .setUri(request.url)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(request.title).build())
            // Live streams: sit ~8 s behind the edge, a good balance of latency and stall resistance.
            .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(8_000).build())
        mime?.let(builder::setMimeType)

        request.subtitle?.let { sub ->
            val isSrt = sub.mimeType.contains("subrip", true) || sub.url.substringBefore('?').endsWith(".srt", true)
            builder.setSubtitleConfigurations(
                listOf(
                    MediaItem.SubtitleConfiguration.Builder(Uri.parse(withOffset(sub.url, subtitleOffsetMs)))
                        .setMimeType(if (isSrt) MimeTypes.APPLICATION_SUBRIP else MimeTypes.TEXT_VTT)
                        .setLabel(sub.label)
                        .setLanguage(sub.language)
                        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                        .build(),
                ),
            )
        }
        return builder.build()
    }

    /** Subtitles served by the phone (`/sub/<id>.vtt`) accept `?offset=ms` and come back re-timed. */
    private fun withOffset(url: String, offsetMs: Long): String {
        if (!url.contains("/sub/")) return url
        val base = url.substringBefore('?')
        return if (offsetMs == 0L) base else "$base?offset=$offsetMs"
    }

    private fun handleControl(req: ControlRequest) {
        val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        when (req.action) {
            ControlAction.VOLUME_UP -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            ControlAction.VOLUME_DOWN -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            ControlAction.VOLUME -> {
                val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                val level = ((req.value.coerceIn(0, 100) * max + 50) / 100).toInt()
                if (level != audio.getStreamVolume(AudioManager.STREAM_MUSIC)) audio.setStreamVolume(AudioManager.STREAM_MUSIC, level, AudioManager.FLAG_SHOW_UI)
            }
            ControlAction.SUBTITLE_SIZE -> _subtitleSize.value = req.value.toInt().coerceIn(50, 250)
            // From phones that run the queue themselves (protocol 2); 0 also cancels our own countdown.
            ControlAction.UP_NEXT -> if (req.value > 0 && !req.text.isNullOrBlank()) upNext = "${req.text} in ${req.value}s" else cancelCountdown()
            ControlAction.NEXT -> playNext()
            else -> {
                val exo = player ?: return
                when (req.action) {
                    ControlAction.PLAY -> {
                        if (lastError != null) { // try again
                            cancelCountdown()
                            lastError = null
                            retries = 0
                        }
                        if (ended(exo)) {
                            overran = false
                            exo.seekTo(0)
                        }
                        if (exo.playbackState == Player.STATE_IDLE) exo.prepare()
                        exo.play()
                    }
                    ControlAction.PAUSE -> exo.pause()
                    ControlAction.TOGGLE -> if (exo.isPlaying) exo.pause() else handleControl(ControlRequest(ControlAction.PLAY))
                    ControlAction.SEEK -> exo.seekTo(clampPosition(exo, req.value))
                    ControlAction.SEEK_BY -> exo.seekTo(clampPosition(exo, exo.currentPosition + req.value))
                    ControlAction.GO_LIVE -> {
                        exo.seekToDefaultPosition()
                        exo.play()
                    }
                    ControlAction.STOP -> {
                        cancelCountdown()
                        stopPlayback()
                    }
                    ControlAction.SUBTITLES -> setSubtitlesEnabled(exo, req.value != 0L)
                    ControlAction.SELECT_TRACK -> selectTrack(exo, req.value)
                    ControlAction.SPEED -> exo.setPlaybackSpeed((req.value / 100f).coerceIn(0.25f, 3f))
                    ControlAction.SUBTITLE_DELAY -> applySubtitleDelay(exo, req.value)
                    else -> Unit
                }
            }
        }
        publish()
    }

    private fun setSubtitlesEnabled(exo: ExoPlayer, on: Boolean) {
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !on)
            .build()
    }

    // Track ids: group index * 1000 + track index within the group.
    private fun selectTrack(exo: ExoPlayer, id: Long) {
        if (id == AUTO_QUALITY) {
            exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO).build()
            return
        }
        if (id < 0) return setSubtitlesEnabled(exo, false)
        val groups = exo.currentTracks.groups
        val groupIndex = (id / 1000).toInt()
        val trackIndex = (id % 1000).toInt()
        val group = groups.getOrNull(groupIndex) ?: return
        if (trackIndex >= group.length) return
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(group.type, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, trackIndex))
            .build()
    }

    private fun applySubtitleDelay(exo: ExoPlayer, delayMs: Long) {
        val request = current ?: return
        if (request.subtitle?.url?.contains("/sub/") != true) return
        subtitleDelayMs = delayMs.coerceIn(-60_000, 60_000)
        val position = exo.currentPosition
        val wasPlaying = exo.playWhenReady
        open(exo, request, subtitleDelayMs, position)
        exo.playWhenReady = wasPlaying
    }

    private fun clampPosition(exo: ExoPlayer, target: Long): Long {
        val duration = exo.duration
        val upper = if (duration == C.TIME_UNSET) Long.MAX_VALUE else (duration - 1_000).coerceAtLeast(0)
        return target.coerceIn(0L, upper)
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = publish()

        override fun onPlayerError(error: PlaybackException) {
            val exo = player ?: return
            if (dropBrokenSubtitle(exo, error)) return
            when {
                // Fell too far behind a live stream: jump back to the live edge.
                error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> {
                    exo.seekToDefaultPosition()
                    exo.prepare()
                    return
                }
                isRetryable(error) && retries < MAX_RETRIES -> {
                    retries++
                    val delay = 1_000L shl (retries - 1)
                    Log.w(TAG, "Playback error ${error.errorCodeName}, retry $retries in ${delay}ms")
                    main.postDelayed({ if (player === exo && exo.playerError != null) exo.prepare() }, delay)
                    return
                }
            }
            saveProgress()
            lastError = describe(error)
            startCountdown() // don't let one broken link hold up the rest of the queue
            publish()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState != Player.STATE_ENDED || current == null) return
            saveProgress()
            startCountdown()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) retries = 0
        }

        override fun onTracksChanged(tracks: Tracks) = publish()
    }

    /** Subtitles come from the phone. If it's gone, play the video without them instead of failing. */
    private fun dropBrokenSubtitle(exo: ExoPlayer, error: PlaybackException): Boolean {
        val request = current ?: return false
        val subtitle = request.subtitle ?: return false
        val failed = (error.cause as? HttpDataSource.HttpDataSourceException)?.dataSpec?.uri?.toString() ?: return false
        if (failed.substringBefore('?') != subtitle.url.substringBefore('?')) return false
        Log.w(TAG, "Subtitle unavailable, continuing without it")
        val position = exo.currentPosition.coerceAtLeast(request.startPositionMs)
        current = request.copy(subtitle = null)
        open(exo, request.copy(subtitle = null), 0, position)
        return true
    }

    private fun isRetryable(error: PlaybackException): Boolean {
        val http = error.cause as? HttpDataSource.InvalidResponseCodeException
        if (http != null) return http.responseCode >= 500 || http.responseCode == 429
        return error.errorCode in PlaybackException.ERROR_CODE_IO_UNSPECIFIED..PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
    }

    private fun describe(error: PlaybackException): String {
        val http = error.cause as? HttpDataSource.InvalidResponseCodeException
        if (http != null) Log.w(TAG, "HTTP ${http.responseCode} from ${http.dataSpec.uri.host}")
        val onPhone = current?.url?.contains(":${Protocol.PHONE_PORT}/media/") == true
        return when {
            onPhone && (http?.responseCode == 404 || error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT) ->
                "This video is on your phone. Open Rouge there, on the same Wi-Fi, and try again."
            http?.responseCode == 403 || http?.responseCode == 401 ->
                "The website turned the TV away. Open its page in Rouge on your phone and play it again."
            http?.responseCode == 404 || http?.responseCode == 410 -> "The website's link has run out. Open its page in Rouge on your phone and play it again."
            http != null -> "The website has a problem right now (${http.responseCode}). Try again in a moment."
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                "The TV couldn't reach the video. Check the TV's internet connection."
            error.errorCode in PlaybackException.ERROR_CODE_DECODER_INIT_FAILED..PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
                "This TV can't decode this video format."
            error.errorCode in PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED..PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ->
                "That link isn't a playable video (maybe an ad or an expired page)."
            error.errorCode in PlaybackException.ERROR_CODE_DRM_UNSPECIFIED..PlaybackException.ERROR_CODE_DRM_DEVICE_REVOKED ->
                "This video is copy-protected, so only its own app can play it."
            else -> error.errorCodeName.removePrefix("ERROR_CODE_").replace('_', ' ').lowercase() +
                (error.cause?.message?.take(120)?.let { ": $it" } ?: "")
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            watch()
            publish()
            if (player?.isPlaying == true && System.currentTimeMillis() - lastSavedAt >= SAVE_EVERY_MS) saveProgress()
            main.postDelayed(this, 500L)
        }
    }

    private fun publish() {
        val exo = player
        val audio = if (::appContext.isInitialized) appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager else null
        val volume = audio?.let {
            val max = it.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (max > 0) it.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max else -1
        } ?: -1

        val request = current
        if (exo == null || request == null || exo.currentMediaItem == null) {
            _status.value = PlayerStatus(volumePercent = volume, subtitleSizePercent = _subtitleSize.value, queueRev = queueRev, queueIds = queueIds())
            return
        }

        val state = when {
            lastError != null -> PlaybackState.ERROR
            ended(exo) -> PlaybackState.ENDED
            startWhenVisible -> PlaybackState.BUFFERING // loading while the player screen comes up
            // Paused while it loads: say so, or pressing pause seems to do nothing.
            exo.playbackState == Player.STATE_BUFFERING -> if (exo.playWhenReady || exo.currentPosition == 0L) PlaybackState.BUFFERING else PlaybackState.PAUSED
            exo.playbackState == Player.STATE_IDLE -> if (exo.playerError != null) PlaybackState.BUFFERING else PlaybackState.IDLE
            exo.isPlaying -> PlaybackState.PLAYING
            exo.playWhenReady -> PlaybackState.BUFFERING
            else -> PlaybackState.PAUSED
        }
        val live = exo.isCurrentMediaItemLive
        val duration = exo.duration.takeIf { it != C.TIME_UNSET } ?: 0L
        val tracks = describeTracks(exo.currentTracks)
        _status.value = PlayerStatus(
            state = state,
            title = request.title,
            positionMs = exo.currentPosition.coerceAtLeast(0L),
            durationMs = duration,
            bufferedPositionMs = exo.bufferedPosition.coerceAtLeast(0L),
            hasSubtitles = tracks.any { it.type == TrackType.TEXT },
            subtitlesOn = !exo.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT) &&
                tracks.any { it.type == TrackType.TEXT && it.selected },
            volumePercent = volume,
            error = lastError ?: waitingMessage,
            isLive = live,
            tracks = tracks,
            speed = exo.playbackParameters.speed,
            subtitleSizePercent = _subtitleSize.value,
            subtitleDelayMs = subtitleDelayMs,
            videoInfo = describeVideo(exo),
            url = request.url,
            upNext = countdownSec?.let { sec -> _queue.value.firstOrNull()?.let { "${it.title} in ${sec}s" } } ?: upNext,
            key = request.key,
            upNextInSec = countdownSec,
            itemId = request.itemId,
            queueRev = queueRev,
            queueIds = queueIds(),
        )
    }

    private fun describeTracks(tracks: Tracks): List<TrackInfo> {
        val out = ArrayList<TrackInfo>()
        tracks.groups.forEachIndexed { gi, group ->
            val type = when (group.type) {
                C.TRACK_TYPE_AUDIO -> TrackType.AUDIO
                C.TRACK_TYPE_TEXT -> TrackType.TEXT
                C.TRACK_TYPE_VIDEO -> TrackType.VIDEO
                else -> return@forEachIndexed
            }
            for (ti in 0 until group.length) {
                if (!group.isTrackSupported(ti)) continue
                val f = group.getTrackFormat(ti)
                val lang = f.language?.takeIf { it != "und" && it.isNotBlank() }
                val label = f.label ?: when (type) {
                    TrackType.VIDEO -> if (f.height > 0) "${f.height}p" else "Video"
                    TrackType.AUDIO -> listOfNotNull(
                        lang?.let { java.util.Locale.forLanguageTag(it).displayLanguage },
                        if (f.channelCount > 2) "${f.channelCount}ch" else null,
                    ).joinToString(" · ").ifBlank { "Audio ${ti + 1}" }
                    TrackType.TEXT -> lang?.let { java.util.Locale.forLanguageTag(it).displayLanguage } ?: "Subtitles ${ti + 1}"
                }
                out += TrackInfo(id = gi * 1000L + ti, type = type, label = label, language = lang, selected = group.isTrackSelected(ti))
            }
        }
        return out
    }

    private fun describeVideo(exo: ExoPlayer): String? {
        val f = exo.videoFormat ?: return null
        val codec = f.codecs?.lowercase().orEmpty().let {
            when {
                it.startsWith("avc") -> "H.264"
                it.startsWith("hev") || it.startsWith("hvc") -> "HEVC"
                it.startsWith("vp09") || it.startsWith("vp9") -> "VP9"
                it.startsWith("av01") -> "AV1"
                else -> f.sampleMimeType?.substringAfter('/')?.uppercase()
            }
        }
        return listOfNotNull(
            if (f.height > 0) "${f.height}p" else null,
            codec,
            if (f.frameRate > 0) "%.3g fps".format(f.frameRate) else null,
        ).joinToString(" · ").ifBlank { null }
    }
}
