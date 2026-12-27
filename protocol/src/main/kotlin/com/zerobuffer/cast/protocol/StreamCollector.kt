package com.zerobuffer.cast.protocol

data class DetectedStream(
    val url: String,
    val mimeType: String,
    val headers: Map<String, String>,
    val pageTitle: String,
    val pageUrl: String,
    /** Extra HLS playlists (renditions of the same video) folded into this entry. */
    val variantsHidden: Int = 0,
    /** Filled in after the manifest has been read. */
    val info: ManifestInfo? = null,
) {
    /** Pre-roll ads and previews: short, finished videos. */
    val looksLikeAd: Boolean get() = info?.isLive == false && (info.durationSec ?: Double.MAX_VALUE) < 60.0
}

data class DetectedSubtitle(
    val url: String,
    val mimeType: String,
    val headers: Map<String, String>,
    val label: String,
)

/**
 * Turns the raw stream of network requests seen by the in-app browser into a short, de-duplicated
 * list of castable videos. Not thread-safe: call from one thread.
 *
 * Rules:
 * - Only http(s) URLs with a recognisable video type; media segments / init chunks are ignored.
 * - The same resource requested again (byte ranges, refreshed tokens) updates the entry in place.
 * - The first HLS playlist from a host is assumed to be the master playlist; later playlists from
 *   the same host are its renditions and are folded into it.
 */
class StreamCollector(private val maxItems: Int = 20) {
    private val videoEntries = ArrayList<DetectedStream>()
    private val subtitleEntries = ArrayList<DetectedSubtitle>()

    /** Newest first, with ad-like clips (short, finished) pushed to the bottom. */
    val videos: List<DetectedStream> get() = videoEntries.sortedBy { it.looksLikeAd }
    val subtitles: List<DetectedSubtitle> get() = subtitleEntries.toList()

    /** Returns true when the visible list changed in a way worth telling the user about (a new video). */
    fun offerVideo(
        url: String,
        contentType: String?,
        headers: Map<String, String>,
        pageTitle: String,
        pageUrl: String,
        /** Headers reconstructed from the requesting frame: they replace others. Untrusted ones only fill gaps. */
        trusted: Boolean = false,
    ): Boolean {
        if (!isHttp(url) || MediaTypes.isSegment(url)) return false
        val mime = MediaTypes.guessVideoMime(url, contentType) ?: return false
        val key = keyOf(url)

        val existing = videoEntries.indexOfFirst { keyOf(it.url) == key }
        if (existing >= 0) {
            // Different sightings of the same stream carry different headers. Trusted ones (from the frame that
            // made the request) win; untrusted ones never override, they only add missing keys.
            val old = videoEntries[existing].headers
            val fresh = headers.filterValues { it.isNotBlank() }
            val merged = if (trusted) old + fresh else old + fresh.filterKeys { it !in old }
            videoEntries[existing] = videoEntries[existing].copy(url = url, headers = merged)
            return false
        }
        if (mime == MediaTypes.HLS) {
            val host = hostOf(url)
            val master = videoEntries.indexOfFirst { it.mimeType == MediaTypes.HLS && hostOf(it.url) == host }
            if (master >= 0) {
                videoEntries[master] = videoEntries[master].let { it.copy(variantsHidden = it.variantsHidden + 1) }
                return false
            }
        }
        videoEntries.add(0, DetectedStream(url, mime, headers, pageTitle.ifBlank { "Web video" }, pageUrl))
        while (videoEntries.size > maxItems) videoEntries.removeAt(videoEntries.lastIndex)
        return true
    }

    /** Attaches manifest details to the entry for [url]. Returns true if an entry was updated. */
    fun enrich(url: String, info: ManifestInfo): Boolean {
        val i = videoEntries.indexOfFirst { it.url == url }
        if (i < 0) return false
        videoEntries[i] = videoEntries[i].copy(info = info)
        return true
    }

    /** The page title often arrives (or improves, e.g. og:title) after its videos were found. */
    fun retitle(pageUrl: String, title: String): Boolean {
        if (title.isBlank()) return false
        var changed = false
        for (i in videoEntries.indices) {
            val e = videoEntries[i]
            if (e.pageUrl == pageUrl && e.pageTitle != title) {
                videoEntries[i] = e.copy(pageTitle = title)
                changed = true
            }
        }
        return changed
    }

    fun offerSubtitle(url: String, contentType: String?, headers: Map<String, String>): Boolean {
        if (!isHttp(url)) return false
        val mime = MediaTypes.guessSubtitleMime(url, contentType) ?: return false
        val key = keyOf(url)
        if (subtitleEntries.any { keyOf(it.url) == key }) return false
        val name = url.substringBefore('?').substringAfterLast('/').ifBlank { "subtitle" }
        subtitleEntries.add(0, DetectedSubtitle(url, mime, headers, name.take(40)))
        while (subtitleEntries.size > maxItems) subtitleEntries.removeAt(subtitleEntries.lastIndex)
        return true
    }

    fun clear() {
        videoEntries.clear()
        subtitleEntries.clear()
    }

    private fun isHttp(url: String) = url.startsWith("http://", true) || url.startsWith("https://", true)

    private fun keyOf(url: String) = url.substringBefore('#').substringBefore('?').lowercase()

    private fun hostOf(url: String) = url.substringAfter("://").substringBefore('/').substringBefore('?').lowercase()
}
