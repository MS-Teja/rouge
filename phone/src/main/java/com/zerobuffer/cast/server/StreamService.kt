package com.zerobuffer.cast.server

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.zerobuffer.cast.R
import com.zerobuffer.cast.graph
import com.zerobuffer.cast.protocol.ControlAction
import com.zerobuffer.cast.protocol.PlaybackState
import com.zerobuffer.cast.tv.CastTarget
import com.zerobuffer.cast.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Keeps the phone's media server alive with the screen off or while you use other apps, and holds
 * a low-latency Wi-Fi lock + CPU wake lock while something is casting so throughput never drops.
 * Also shows a notification with remote controls.
 */
class StreamService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var server: LanServer
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startInForeground(buildNotification("Ready to cast", null, false))
        server = LanServer(applicationContext, graph.registry, graph.rawClient, graph.art::jpegOf)
        scope.launch(Dispatchers.IO) {
            runCatching { server.start() }.onFailure { Log.e(TAG, "Media server failed to start", it) }
        }

        val router = graph.router
        scope.launch {
            combine(router.target, router.status, graph.session.queue) { target, status, queue ->
                // Stay awake between queued videos: the TV may fetch the next one from this phone.
                val active = target != CastTarget.NONE && status.state != PlaybackState.IDLE &&
                    (status.state != PlaybackState.ENDED || queue.isNotEmpty())
                Triple(target, status.title, status.state) to active
            }
                .distinctUntilChanged()
                .collect { (shown, active) ->
                    val (target, title, state) = shown
                    val casting = target != CastTarget.NONE
                    setLocks(active)
                    val text = when {
                        !casting -> "Ready to cast"
                        title.isNotBlank() -> title
                        else -> "Casting"
                    }
                    notify(buildNotification(text, if (casting) state else null, casting))
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val router = graph.router
        when (intent?.action) {
            ACTION_TOGGLE -> router.control(ControlAction.TOGGLE)
            ACTION_BACK -> router.control(ControlAction.SEEK_BY, -10_000)
            ACTION_FORWARD -> router.control(ControlAction.SEEK_BY, 10_000)
            ACTION_STOP -> router.control(ControlAction.STOP)
            ACTION_QUIT -> {
                router.control(ControlAction.STOP)
                graph.quitRequests.tryEmit(Unit)
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiped away from recents while nothing is casting: shut down completely.
        if (graph.router.target.value == CastTarget.NONE) stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        setLocks(false)
        server.stop()
        scope.cancel()
        super.onDestroy()
    }

    private fun setLocks(held: Boolean) {
        if (held) {
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                else @Suppress("DEPRECATION") WifiManager.WIFI_MODE_FULL_HIGH_PERF
                wifiLock = wm.createWifiLock(mode, "ZeroBuffer:stream").apply { setReferenceCounted(false) }
            }
            if (wakeLock == null) {
                val pm = getSystemService(PowerManager::class.java)
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ZeroBuffer:stream").apply { setReferenceCounted(false) }
            }
            wifiLock?.takeUnless { it.isHeld }?.acquire()
            wakeLock?.takeUnless { it.isHeld }?.acquire(6 * 60 * 60 * 1000L)
        } else {
            wifiLock?.takeIf { it.isHeld }?.release()
            wakeLock?.takeIf { it.isHeld }?.release()
        }
    }

    private fun createChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Casting", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Remote control and background streaming"
                setShowBadge(false)
            },
        )
    }

    private fun startInForeground(notification: android.app.Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    private fun notify(notification: android.app.Notification) {
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification) }
    }

    private fun action(action: String, code: Int): PendingIntent = PendingIntent.getService(
        this, code, Intent(this, StreamService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun buildNotification(text: String, state: PlaybackState?, casting: Boolean): android.app.Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (casting) "Casting to TV" else "Rouge")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        if (casting) {
            val playing = state == PlaybackState.PLAYING || state == PlaybackState.BUFFERING
            builder.addAction(android.R.drawable.ic_media_rew, "-10s", action(ACTION_BACK, 1))
            builder.addAction(
                if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (playing) "Pause" else "Play",
                action(ACTION_TOGGLE, 2),
            )
            builder.addAction(android.R.drawable.ic_media_ff, "+10s", action(ACTION_FORWARD, 3))
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", action(ACTION_STOP, 4))
        } else {
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Quit", action(ACTION_QUIT, 5))
        }
        return builder.build()
    }

    companion object {
        private const val TAG = "ZbStreamService"
        private const val CHANNEL_ID = "casting"
        private const val NOTIFICATION_ID = 7
        private const val ACTION_TOGGLE = "zb.toggle"
        private const val ACTION_BACK = "zb.back"
        private const val ACTION_FORWARD = "zb.forward"
        private const val ACTION_STOP = "zb.stop"
        private const val ACTION_QUIT = "zb.quit"

        fun start(context: Context) {
            runCatching { context.startForegroundService(Intent(context, StreamService::class.java)) }
                .onFailure { Log.w(TAG, "Could not start service", it) }
        }
    }
}
