package com.zerobuffer.cast

import android.app.Application
import android.content.Context
import com.zerobuffer.cast.browser.AdBlocker
import com.zerobuffer.cast.data.ArtLoader
import com.zerobuffer.cast.data.Library
import com.zerobuffer.cast.data.PhoneVideos
import com.zerobuffer.cast.playback.PlaybackSession
import com.zerobuffer.cast.playback.PlaylistSync
import com.zerobuffer.cast.subtitles.OpenSubtitlesClient
import com.zerobuffer.cast.protocol.Protocol
import com.zerobuffer.cast.server.MediaRegistry
import com.zerobuffer.cast.tv.CastRouter
import com.zerobuffer.cast.tv.ChromecastClient
import com.zerobuffer.cast.tv.CompanionClient
import com.zerobuffer.cast.tv.TvDiscovery
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.pingInterval
import io.ktor.serialization.kotlinx.json.json
import com.zerobuffer.cast.data.NameLookup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlin.time.Duration.Companion.seconds

class ZbApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
    }
}

/** Process-wide singletons (a tiny manual DI container). */
class AppGraph(app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Talks JSON + WebSocket to the TV receiver app. */
    val apiClient = HttpClient(OkHttp) {
        expectSuccess = false
        install(ContentNegotiation) { json(Protocol.json) }
        install(WebSockets) { pingInterval = 15.seconds }
        install(HttpTimeout) {
            connectTimeoutMillis = 4_000
            requestTimeoutMillis = 8_000
        }
    }

    /** Plain client for proxying web video (no JSON Accept headers, long reads). */
    val rawClient = HttpClient(OkHttp) {
        expectSuccess = false
        followRedirects = true
        install(HttpTimeout) {
            connectTimeoutMillis = 10_000
            socketTimeoutMillis = 30_000
        }
    }

    val registry = MediaRegistry()
    val companion = CompanionClient(apiClient, scope)
    val discovery = TvDiscovery(app, scope) { host -> companion.ping(host)?.name }
    val chromecast = ChromecastClient(app, scope)
    val router = CastRouter(app, scope, registry, discovery, companion, chromecast)
    val adBlocker = AdBlocker(app, scope, rawClient).also { it.load() }
    val library = Library(app, scope)
    val session = PlaybackSession(scope, router, companion, library)
    private val playlists = PlaylistSync(scope, router, companion, library)
    val art = ArtLoader(app, companion, rawClient)
    val phoneVideos = PhoneVideos(app, scope)
    val subtitles = OpenSubtitlesClient(app, rawClient)
    val nameLookup = NameLookup(rawClient)

    /** Emitted when the user taps "Quit" in the notification. */
    val quitRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
}

val Context.graph: AppGraph get() = (applicationContext as ZbApp).graph
