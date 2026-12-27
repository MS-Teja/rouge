package com.zerobuffer.cast.tv

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.zerobuffer.cast.protocol.Protocol
import com.zerobuffer.cast.util.Network
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import kotlin.coroutines.resume

data class TvDevice(
    val name: String,
    val host: String,
    val port: Int = Protocol.TV_PORT,
    val manual: Boolean = false,
)

private val Context.tvStore by preferencesDataStore("tv")
private val KEY_NAME = stringPreferencesKey("last_tv_name")
private val KEY_HOST = stringPreferencesKey("last_tv_host")

/**
 * Finds ZeroBuffer TV receivers on the network via mDNS and remembers the last one used,
 * so casting works immediately on the next launch.
 */
class TvDiscovery(
    context: Context,
    private val scope: CoroutineScope,
    /** Returns the TV's name if a receiver answers at this host, else null. */
    private val probe: suspend (host: String) -> String?,
) {
    private val appContext = context.applicationContext
    private val nsd = appContext.getSystemService(Context.NSD_SERVICE) as NsdManager

    private val _devices = MutableStateFlow<List<TvDevice>>(emptyList())
    val devices: StateFlow<List<TvDevice>> = _devices.asStateFlow()

    private val _selected = MutableStateFlow<TvDevice?>(null)
    val selected: StateFlow<TvDevice?> = _selected.asStateFlow()

    private val resolveQueue = Channel<NsdServiceInfo>(Channel.UNLIMITED)
    private var listener: NsdManager.DiscoveryListener? = null
    private var scanJob: Job? = null

    /** Set by [CastRouter]: is the selected TV reachable, and what to do when a TV answers. */
    var isConnected: () -> Boolean = { false }
    var onSeen: (TvDevice) -> Unit = {}

    /** Many phones drop mDNS answers over Wi-Fi unless an app holds this. */
    private val multicastLock = (appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
        .createMulticastLock("ZeroBuffer:discovery").apply { setReferenceCounted(false) }

    private val _searching = MutableStateFlow(false)
    val searching: StateFlow<Boolean> = _searching.asStateFlow()

    init {
        scope.launch {
            val prefs = appContext.tvStore.data.first()
            val name = prefs[KEY_NAME]
            val host = prefs[KEY_HOST]
            if (_selected.value == null && name != null && host != null) _selected.value = TvDevice(name, host)
        }
        // NsdManager (before API 34) can only resolve one service at a time.
        scope.launch {
            for (info in resolveQueue) resolve(info)?.let(::onResolved)
        }
    }

    fun start() {
        if (listener != null) return
        runCatching { multicastLock.acquire() }
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "Discovery failed: $errorCode")
                scope.launch { listener = null }
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceFound(info: NsdServiceInfo) {
                resolveQueue.trySend(info)
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                scope.launch { _devices.value = _devices.value.filterNot { !it.manual && it.name == info.serviceName } }
            }
        }
        try {
            nsd.discoverServices(Protocol.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l)
            listener = l
        } catch (t: Throwable) {
            Log.w(TAG, "discoverServices threw", t)
        }
        scope.launch {
            val saved = withTimeoutOrNull(5_000) { _selected.filterNotNull().first() } ?: return@launch
            withContext(Dispatchers.IO) { probe(saved.host) }?.let { onResolved(TvDevice(it, saved.host)) }
        }
        // Some routers block multicast (mDNS), and the TV may only be starting up. While the app is open and
        // the TV isn't connected, keep probing the subnet directly instead of giving up after one try.
        scanJob?.cancel()
        scanJob = scope.launch {
            _searching.value = true
            delay(2_500)
            keepLooking()
        }
    }

    private suspend fun keepLooking() {
        while (true) {
            if (!isConnected()) {
                _searching.value = true
                scanSubnet()
            }
            _searching.value = false
            delay(RESCAN_EVERY_MS)
        }
    }

    /** Re-run discovery now, including the subnet scan (the "Search again" button). */
    fun rescan() {
        scanJob?.cancel()
        scanJob = scope.launch {
            _searching.value = true
            scanSubnet()
            _searching.value = false
            delay(RESCAN_EVERY_MS)
            keepLooking()
        }
    }

    private suspend fun scanSubnet() {
        val prefixes = Network.scanPrefixes()
        Log.i(TAG, "TV not connected; scanning ${prefixes.map { it.first + "0/24" }}")
        val found = withContext(Dispatchers.IO) {
            coroutineScope {
                prefixes.flatMap { (prefix, self) ->
                    (1..254).map { "$prefix$it" }.filter { it != self }.map { host ->
                        async { probe(host)?.let { name -> TvDevice(name, host) } }
                    }
                }.awaitAll().filterNotNull()
            }
        }
        Log.i(TAG, "Subnet scan found ${found.size} TV(s)")
        found.forEach(::onResolved)
    }

    fun stop() {
        scanJob?.cancel()
        _searching.value = false
        runCatching { if (multicastLock.isHeld) multicastLock.release() }
        val l = listener ?: return
        listener = null
        runCatching { nsd.stopServiceDiscovery(l) }
    }

    fun select(device: TvDevice) {
        _selected.value = device
        scope.launch {
            appContext.tvStore.edit {
                it[KEY_NAME] = device.name
                it[KEY_HOST] = device.host
            }
        }
    }

    fun addManual(host: String) {
        val clean = host.trim().removePrefix("http://").substringBefore('/').substringBefore(':')
        if (clean.isBlank()) return
        val device = TvDevice(name = "TV at $clean", host = clean, manual = true)
        _devices.value = _devices.value.filterNot { it.host == clean } + device
        select(device)
    }

    private fun onResolved(device: TvDevice) {
        _devices.value = _devices.value.filterNot { it.name == device.name || it.host == device.host } + device
        val current = _selected.value
        when {
            current == null -> select(device)
            // Same TV, new IP (DHCP lease changed): follow it.
            current.name == device.name && current.host != device.host -> select(device)
            // Same place, new name.
            current.host == device.host && current.name != device.name && !device.manual -> select(device)
        }
        onSeen(device)
    }

    @Suppress("DEPRECATION")
    private suspend fun resolve(info: NsdServiceInfo): TvDevice? = withTimeoutOrNull(5_000) {
        suspendCancellableCoroutine { cont ->
            try {
                nsd.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                        if (cont.isActive) cont.resume(null)
                    }

                    override fun onServiceResolved(resolved: NsdServiceInfo) {
                        val host = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                            resolved.hostAddresses.firstOrNull { it is Inet4Address }?.hostAddress
                                ?: resolved.hostAddresses.firstOrNull()?.hostAddress
                        } else {
                            resolved.host?.hostAddress
                        }
                        val device = host?.let { TvDevice(resolved.serviceName, it, resolved.port) }
                        if (cont.isActive) cont.resume(device)
                    }
                })
            } catch (t: Throwable) {
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    companion object {
        private const val TAG = "ZbDiscovery"
        private const val RESCAN_EVERY_MS = 10_000L
    }
}
