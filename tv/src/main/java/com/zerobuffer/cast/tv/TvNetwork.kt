package com.zerobuffer.cast.tv

import android.content.Context
import android.os.Build
import android.provider.Settings
import java.net.Inet4Address
import java.net.NetworkInterface

object TvNetwork {
    /** Best-guess LAN IPv4 of the TV (Ethernet or Wi-Fi), or null when offline. */
    fun lanIp(): String? {
        val candidates = runCatching { NetworkInterface.getNetworkInterfaces()?.toList().orEmpty() }
            .getOrDefault(emptyList())
            .filter { runCatching { it.isUp && !it.isLoopback && !it.isVirtual }.getOrDefault(false) }
            .flatMap { iface -> iface.inetAddresses.toList().filterIsInstance<Inet4Address>().map { iface.name to it } }
            .filter { (_, addr) -> !addr.isLoopbackAddress && !addr.isLinkLocalAddress }
        return (candidates.firstOrNull { (name, _) -> name.startsWith("eth") || name.startsWith("wlan") }
            ?: candidates.firstOrNull())?.second?.hostAddress
    }

    /** User-visible TV name, e.g. "TCL Living Room". */
    fun deviceName(context: Context): String {
        val name = runCatching { Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull()
        // "Android TV" is what a TV is called until someone names it; its model says more.
        return name?.takeIf { it.isNotBlank() && !it.equals("Android TV", ignoreCase = true) } ?: Build.MODEL.takeIf { it.isNotBlank() } ?: "${Build.MANUFACTURER} ${Build.MODEL}".trim()
    }
}
