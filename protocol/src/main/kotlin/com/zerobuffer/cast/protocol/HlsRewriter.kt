package com.zerobuffer.cast.protocol

import java.net.URI

/**
 * Rewrites every URL in an HLS playlist so it points somewhere else (the phone's proxy).
 * Handles media segments, variant/sub-playlists, and `URI="..."` attributes in tags such as
 * `#EXT-X-KEY`, `#EXT-X-MAP`, `#EXT-X-MEDIA`, `#EXT-X-I-FRAME-STREAM-INF` and `#EXT-X-SESSION-KEY`.
 * Relative references are resolved against [baseUrl] first.
 */
object HlsRewriter {
    private val uriAttr = Regex("""URI="([^"]*)"""")

    fun isPlaylist(url: String, contentType: String?): Boolean {
        val ct = contentType?.lowercase().orEmpty()
        if ("mpegurl" in ct) return true
        val path = url.substringBefore('?').substringBefore('#')
        return path.endsWith(".m3u8", ignoreCase = true) || path.endsWith(".m3u", ignoreCase = true)
    }

    fun rewrite(playlist: String, baseUrl: String, proxyUrlFor: (absoluteUrl: String) -> String): String {
        val base = runCatching { URI(baseUrl) }.getOrNull()
        val out = StringBuilder(playlist.length * 2)
        playlist.lineSequence().forEachIndexed { index, line ->
            if (index > 0) out.append('\n')
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> out.append(line)
                trimmed.startsWith("#") -> {
                    if (trimmed.contains("URI=\"")) {
                        out.append(
                            uriAttr.replace(line) { m ->
                                val raw = m.groupValues[1]
                                if (raw.isEmpty() || raw.startsWith("data:") || raw.startsWith("skd:")) {
                                    m.value
                                } else {
                                    "URI=\"" + proxyUrlFor(resolve(base, raw)) + "\""
                                }
                            },
                        )
                    } else {
                        out.append(line)
                    }
                }
                else -> out.append(proxyUrlFor(resolve(base, trimmed)))
            }
        }
        return out.toString()
    }

    fun resolve(base: URI?, reference: String): String {
        if (reference.startsWith("http://", true) || reference.startsWith("https://", true)) return reference
        if (base == null) return reference
        return runCatching { base.resolve(reference.replace(" ", "%20")).toString() }.getOrDefault(reference)
    }
}
