package com.zerobuffer.cast.protocol

/** Guesses stream kinds from URLs / MIME types. Shared by the sniffer and both players. */
object MediaTypes {
    const val HLS = "application/x-mpegURL"
    const val DASH = "application/dash+xml"
    const val MP4 = "video/mp4"
    const val WEBM = "video/webm"
    const val MKV = "video/x-matroska"
    const val VTT = "text/vtt"
    const val SRT = "application/x-subrip"

    private fun extensionOf(url: String): String =
        url.substringBefore('?').substringBefore('#').substringAfterLast('/').substringAfterLast('.', "").lowercase()

    fun guessVideoMime(url: String, contentType: String? = null): String? {
        val ct = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        when {
            "mpegurl" in ct -> return HLS
            "dash+xml" in ct -> return DASH
            ct.startsWith("video/") -> return ct
        }
        return when (extensionOf(url)) {
            "m3u8", "m3u" -> HLS
            "mpd" -> DASH
            "mp4", "m4v", "mov" -> MP4
            "webm" -> WEBM
            "mkv" -> MKV
            else -> null
        }
    }

    fun guessSubtitleMime(url: String, contentType: String? = null): String? {
        val ct = contentType?.lowercase().orEmpty()
        if ("vtt" in ct) return VTT
        if ("subrip" in ct || "srt" in ct) return SRT
        return when (extensionOf(url)) {
            "vtt" -> VTT
            "srt" -> SRT
            else -> null
        }
    }

    private val initChunk = Regex("""init([-_.][\w-]*)?\.(mp4|m4s|m4a|m4v|cmfv|cmfa)""")
    private val numberedChunk = Regex("""(seg|segment|chunk|frag|fragment)[-_]?\d+.*""")

    /** Media segments / init chunks that should never be shown as a standalone video. */
    fun isSegment(url: String): Boolean {
        val path = url.substringBefore('?').lowercase()
        val name = path.substringAfterLast('/')
        return name.endsWith(".ts") || name.endsWith(".m4s") || name.endsWith(".aac") ||
            name.matches(initChunk) || name.matches(numberedChunk)
    }
}
