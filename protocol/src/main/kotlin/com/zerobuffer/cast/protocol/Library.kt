package com.zerobuffer.cast.protocol

/** Where to resume a video from, or null to start at the beginning. */
object ResumePolicy {
    const val MIN_POSITION_MS = 60_000L
    const val MAX_FRACTION = 0.95
    private const val REWIND_MS = 3_000L

    fun resumeFrom(positionMs: Long, durationMs: Long, isLive: Boolean): Long? {
        if (isLive || positionMs < MIN_POSITION_MS) return null
        if (durationMs > 0 && positionMs > durationMs * MAX_FRACTION) return null // basically finished
        return (positionMs - REWIND_MS).coerceAtLeast(0)
    }

    fun isFinished(positionMs: Long, durationMs: Long): Boolean = durationMs > 0 && positionMs > durationMs * MAX_FRACTION
}

/** "Episode 2" before "Episode 10": compares runs of digits by numeric value. */
object NaturalOrder : Comparator<String> {
    private val chunk = Regex("""\d+|\D+""")

    override fun compare(a: String, b: String): Int {
        val ca = chunk.findAll(a.lowercase()).map { it.value }.toList()
        val cb = chunk.findAll(b.lowercase()).map { it.value }.toList()
        for (i in 0 until minOf(ca.size, cb.size)) {
            val x = ca[i]
            val y = cb[i]
            val cmp = if (x[0].isDigit() && y[0].isDigit()) {
                val nx = x.trimStart('0')
                val ny = y.trimStart('0')
                if (nx.length != ny.length) nx.length - ny.length else nx.compareTo(ny)
            } else {
                x.compareTo(y)
            }
            if (cmp != 0) return cmp
        }
        return ca.size - cb.size
    }
}

/**
 * The OpenSubtitles "movie hash": file size + the 64-bit little-endian word sum of the first and last
 * 64 KiB, modulo 2^64, as 16 hex digits. Identifies an exact video file.
 */
object OpenSubtitlesHash {
    const val CHUNK = 65_536

    fun compute(size: Long, head: ByteArray, tail: ByteArray): String {
        var hash = size
        hash += sumWords(head)
        hash += sumWords(tail)
        return "%016x".format(hash)
    }

    private fun sumWords(bytes: ByteArray): Long {
        var sum = 0L
        var i = 0
        while (i + 8 <= bytes.size) {
            var word = 0L
            for (b in 7 downTo 0) word = (word shl 8) or (bytes[i + b].toLong() and 0xFF)
            sum += word
            i += 8
        }
        return sum
    }
}

/** Strips release-group noise from a file / page title for subtitle search: "Movie.Name.2019.1080p.WEB-DL.x264" -> "Movie Name 2019". */
object TitleCleaner {
    private val noise = Regex(
        """\b(480p|720p|1080p|2160p|4k|uhd|hdr|hdr10|dv|web[- ]?dl|web[- ]?rip|webrip|bluray|blu[- ]?ray|brrip|bdrip|dvdrip|hdtv|x264|x265|h\.?264|h\.?265|hevc|avc|aac\d?(\.\d)?|ac3|dts|ddp?5\.1|atmos|10bit|proper|repack|extended|remux|yts|yify|rarbg|amzn|nf|hulu|dsnp)\b.*""",
        RegexOption.IGNORE_CASE,
    )

    fun clean(title: String): String {
        var t = title.substringBeforeLast('.', title).takeIf { title.substringAfterLast('.').length in 2..4 && !title.endsWith(")") } ?: title
        t = t.replace(Regex("""[._]+"""), " ")
        t = t.replace(Regex("""\[[^]]*]"""), " ")
        t = noise.replace(t, "")
        // Common site suffixes: "Watch X online free - SiteName"
        t = t.replace(Regex("""^(watch|stream)\s+""", RegexOption.IGNORE_CASE), "")
        t = t.replace(Regex("""\s+(online|full movie|free|hd)\b.*$""", RegexOption.IGNORE_CASE), "")
        t = t.split(" | ", " - ", " – ").first()
        return t.replace(Regex("""\s+"""), " ").trim().trimEnd('-', '(', ' ')
    }

    /** "S01E05" / "1x05" → season 1, episode 5. */
    fun episodeOf(title: String): Pair<Int, Int>? {
        Regex("""[Ss](\d{1,2})[ ._-]?[Ee](\d{1,3})""").find(title)?.let { return it.groupValues[1].toInt() to it.groupValues[2].toInt() }
        Regex("""\b(\d{1,2})x(\d{2,3})\b""").find(title)?.let { return it.groupValues[1].toInt() to it.groupValues[2].toInt() }
        return null
    }
}
