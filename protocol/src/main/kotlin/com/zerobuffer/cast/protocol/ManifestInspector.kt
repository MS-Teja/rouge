package com.zerobuffer.cast.protocol

import java.net.URI

data class StreamVariant(
    val url: String,
    val bandwidth: Long,
    val width: Int? = null,
    val height: Int? = null,
    val codecs: String? = null,
    val frameRate: Float? = null,
) {
    val label: String get() = height?.let { "${it}p" } ?: "${bandwidth / 1000} kbps"
}

/** What we learned by reading a stream's manifest. Null fields = unknown. */
data class ManifestInfo(
    val isMaster: Boolean = false,
    val variants: List<StreamVariant> = emptyList(),
    val isLive: Boolean? = null,
    val durationSec: Double? = null,
) {
    val maxHeight: Int? get() = variants.mapNotNull { it.height }.maxOrNull()
}

/** Parses HLS playlists and DASH manifests just enough to label streams (quality, live, length). */
object ManifestInspector {
    private val attr = Regex("""([A-Z0-9-]+)=("[^"]*"|[^,]*)""")

    fun parseHls(text: String, baseUrl: String): ManifestInfo {
        val base = runCatching { URI(baseUrl) }.getOrNull()
        val lines = text.lineSequence().map { it.trim() }.toList()
        if (lines.any { it.startsWith("#EXT-X-STREAM-INF") }) {
            val variants = ArrayList<StreamVariant>()
            for ((i, line) in lines.withIndex()) {
                if (!line.startsWith("#EXT-X-STREAM-INF:")) continue
                val uri = lines.drop(i + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: continue
                val a = attributes(line.substringAfter(':'))
                val res = a["RESOLUTION"]?.split('x')
                variants += StreamVariant(
                    url = HlsRewriter.resolve(base, uri),
                    bandwidth = a["AVERAGE-BANDWIDTH"]?.toLongOrNull() ?: a["BANDWIDTH"]?.toLongOrNull() ?: 0L,
                    width = res?.getOrNull(0)?.toIntOrNull(),
                    height = res?.getOrNull(1)?.toIntOrNull(),
                    codecs = a["CODECS"],
                    frameRate = a["FRAME-RATE"]?.toFloatOrNull(),
                )
            }
            return ManifestInfo(isMaster = true, variants = variants.distinctBy { it.url }.sortedByDescending { it.height ?: 0 })
        }
        val ended = lines.any { it.startsWith("#EXT-X-ENDLIST") } ||
            lines.any { it.startsWith("#EXT-X-PLAYLIST-TYPE:VOD") }
        val duration = lines.filter { it.startsWith("#EXTINF:") }
            .sumOf { it.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0 }
        return ManifestInfo(isMaster = false, isLive = !ended, durationSec = if (ended) duration else null)
    }

    fun parseDash(text: String): ManifestInfo {
        val live = Regex("""<MPD[^>]*\btype\s*=\s*"dynamic"""").containsMatchIn(text)
        val duration = Regex("""mediaPresentationDuration\s*=\s*"([^"]+)"""").find(text)?.groupValues?.get(1)?.let(::isoDurationSec)
        val heights = Regex("""<Representation[^>]*\bheight\s*=\s*"(\d+)"""").findAll(text).map { it.groupValues[1].toInt() }.toSet()
        val variants = heights.sortedDescending().map { StreamVariant(url = "", bandwidth = 0, height = it) }
        return ManifestInfo(isMaster = true, variants = variants, isLive = live, durationSec = if (live) null else duration)
    }

    /** ISO-8601 duration like PT1H52M3.5S. */
    fun isoDurationSec(value: String): Double? {
        val m = Regex("""P(?:(\d+)D)?T?(?:(\d+)H)?(?:(\d+)M)?(?:([\d.]+)S)?""").matchEntire(value.trim()) ?: return null
        val (d, h, mi, s) = m.destructured
        return (d.toDoubleOrNull() ?: 0.0) * 86400 + (h.toDoubleOrNull() ?: 0.0) * 3600 +
            (mi.toDoubleOrNull() ?: 0.0) * 60 + (s.toDoubleOrNull() ?: 0.0)
    }

    private fun attributes(list: String): Map<String, String> =
        attr.findAll(list).associate { it.groupValues[1] to it.groupValues[2].trim('"') }
}
