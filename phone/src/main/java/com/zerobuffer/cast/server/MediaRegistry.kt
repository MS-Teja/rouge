package com.zerobuffer.cast.server

import android.net.Uri
import com.zerobuffer.cast.protocol.Protocol
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * Everything the phone's media server is allowed to serve. IDs are random and unguessable, so other
 * devices on the network can't browse your files or use the phone as an open proxy.
 */
class MediaRegistry {
    sealed interface Entry
    data class LocalMedia(val uri: Uri, val mimeType: String, val name: String) : Entry
    data class RemoteMedia(val url: String, val headers: Map<String, String>) : Entry
    data class LocalSubtitle(val uri: Uri) : Entry
    data class RemoteSubtitle(val url: String, val headers: Map<String, String>) : Entry

    private val entries = ConcurrentHashMap<String, Entry>()
    private val random = SecureRandom()

    fun register(entry: Entry): String {
        // Reuse the id when the same thing is cast again.
        entries.entries.firstOrNull { it.value == entry }?.let { return it.key }
        val bytes = ByteArray(9).also(random::nextBytes)
        val id = bytes.joinToString("") { "%02x".format(it) }
        entries[id] = entry
        return id
    }

    operator fun get(id: String): Entry? = entries[id]

    companion object {
        fun base(host: String) = "http://$host:${Protocol.PHONE_PORT}"
        fun mediaUrl(host: String, id: String, name: String = "video") =
            "${base(host)}/media/$id/${URLEncoder.encode(name, "UTF-8").replace("+", "%20")}"
        fun proxyUrl(base: String, id: String, target: String) = "$base/proxy/$id?u=${URLEncoder.encode(target, "UTF-8")}"
        fun subtitleUrl(host: String, id: String) = "${base(host)}/sub/$id.vtt"
    }
}
