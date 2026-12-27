package com.zerobuffer.cast.browser

import android.content.Context
import android.util.Log
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Domain-level ad / tracker / pop-under blocker for the in-app browser.
 * Uses a bundled copy of the StevenBlack unified hosts list (~78k domains), refreshed weekly.
 * Lookups walk the host's parent domains, so blocking `ads.com` also blocks `x.cdn.ads.com`.
 */
class AdBlocker(private val context: Context, private val scope: CoroutineScope, private val http: HttpClient) {
    /** Sorted 64-bit hashes of blocked domains: ~0.6 MB for 78k domains instead of ~10 MB of strings. */
    @Volatile private var hashes: LongArray = FALLBACK.map(::hash).sorted().toLongArray()
    private val prefs = context.getSharedPreferences("adblock", Context.MODE_PRIVATE)

    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, true))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _allowedSites = MutableStateFlow(prefs.getStringSet(KEY_ALLOWED, emptySet()).orEmpty().toSet())
    /** Sites (registrable domain) where the user switched blocking off. */
    val allowedSites: StateFlow<Set<String>> = _allowedSites.asStateFlow()

    private val _domainCount = MutableStateFlow(FALLBACK.size)
    val domainCount: StateFlow<Int> = _domainCount.asStateFlow()

    private val cacheFile get() = File(context.filesDir, "blocklist.txt")

    fun load() {
        scope.launch(Dispatchers.IO) {
            val text = runCatching { cacheFile.takeIf { it.exists() && it.length() > 100_000 }?.readText() }.getOrNull()
                ?: context.assets.open("blocklist.txt").bufferedReader().use { it.readText() }
            applyList(text)
            if (System.currentTimeMillis() - prefs.getLong(KEY_UPDATED, 0) > TimeUnit.DAYS.toMillis(7)) update()
        }
    }

    private fun applyList(text: String) {
        val out = LongArrayBuilder(100_000)
        text.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            // Accept both plain domain lists and hosts-file format ("0.0.0.0 domain").
            val domain = if (line.startsWith("0.0.0.0 ") || line.startsWith("127.0.0.1 ")) line.substringAfter(' ').trim() else line
            if (domain.contains('.') && !domain.contains(' ') && domain != "0.0.0.0") out.add(hash(domain.lowercase()))
        }
        FALLBACK.forEach { out.add(hash(it)) }
        val sorted = out.toSortedDistinct()
        hashes = sorted
        _domainCount.value = sorted.size
        Log.i(TAG, "Ad blocker loaded ${sorted.size} domains")
    }

    private class LongArrayBuilder(capacity: Int) {
        private var data = LongArray(capacity)
        private var size = 0
        fun add(v: Long) {
            if (size == data.size) data = data.copyOf(size * 2)
            data[size++] = v
        }
        fun toSortedDistinct(): LongArray {
            val arr = data.copyOf(size)
            arr.sort()
            var n = 0
            for (i in arr.indices) if (i == 0 || arr[i] != arr[i - 1]) arr[n++] = arr[i]
            return arr.copyOf(n)
        }
    }

    private suspend fun update() {
        try {
            val response = http.get(UPDATE_URL)
            if (!response.status.isSuccess()) return
            val text = response.bodyAsText()
            if (text.length < 500_000) return // truncated / unexpected
            withContext(Dispatchers.IO) { cacheFile.writeText(text) }
            applyList(text)
            prefs.edit().putLong(KEY_UPDATED, System.currentTimeMillis()).apply()
        } catch (t: Throwable) {
            Log.d(TAG, "Blocklist update skipped: ${t.message}")
        }
    }

    fun setEnabled(on: Boolean) {
        _enabled.value = on
        prefs.edit().putBoolean(KEY_ENABLED, on).apply()
    }

    fun setAllowed(site: String, allowed: Boolean) {
        if (site.isBlank()) return
        val next = if (allowed) _allowedSites.value + site else _allowedSites.value - site
        _allowedSites.value = next
        prefs.edit().putStringSet(KEY_ALLOWED, next).apply()
    }

    /** Whether blocking applies on the page currently shown (global switch + per-site allowlist). */
    fun activeOn(pageHost: String?): Boolean = _enabled.value && siteOf(pageHost) !in _allowedSites.value

    fun isAd(host: String?): Boolean {
        var h = host?.lowercase()?.trimEnd('.') ?: return false
        val table = hashes
        while (true) {
            if (table.binarySearch(hash(h)) >= 0) return true
            val dot = h.indexOf('.')
            if (dot < 0 || h.indexOf('.', dot + 1) < 0) return false // stop at the registrable domain
            h = h.substring(dot + 1)
        }
    }

    companion object {
        private const val TAG = "ZbAdBlock"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_ALLOWED = "allowed_sites"
        private const val KEY_UPDATED = "updated_at"
        private const val UPDATE_URL = "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts"

        /** Ad / pop-under networks common on video embed pages (also used before the list has loaded). */
        private val FALLBACK = setOf(
            "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adservice.google.com",
            "popads.net", "popcash.net", "propellerads.com", "propellerclick.com", "onclickads.net",
            "adsterra.com", "adsterratools.com", "exoclick.com", "exosrv.com", "juicyads.com", "clickadu.com",
            "hilltopads.net", "adcash.com", "trafficjunky.net", "trafficstars.com", "mgid.com", "taboola.com",
            "outbrain.com", "revcontent.com", "a-ads.com", "adnxs.com", "adform.net", "criteo.com",
            "pubmatic.com", "rubiconproject.com", "openx.net", "zedo.com", "yllix.com", "admaven.com",
            "ad-maven.com", "galaksion.com", "monetag.com", "pushame.com", "richpush.co", "evadav.com",
            "realsrv.com", "tsyndicate.com", "bidgear.com", "adspyglass.com", "dolohen.com",
        )

        /** 64-bit FNV-1a; collisions across ~100k domains are practically impossible. */
        fun hash(s: String): Long {
            var h = -0x340d631b7bdddcdbL
            for (c in s) {
                h = h xor c.code.toLong()
                h *= 0x100000001b3L
            }
            return h
        }

        /** Very rough "same site" check: last two DNS labels. Good enough to spot redirect hijacks. */
        fun siteOf(host: String?): String {
            val parts = host?.lowercase()?.split('.')?.filter { it.isNotEmpty() } ?: return ""
            return parts.takeLast(2).joinToString(".")
        }
    }
}
