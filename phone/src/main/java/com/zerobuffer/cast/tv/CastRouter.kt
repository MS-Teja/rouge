package com.zerobuffer.cast.tv

import android.content.Context
import android.net.Uri
import com.zerobuffer.cast.playback.QueueItem
import com.zerobuffer.cast.protocol.ControlAction
import com.zerobuffer.cast.protocol.ControlRequest
import com.zerobuffer.cast.protocol.MediaTypes
import com.zerobuffer.cast.protocol.PlayRequest
import com.zerobuffer.cast.protocol.PlaybackState
import com.zerobuffer.cast.protocol.PlayerStatus
import com.zerobuffer.cast.protocol.Protocol
import com.zerobuffer.cast.protocol.SubtitleTrack
import com.zerobuffer.cast.server.MediaRegistry
import com.zerobuffer.cast.util.Network
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class CastTarget { NONE, COMPANION, CHROMECAST }

/** Something the user wants on the TV. */
data class CastItem(
    val title: String,
    val source: Source,
    val mimeType: String?,
    val subtitle: SubtitleSource? = null,
    val isLive: Boolean = false,
    val startPositionMs: Long = 0L,
) {
    sealed interface Source {
        data class Local(val uri: Uri, val name: String) : Source
        data class Web(val url: String, val headers: Map<String, String>) : Source
    }
}

sealed interface SubtitleSource {
    val label: String
    data class Local(val uri: Uri, override val label: String) : SubtitleSource
    data class Web(val url: String, val mimeType: String, val headers: Map<String, String>, override val label: String) : SubtitleSource
}

sealed interface CastResult {
    data class Started(val target: CastTarget, val deviceName: String) : CastResult
    data class Failed(val message: String) : CastResult
    /** Neither the TV app nor a Chromecast session is available. */
    data object NoDevice : CastResult
}

/**
 * Decides where a video goes and keeps remote controls pointed at wherever it actually went.
 * Preference: ZeroBuffer TV app (plays everything, direct from source) > Chromecast Default Media Receiver.
 */
class CastRouter(
    private val context: Context,
    private val scope: CoroutineScope,
    private val registry: MediaRegistry,
    private val discovery: TvDiscovery,
    private val companion: CompanionClient,
    private val chromecast: ChromecastClient,
) {
    private val _target = MutableStateFlow(CastTarget.NONE)
    val target: StateFlow<CastTarget> = _target.asStateFlow()

    val status: StateFlow<PlayerStatus> = combine(_target, companion.status, chromecast.status) { t, tvApp, cc ->
        when (t) {
            CastTarget.COMPANION -> tvApp
            CastTarget.CHROMECAST -> cc
            CastTarget.NONE -> PlayerStatus()
        }
    }.stateIn(scope, SharingStarted.Eagerly, PlayerStatus())

    /** When [_target] last changed; idle reports right after a cast are stale and ignored. */
    private var targetSince = 0L

    private fun setTarget(t: CastTarget) {
        if (_target.value != t) targetSince = System.currentTimeMillis()
        _target.value = t
    }

    init {
        discovery.isConnected = { companion.connected.value }
        // The remembered TV answered (it just woke up, say): don't sit out the reconnect delay.
        discovery.onSeen = { if (it.host == discovery.selected.value?.host) companion.reconnectNow() }
        scope.launch { discovery.selected.collect { companion.connectTo(it) } }
        scope.launch {
            companion.status.collect { follow(CastTarget.COMPANION, it.state, companion.connected.value) }
        }
        scope.launch {
            chromecast.status.collect { follow(CastTarget.CHROMECAST, it.state, chromecast.sessionActive.value) }
        }
        scope.launch {
            chromecast.sessionActive.collect { active ->
                if (!active && _target.value == CastTarget.CHROMECAST) setTarget(CastTarget.NONE)
            }
        }
    }

    private fun follow(source: CastTarget, state: PlaybackState, linkUp: Boolean) {
        val current = _target.value
        when {
            // Re-opened the app while the TV is already playing something: pick up its controls.
            current == CastTarget.NONE && linkUp && state.isActive() -> setTarget(source)
            // Stopped from the TV remote (or the TV app was closed): hide the phone remote. Status only
            // arrives on change, so re-check after the grace period instead of waiting for another update.
            current == source && state == PlaybackState.IDLE -> {
                idleCheck?.cancel()
                val wait = IDLE_GRACE_MS - (System.currentTimeMillis() - targetSince)
                idleCheck = scope.launch {
                    if (wait > 0) delay(wait)
                    val latest = if (source == CastTarget.COMPANION) companion.status.value else chromecast.status.value
                    if (_target.value == source && latest.state == PlaybackState.IDLE) setTarget(CastTarget.NONE)
                }
            }
        }
    }

    private var idleCheck: Job? = null

    private fun PlaybackState.isActive() =
        this == PlaybackState.PLAYING || this == PlaybackState.PAUSED || this == PlaybackState.BUFFERING

    val canCast: Boolean get() = companion.connected.value || chromecast.sessionActive.value

    /** The connected TV app plays the queue by itself, so it keeps going while the phone sleeps. */
    val tvRunsQueue: Boolean
        get() = companion.connected.value && _target.value != CastTarget.CHROMECAST &&
            (companion.tvProtocolVersion.value ?: 0) >= Protocol.VERSION_TV_QUEUE

    /** [item] as the selected TV app needs it, or null when no TV is selected. */
    fun tvRequest(entry: QueueItem): PlayRequest? = discovery.selected.value?.let { tvRequest(entry, it.host) }

    private fun tvRequest(entry: QueueItem, tvHost: String): PlayRequest {
        val request = buildCompanionRequest(entry.item, tvHost)
        val art = if (entry.localUri != null) request.url.replace("/media/", "/art/") else entry.art
        return request.copy(key = entry.historyKey, itemId = entry.tvId, art = art, playlistId = entry.playlistId, durationMs = entry.durationMs)
    }

    suspend fun cast(entry: QueueItem): CastResult {
        val item = entry.item
        val tv = discovery.selected.value
        var companionError: String? = null
        if (tv != null && (companion.connected.value || !chromecast.sessionActive.value)) {
            val result = companion.play(tv, tvRequest(entry, tv.host))
            if (result.isSuccess) {
                setTarget(CastTarget.COMPANION)
                return CastResult.Started(CastTarget.COMPANION, tv.name)
            }
            companionError = "Couldn't reach ${tv.name}. Is it on, and on the same Wi-Fi?"
        }
        if (chromecast.sessionActive.value) {
            val result = castToChromecast(item)
            return if (result.isSuccess) {
                setTarget(CastTarget.CHROMECAST)
                CastResult.Started(CastTarget.CHROMECAST, chromecast.deviceName.value ?: "Chromecast")
            } else {
                CastResult.Failed(result.exceptionOrNull()?.message ?: "Chromecast failed")
            }
        }
        return companionError?.let { CastResult.Failed(it) } ?: CastResult.NoDevice
    }

    fun control(action: ControlAction, value: Long = 0L, text: String? = null) {
        val request = ControlRequest(action, value, text)
        when (_target.value) {
            CastTarget.COMPANION -> scope.launch { companion.control(request) }
            CastTarget.CHROMECAST -> chromecast.control(request)
            CastTarget.NONE -> Unit
        }
        if (action == ControlAction.STOP) setTarget(CastTarget.NONE)
    }

    private companion object {
        const val IDLE_GRACE_MS = 6_000L
    }

    // ---- request building ----

    private fun buildCompanionRequest(item: CastItem, tvHost: String): PlayRequest {
        val phoneHost = Network.localIpFacing(tvHost)
        val (url, headers) = when (val src = item.source) {
            is CastItem.Source.Local -> {
                val id = registry.register(MediaRegistry.LocalMedia(src.uri, item.mimeType ?: MediaTypes.MP4, src.name))
                MediaRegistry.mediaUrl(phoneHost, id, src.name) to emptyMap()
            }
            // Web video: the TV fetches straight from the site with the same headers the browser used.
            is CastItem.Source.Web -> src.url to src.headers
        }
        val subtitle = when (val sub = item.subtitle) {
            null -> null
            is SubtitleSource.Local -> {
                val id = registry.register(MediaRegistry.LocalSubtitle(sub.uri))
                SubtitleTrack(MediaRegistry.subtitleUrl(phoneHost, id), MediaTypes.VTT, sub.label)
            }
            // Routed through the phone as WebVTT so the TV can shift it (subtitle delay) and needs no site headers.
            is SubtitleSource.Web -> {
                val id = registry.register(MediaRegistry.RemoteSubtitle(sub.url, sub.headers))
                SubtitleTrack(MediaRegistry.subtitleUrl(phoneHost, id), MediaTypes.VTT, sub.label)
            }
        }
        return PlayRequest(
            title = item.title,
            url = url,
            mimeType = item.mimeType,
            headers = headers,
            subtitle = subtitle,
            startPositionMs = item.startPositionMs,
        )
    }

    private suspend fun castToChromecast(item: CastItem): Result<Unit> {
        val phoneHost = Network.localIpFacing(chromecast.deviceHost)
        val url = when (val src = item.source) {
            is CastItem.Source.Local -> {
                val id = registry.register(MediaRegistry.LocalMedia(src.uri, item.mimeType ?: MediaTypes.MP4, src.name))
                MediaRegistry.mediaUrl(phoneHost, id, src.name)
            }
            // The Cast receiver can't send custom headers and needs CORS: relay through the phone.
            is CastItem.Source.Web -> {
                val id = registry.register(MediaRegistry.RemoteMedia(src.url, src.headers))
                MediaRegistry.proxyUrl(MediaRegistry.base(phoneHost), id, src.url)
            }
        }
        val subtitleUrl = when (val sub = item.subtitle) {
            null -> null
            is SubtitleSource.Local -> MediaRegistry.subtitleUrl(phoneHost, registry.register(MediaRegistry.LocalSubtitle(sub.uri)))
            is SubtitleSource.Web -> MediaRegistry.subtitleUrl(phoneHost, registry.register(MediaRegistry.RemoteSubtitle(sub.url, sub.headers)))
        }
        val mime = item.mimeType ?: MediaTypes.guessVideoMime((item.source as? CastItem.Source.Web)?.url.orEmpty()) ?: MediaTypes.MP4
        return chromecast.load(url, mime, item.title, subtitleUrl, item.startPositionMs, item.isLive)
    }
}
