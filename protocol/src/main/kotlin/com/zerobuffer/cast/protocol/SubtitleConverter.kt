package com.zerobuffer.cast.protocol

/** Converts SubRip (.srt) subtitles to WebVTT, which is what Chromecast receivers accept. */
object SubtitleConverter {
    private val srtTimestamp = Regex("""(\d{1,2}):(\d{2}):(\d{2})[,.](\d{1,3})""")
    private val cueTimingLine = Regex("""^\s*\d{1,2}:\d{2}:\d{2}[,.]\d{1,3}\s*-->\s*\d{1,2}:\d{2}:\d{2}[,.]\d{1,3}.*$""")

    fun isVtt(text: String): Boolean = text.trimStart('﻿', ' ', '\n', '\r', '\t').startsWith("WEBVTT")

    fun toVtt(text: String): String = if (isVtt(text)) text.removePrefix("﻿") else srtToVtt(text)

    fun srtToVtt(srt: String): String {
        val normalized = srt.removePrefix("﻿").replace("\r\n", "\n").replace('\r', '\n')
        val out = StringBuilder("WEBVTT\n\n")
        normalized.lineSequence().forEach { line ->
            if (cueTimingLine.matches(line)) {
                out.append(
                    srtTimestamp.replace(line) { m ->
                        val (h, mi, s, ms) = m.destructured
                        "${h.padStart(2, '0')}:$mi:$s.${ms.padEnd(3, '0')}"
                    }.trim(),
                )
            } else {
                out.append(line)
            }
            out.append('\n')
        }
        return out.toString()
    }

    private val vttTimestamp = Regex("""(?:(\d{1,2}):)?(\d{2}):(\d{2})\.(\d{3})""")

    /**
     * Shifts every cue of a WebVTT document by [offsetMs] (positive = show later). Cues pushed before
     * zero are clamped to zero. Only timing lines are touched.
     */
    fun shift(vtt: String, offsetMs: Long): String {
        if (offsetMs == 0L) return vtt
        return vtt.lineSequence().joinToString("\n") { line ->
            if (!line.contains("-->")) return@joinToString line
            vttTimestamp.replace(line) { m ->
                val (h, mi, s, ms) = m.destructured
                val total = (h.ifEmpty { "0" }.toLong() * 3_600_000) + mi.toLong() * 60_000 + s.toLong() * 1_000 + ms.toLong()
                formatVtt((total + offsetMs).coerceAtLeast(0))
            }
        }
    }

    fun formatVtt(ms: Long): String =
        "%02d:%02d:%02d.%03d".format(ms / 3_600_000, (ms / 60_000) % 60, (ms / 1_000) % 60, ms % 1_000)
}
