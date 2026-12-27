package com.zerobuffer.cast.tv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.zerobuffer.cast.protocol.ControlRequest
import com.zerobuffer.cast.protocol.PingResponse
import com.zerobuffer.cast.protocol.PlayRequest
import com.zerobuffer.cast.protocol.PlayerStatus
import com.zerobuffer.cast.protocol.PlaylistsRequest
import com.zerobuffer.cast.protocol.WatchMark
import com.zerobuffer.cast.protocol.Protocol
import com.zerobuffer.cast.protocol.QueueRequest
import com.zerobuffer.cast.protocol.SavedVideo
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.Frame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlin.time.Duration.Companion.seconds

/**
 * Always-on receiver: hosts the control server on [Protocol.TV_PORT], advertises it over mDNS and
 * brings [PlayerActivity] to the front when a phone casts. Started at boot and when the app opens.
 */
class ReceiverService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var server: EmbeddedServer<*, *>? = null
    private var nsdManager: NsdManager? = null
    private var registration: NsdManager.RegistrationListener? = null
    private lateinit var deviceName: String
    private val main = Handler(Looper.getMainLooper())
    private var advertisedIp: String? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    /** Wi-Fi comes up after we do at power-on, and drops in standby: announce the TV again each time. */
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            main.removeCallbacks(announce)
            main.postDelayed(announce, 1_000L) // let the interface get its address
        }

        override fun onLost(network: Network) {
            main.post { advertisedIp = null }
        }
    }

    private val announce = Runnable {
        val ip = TvNetwork.lanIp()
        if (ip != null && ip != advertisedIp) {
            advertisedIp = ip
            advertise()
        }
    }

    override fun onCreate() {
        super.onCreate()
        PlayerHub.init(this)
        deviceName = TvNetwork.deviceName(this)
        goForeground()
        // Without this, Wi-Fi chips may drop the phone's mDNS questions and the TV never shows up.
        multicastLock = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createMulticastLock("ZeroBuffer:mdns").apply { runCatching { acquire() } }
        PlayerHub.launchUi = ::openPlayer
        startServer()
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(networkCallback)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Cast receiver", NotificationManager.IMPORTANCE_MIN),
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Rouge is ready")
            .setOngoing(true)
            .build()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    private fun startServer() {
        scope.launch {
            try {
                server = embeddedServer(CIO, port = Protocol.TV_PORT, host = "0.0.0.0") {
                    install(ContentNegotiation) { json(Protocol.json) }
                    install(WebSockets) {
                        pingPeriod = 15.seconds
                        timeout = 30.seconds
                    }
                    routing {
                        get("/") { call.respondText("Rouge on $deviceName") }
                        get(Protocol.PATH_PING) { call.respond(PingResponse(deviceName)) }
                        get("/status") { call.respond(PlayerHub.status.value) }
                        post(Protocol.PATH_PLAY) {
                            val request = call.receive<PlayRequest>()
                            onPlay(request)
                            call.respond(HttpStatusCode.OK, PlayerHub.status.value)
                        }
                        post(Protocol.PATH_CONTROL) {
                            PlayerHub.control(call.receive<ControlRequest>())
                            call.respond(HttpStatusCode.OK, PlayerHub.status.value)
                        }
                        post(Protocol.PATH_QUEUE) {
                            val request = call.receive<QueueRequest>()
                            // Applied before we answer, so the phone knows its list is the current one.
                            withContext(Dispatchers.Main) { PlayerHub.setQueue(request) }
                            call.respond(HttpStatusCode.OK, PlayerHub.status.value)
                        }
                        get(Protocol.PATH_QUEUE) { call.respond(PlayerHub.queueSnapshot()) }
                        get(Protocol.PATH_CONTINUE) {
                            val json = Protocol.json.encodeToString(ListSerializer(SavedVideo.serializer()), PlayerHub.saved.value)
                            call.respondText(json, ContentType.Application.Json)
                        }
                        post(Protocol.PATH_PLAYLISTS) {
                            val request = call.receive<PlaylistsRequest>()
                            withContext(Dispatchers.Main) { PlayerHub.setPlaylists(request) }
                            call.respond(HttpStatusCode.OK, PlayerHub.status.value)
                        }
                        get(Protocol.PATH_MARKS) {
                            val json = Protocol.json.encodeToString(ListSerializer(WatchMark.serializer()), PlayerHub.marks.value.values.toList())
                            call.respondText(json, ContentType.Application.Json)
                        }
                        get("${Protocol.PATH_STILL}/{name}") {
                            val name = call.parameters["name"].orEmpty()
                            val still = if (stillName.matches(name)) Stills.file(this@ReceiverService, name).takeIf { it.isFile } else null
                            if (still == null) call.respond(HttpStatusCode.NotFound) else call.respondBytes(still.readBytes(), ContentType.Image.JPEG)
                        }
                        webSocket(Protocol.PATH_EVENTS) {
                            PlayerHub.status.collect { status ->
                                send(Frame.Text(Protocol.json.encodeToString(PlayerStatus.serializer(), status)))
                            }
                        }
                    }
                }.start(wait = false)
                Log.i(TAG, "Receiver listening on ${TvNetwork.lanIp()}:${Protocol.TV_PORT}")
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to start receiver server", t)
            }
        }
    }

    private fun onPlay(request: PlayRequest) {
        Log.i(TAG, "Play '${request.title}' ${request.url.take(120)}")
        val startedInPlace = PlayerHub.submit(request)
        if (!startedInPlace) openPlayer()
    }

    private fun openPlayer() {
        try {
            startActivity(
                Intent(this, PlayerActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            )
        } catch (t: Throwable) {
            Log.w(TAG, "Could not launch player", t)
        }
        if (!Settings.canDrawOverlays(this)) {
            // Android may silently block background activity starts without this permission.
            PlayerHub.setWaitingForUi("Open Rouge on the TV once to start this")
        }
    }

    /** Main thread. Drops the previous announcement first, or the TV would reappear as "Android TV (2)". */
    private fun advertise() {
        val old = registration
        if (old == null) return register()
        registration = null
        runCatching { nsdManager?.unregisterService(old) }
        main.postDelayed(::register, 500L)
    }

    private fun register() {
        if (registration != null) return
        val manager = getSystemService(Context.NSD_SERVICE) as NsdManager
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                Log.i(TAG, "mDNS registered as ${info.serviceName}")
            }
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "mDNS registration failed: $errorCode")
            }
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
        }
        val info = NsdServiceInfo().apply {
            serviceName = deviceName
            serviceType = Protocol.SERVICE_TYPE
            port = Protocol.TV_PORT
            setAttribute("v", Protocol.VERSION.toString())
        }
        try {
            manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
            nsdManager = manager
            registration = listener
        } catch (t: Throwable) {
            Log.w(TAG, "mDNS registration threw", t)
        }
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback) }
        PlayerHub.launchUi = null
        multicastLock?.takeIf { it.isHeld }?.release()
        runCatching { registration?.let { nsdManager?.unregisterService(it) } }
        server?.stop(500, 1_000)
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        /** The only file names a phone may ask for. */
        private val stillName = Regex("[0-9a-f]{16}")
        private const val TAG = "ZbReceiver"
        private const val CHANNEL_ID = "receiver"
        private const val NOTIFICATION_ID = 1

        fun start(context: Context) {
            try {
                context.startForegroundService(Intent(context, ReceiverService::class.java))
            } catch (t: Throwable) {
                Log.w(TAG, "Could not start receiver service", t)
            }
        }
    }
}
