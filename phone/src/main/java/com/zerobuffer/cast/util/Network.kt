package com.zerobuffer.cast.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

object Network {
    /**
     * The phone's IPv4 address that [remoteIp] can reach: the address on the same subnet as the TV.
     * Works on a shared router and when the TV is on the phone's own hotspot. Falls back to the
     * Wi-Fi / hotspot interface when the remote address is unknown.
     */
    fun localIpFacing(remoteIp: String?): String {
        val remote = remoteIp?.takeIf { it.isNotBlank() && it[0].isDigit() }
            ?.let { runCatching { InetAddress.getByName(it) }.getOrNull() } as? Inet4Address
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList().orEmpty() }.getOrDefault(emptyList())
            .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }

        if (remote != null) {
            for (iface in interfaces) {
                for (ia in iface.interfaceAddresses) {
                    val addr = ia.address as? Inet4Address ?: continue
                    if (sameSubnet(addr, remote, ia.networkPrefixLength.toInt())) return addr.hostAddress!!
                }
            }
        }
        val v4 = interfaces.flatMap { iface ->
            iface.inetAddresses.toList().filterIsInstance<Inet4Address>()
                .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                .map { iface.name.lowercase() to it }
        }
        val wifiLike = v4.firstOrNull { (name, _) -> name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("swlan") || name.startsWith("eth") }
        return (wifiLike ?: v4.firstOrNull { it.second.isSiteLocalAddress } ?: v4.firstOrNull())?.second?.hostAddress ?: "127.0.0.1"
    }

    /**
     * The phone's /24 networks to scan for a TV when mDNS fails, e.g. "192.168.1." for 192.168.1.37.
     * Larger subnets are narrowed to the phone's own /24 to keep the scan to 254 hosts.
     */
    fun scanPrefixes(): List<Pair<String, String>> =
        runCatching { NetworkInterface.getNetworkInterfaces()?.toList().orEmpty() }.getOrDefault(emptyList())
            .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
            .filter { n -> n.name.lowercase().let { it.startsWith("wlan") || it.startsWith("ap") || it.startsWith("swlan") || it.startsWith("eth") } }
            .flatMap { it.interfaceAddresses }
            .mapNotNull { ia -> (ia.address as? Inet4Address)?.takeIf { it.isSiteLocalAddress && ia.networkPrefixLength in 16..30 }?.hostAddress }
            .map { ip -> ip.substringBeforeLast('.') + "." to ip }
            .distinctBy { it.first }

    private fun sameSubnet(a: Inet4Address, b: Inet4Address, prefix: Int): Boolean {
        if (prefix !in 1..32) return false
        val mask = if (prefix == 32) -1 else (-1 shl (32 - prefix))
        return (toInt(a) and mask) == (toInt(b) and mask)
    }

    private fun toInt(a: Inet4Address): Int = a.address.fold(0) { acc, byte -> (acc shl 8) or (byte.toInt() and 0xFF) }

    /** Wi-Fi frequency in MHz, or null when not on Wi-Fi (e.g. the phone is the hotspot). */
    fun wifiFrequencyMhz(context: Context): Int? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return null
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return null
        val info: WifiInfo? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            caps.transportInfo as? WifiInfo
        } else {
            @Suppress("DEPRECATION")
            (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.connectionInfo
        }
        return info?.frequency?.takeIf { it > 0 }
    }
}
