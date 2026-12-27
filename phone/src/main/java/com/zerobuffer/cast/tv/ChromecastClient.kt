package com.zerobuffer.cast.tv

import android.content.Context
import android.util.Log
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.MediaTrack
import com.google.android.gms.cast.TextTrackStyle
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.zerobuffer.cast.protocol.ControlAction
import com.zerobuffer.cast.protocol.ControlRequest
import com.zerobuffer.cast.protocol.PlaybackState
import com.zerobuffer.cast.protocol.PlayerStatus
import com.zerobuffer.cast.protocol.TrackInfo
import com.zerobuffer.cast.protocol.TrackType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executors
import kotlin.coroutines.resume

/** Zero-install path: Google Cast Default Media Receiver on any Chromecast / Google TV. */
class ChromecastClient(context: Context, @Suppress("unused") private val scope: CoroutineScope) {
    private var castContext: CastContext? = null
    private var session: CastSession? = null

    private val _available = MutableStateFlow(false)
    /** False when Google Play services / Cast is unavailable on this phone. */
    val available: StateFlow<Boolean> = _available.asStateFlow()

    private val _sessionActive = MutableStateFlow(false)
    val sessionActive: StateFlow<Boolean> = _sessionActive.asStateFlow()

    private val _deviceName = MutableStateFlow<String?>(null)
    val deviceName: StateFlow<String?> = _deviceName.asStateFlow()

    private val _status = MutableStateFlow(PlayerStatus())
    val status: StateFlow<PlayerStatus> = _status.asStateFlow()

    /** IP of the connected Cast device, used to pick the phone address it can reach. */
    val deviceHost: String?
        get() = runCatching { session?.castDevice?.inetAddress?.hostAddress }.getOrNull()

    private val sessionListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarted(s: CastSession, sessionId: String) = attach(s)
        override fun onSessionResumed(s: CastSession, wasSuspended: Boolean) = attach(s)
        override fun onSessionEnded(s: CastSession, error: Int) = detach()
        override fun onSessionSuspended(s: CastSession, reason: Int) = detach()
        override fun onSessionStarting(s: CastSession) = Unit
        override fun onSessionStartFailed(s: CastSession, error: Int) = Unit
        override fun onSessionEnding(s: CastSession) = Unit
        override fun onSessionResuming(s: CastSession, sessionId: String) = Unit
        override fun onSessionResumeFailed(s: CastSession, error: Int) = Unit
    }

    private val mediaCallback = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() = publish()
        override fun onMetadataUpdated() = publish()
    }
    private val progressListener = RemoteMediaClient.ProgressListener { _, _ -> publish() }

    init {
        try {
            CastContext.getSharedInstance(context.applicationContext, Executors.newSingleThreadExecutor())
                .addOnSuccessListener { ctx ->
                    castContext = ctx
                    _available.value = true
                    ctx.sessionManager.addSessionManagerListener(sessionListener, CastSession::class.java)
                    ctx.sessionManager.currentCastSession?.let(::attach)
                }
                .addOnFailureListener { Log.w(TAG, "Cast unavailable", it) }
        } catch (t: Throwable) {
            Log.w(TAG, "Cast unavailable", t)
        }
    }

    private val client: RemoteMediaClient? get() = session?.remoteMediaClient

    private fun attach(s: CastSession) {
        detach()
        session = s
        _sessionActive.value = true
        _deviceName.value = s.castDevice?.friendlyName
        s.remoteMediaClient?.registerCallback(mediaCallback)
        s.remoteMediaClient?.addProgressListener(progressListener, 500L)
        publish()
    }

    private fun detach() {
        session?.remoteMediaClient?.let {
            it.unregisterCallback(mediaCallback)
            it.removeProgressListener(progressListener)
        }
        session = null
        _sessionActive.value = false
        _deviceName.value = null
        _status.value = PlayerStatus()
    }

    suspend fun load(
        url: String,
        mimeType: String,
        title: String,
        subtitleVttUrl: String?,
        startMs: Long = 0,
        live: Boolean = false,
    ): Result<Unit> {
        val rmc = client ?: return Result.failure(IllegalStateException("No Chromecast connected"))
        val tracks = subtitleVttUrl?.let {
            listOf(
                MediaTrack.Builder(SUBTITLE_TRACK_ID, MediaTrack.TYPE_TEXT)
                    .setName("Subtitles")
                    .setSubtype(MediaTrack.SUBTYPE_SUBTITLES)
                    .setContentId(it)
                    .setContentType("text/vtt")
                    .setLanguage("en")
                    .build(),
            )
        }.orEmpty()
        val info = MediaInfo.Builder(url)
            .setContentUrl(url)
            .setStreamType(if (live) MediaInfo.STREAM_TYPE_LIVE else MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(mimeType)
            .setMetadata(MediaMetadata(MediaMetadata.MEDIA_TYPE_MOVIE).apply { putString(MediaMetadata.KEY_TITLE, title) })
            .setMediaTracks(tracks)
            .build()
        val request = MediaLoadRequestData.Builder()
            .setMediaInfo(info)
            .setAutoplay(true)
            .apply { if (!live) setCurrentTime(startMs) }
            .apply { if (tracks.isNotEmpty()) setActiveTrackIds(longArrayOf(SUBTITLE_TRACK_ID)) }
            .build()

        return withTimeoutOrNull(20_000) {
            suspendCancellableCoroutine { cont ->
                rmc.load(request).setResultCallback { result ->
                    val st = result.status
                    if (!cont.isActive) return@setResultCallback
                    cont.resume(
                        if (st.isSuccess) Result.success(Unit)
                        else Result.failure(IllegalStateException(st.statusMessage ?: "Chromecast refused this video (code ${st.statusCode})")),
                    )
                }
            }
        } ?: Result.failure(IllegalStateException("Chromecast did not respond"))
    }

    fun control(request: ControlRequest) {
        val rmc = client ?: return
        val s = session ?: return
        when (request.action) {
            ControlAction.PLAY -> rmc.play()
            ControlAction.PAUSE -> rmc.pause()
            ControlAction.TOGGLE -> rmc.togglePlayback()
            ControlAction.SEEK -> rmc.seek(MediaSeekOptions.Builder().setPosition(request.value.coerceAtLeast(0)).build())
            ControlAction.SEEK_BY -> rmc.seek(
                MediaSeekOptions.Builder().setPosition((rmc.approximateStreamPosition + request.value).coerceAtLeast(0)).build(),
            )
            ControlAction.STOP -> rmc.stop()
            ControlAction.SUBTITLES -> rmc.setActiveMediaTracks(if (request.value != 0L) longArrayOf(SUBTITLE_TRACK_ID) else longArrayOf())
            ControlAction.VOLUME -> runCatching { s.volume = (request.value / 100.0).coerceIn(0.0, 1.0) }
            ControlAction.VOLUME_UP -> runCatching { s.volume = (s.volume + 0.05).coerceAtMost(1.0) }
            ControlAction.VOLUME_DOWN -> runCatching { s.volume = (s.volume - 0.05).coerceAtLeast(0.0) }
            ControlAction.SELECT_TRACK -> {
                // Only text tracks are switchable on the Default Media Receiver; our sideloaded track has id 1.
                if (request.value < 0) rmc.setActiveMediaTracks(longArrayOf())
                else if (rmc.mediaInfo?.mediaTracks?.any { it.id == request.value } == true) rmc.setActiveMediaTracks(longArrayOf(request.value))
            }
            ControlAction.SPEED -> rmc.setPlaybackRate((request.value / 100.0).coerceIn(0.5, 2.0))
            ControlAction.SUBTITLE_SIZE -> rmc.setTextTrackStyle(
                TextTrackStyle().apply {
                    fontScale = request.value / 100f
                    foregroundColor = 0xFFFFFFFF.toInt()
                    backgroundColor = 0x66000000
                    edgeType = TextTrackStyle.EDGE_TYPE_OUTLINE
                    edgeColor = 0xFF000000.toInt()
                },
            )
            ControlAction.GO_LIVE -> rmc.seek(MediaSeekOptions.Builder().setIsSeekToInfinite(true).build())
            ControlAction.SUBTITLE_DELAY, ControlAction.NEXT, ControlAction.UP_NEXT -> Unit // not supported by the Default Media Receiver
        }
    }

    private fun publish() {
        val rmc = client ?: return
        val ms: MediaStatus? = rmc.mediaStatus
        val state = when (rmc.playerState) {
            MediaStatus.PLAYER_STATE_PLAYING -> PlaybackState.PLAYING
            MediaStatus.PLAYER_STATE_PAUSED -> PlaybackState.PAUSED
            MediaStatus.PLAYER_STATE_BUFFERING, MediaStatus.PLAYER_STATE_LOADING -> PlaybackState.BUFFERING
            else -> when (rmc.idleReason) {
                MediaStatus.IDLE_REASON_FINISHED -> PlaybackState.ENDED
                MediaStatus.IDLE_REASON_ERROR -> PlaybackState.ERROR
                else -> PlaybackState.IDLE
            }
        }
        val info = rmc.mediaInfo
        _status.value = PlayerStatus(
            state = state,
            title = info?.metadata?.getString(MediaMetadata.KEY_TITLE).orEmpty(),
            positionMs = rmc.approximateStreamPosition.coerceAtLeast(0),
            durationMs = rmc.streamDuration.coerceAtLeast(0),
            bufferedPositionMs = 0,
            hasSubtitles = info?.mediaTracks?.any { it.type == MediaTrack.TYPE_TEXT } == true,
            subtitlesOn = ms?.activeTrackIds?.contains(SUBTITLE_TRACK_ID) == true,
            volumePercent = runCatching { (session?.volume ?: -0.01) * 100 }.getOrDefault(-1.0).toInt(),
            isLive = rmc.isLiveStream,
            speed = (ms?.playbackRate ?: 1.0).toFloat(),
            tracks = info?.mediaTracks.orEmpty().filter { it.type == MediaTrack.TYPE_TEXT }.map {
                TrackInfo(it.id, TrackType.TEXT, it.name ?: "Subtitles", it.language, ms?.activeTrackIds?.contains(it.id) == true)
            },
            error = if (state == PlaybackState.ERROR) "Chromecast couldn't play this video. Rouge on the TV can play more kinds." else null,
        )
    }

    companion object {
        private const val TAG = "ZbChromecast"
        private const val SUBTITLE_TRACK_ID = 1L
    }
}
