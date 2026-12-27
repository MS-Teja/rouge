package com.zerobuffer.cast.tv

import android.util.Log
import com.zerobuffer.cast.protocol.ControlRequest
import com.zerobuffer.cast.protocol.PingResponse
import com.zerobuffer.cast.protocol.PlayRequest
import com.zerobuffer.cast.protocol.PlaylistsRequest
import com.zerobuffer.cast.protocol.WatchMark
import com.zerobuffer.cast.protocol.PlayerStatus
import com.zerobuffer.cast.protocol.Protocol
import com.zerobuffer.cast.protocol.QueueRequest
import com.zerobuffer.cast.protocol.SavedVideo
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.builtins.ListSerializer

/** Connection to the ZeroBuffer TV receiver app: commands over HTTP, live status over a WebSocket. */
class CompanionClient(private val client: HttpClient, private val scope: CoroutineScope) {
    private val _connected = MutableStateFlow(false)
    /** True while the status WebSocket is open, i.e. the TV app is reachable. */
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private val _status = MutableStateFlow(PlayerStatus())
    val status: StateFlow<PlayerStatus> = _status.asStateFlow()

    private val _tvProtocolVersion = MutableStateFlow<Int?>(null)
    /** Protocol version reported by the connected TV app; older than ours means "please update the TV app". */
    val tvProtocolVersion: StateFlow<Int?> = _tvProtocolVersion.asStateFlow()

    private var device: TvDevice? = null
    private var job: Job? = null

    fun connectTo(tv: TvDevice?) {
        if (tv == device && job?.isActive == true) return
        job?.cancel()
        device = tv
        _connected.value = false
        _status.value = PlayerStatus()
        _tvProtocolVersion.value = null
        if (tv == null) return
        job = scope.launch {
            var backoff = 1_000L
            while (isActive) {
                try {
                    ping(tv.host, tv.port, 2_000)?.let { _tvProtocolVersion.value = it.protocolVersion }
                    client.webSocket(host = tv.host, port = tv.port, path = Protocol.PATH_EVENTS) {
                        _connected.value = true
                        backoff = 1_000L
                        for (frame in incoming) {
                            if (frame is Frame.Text) {
                                runCatching { Protocol.json.decodeFromString(PlayerStatus.serializer(), frame.readText()) }
                                    .onSuccess { _status.value = it }
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Log.d(TAG, "TV link down: ${t.message}")
                }
                _connected.value = false
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(8_000L)
            }
        }
    }

    /** Reconnect immediately (e.g. the app came back to the foreground). */
    fun reconnectNow() {
        val tv = device ?: return
        if (_connected.value) return
        job?.cancel()
        job = null
        connectTo(tv)
    }

    /** Quick reachability check; also used by the subnet scan. */
    suspend fun ping(host: String, port: Int = Protocol.TV_PORT, timeoutMs: Long = 600): PingResponse? = try {
        val response = client.get("http://$host:$port${Protocol.PATH_PING}") {
            timeout {
                connectTimeoutMillis = timeoutMs
                requestTimeoutMillis = timeoutMs * 2
            }
        }
        if (response.status.isSuccess()) Protocol.json.decodeFromString(PingResponse.serializer(), response.bodyAsText()) else null
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }

    suspend fun play(tv: TvDevice, request: PlayRequest): Result<Unit> = post(tv, Protocol.PATH_PLAY, request, PlayRequest.serializer(), 6_000)

    suspend fun control(request: ControlRequest): Result<Unit> {
        val tv = device ?: return Result.failure(IllegalStateException("No TV selected"))
        return post(tv, Protocol.PATH_CONTROL, request, ControlRequest.serializer(), 3_000)
    }

    // ---- protocol 3: the TV keeps the queue and "Continue watching" itself

    suspend fun sendQueue(request: QueueRequest): Result<Unit> {
        val tv = device ?: return Result.failure(IllegalStateException("No TV selected"))
        return post(tv, Protocol.PATH_QUEUE, request, QueueRequest.serializer(), 4_000)
    }

    suspend fun fetchQueue(): QueueRequest? = fetch(Protocol.PATH_QUEUE, QueueRequest.serializer())

    /** What the TV remembers, including anything watched there while the phone was away. */
    suspend fun fetchContinueWatching(): List<SavedVideo>? = fetch(Protocol.PATH_CONTINUE, ListSerializer(SavedVideo.serializer()))

    // ---- protocol 4: playlists, watch marks and stills

    suspend fun sendPlaylists(request: PlaylistsRequest): Result<Unit> {
        val tv = device ?: return Result.failure(IllegalStateException("No TV selected"))
        return post(tv, Protocol.PATH_PLAYLISTS, request, PlaylistsRequest.serializer(), 6_000)
    }

    suspend fun fetchMarks(): List<WatchMark>? = fetch(Protocol.PATH_MARKS, ListSerializer(WatchMark.serializer()))

    /** The TV's picture of a video, or null when it has none or is out of reach. */
    suspend fun fetchStill(name: String): ByteArray? {
        val tv = device?.takeIf { _connected.value && (_tvProtocolVersion.value ?: 0) >= Protocol.VERSION_PLAYLISTS } ?: return null
        return try {
            val response = client.get("http://${tv.host}:${tv.port}${Protocol.PATH_STILL}/$name") { timeout { requestTimeoutMillis = 4_000 } }
            if (response.status.isSuccess()) response.readRawBytes() else null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun <T> fetch(path: String, deserializer: DeserializationStrategy<T>): T? {
        val tv = device ?: return null
        return try {
            val response = client.get("http://${tv.host}:${tv.port}$path") { timeout { requestTimeoutMillis = 4_000 } }
            if (response.status.isSuccess()) Protocol.json.decodeFromString(deserializer, response.bodyAsText()) else null
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.d(TAG, "GET $path failed: ${t.message}")
            null
        }
    }

    private suspend fun <T> post(
        tv: TvDevice,
        path: String,
        body: T,
        serializer: kotlinx.serialization.KSerializer<T>,
        timeoutMs: Long,
    ): Result<Unit> = try {
        val response = client.post("http://${tv.host}:${tv.port}$path") {
            contentType(ContentType.Application.Json)
            setBody(Protocol.json.encodeToString(serializer, body))
            timeout { requestTimeoutMillis = timeoutMs }
        }
        if (response.status.isSuccess()) Result.success(Unit)
        else Result.failure(IllegalStateException("TV answered ${response.status.value}: ${response.bodyAsText().take(120)}"))
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }

    companion object {
        private const val TAG = "ZbCompanion"
    }
}
