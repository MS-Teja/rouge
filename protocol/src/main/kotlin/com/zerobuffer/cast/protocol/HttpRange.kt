package com.zerobuffer.cast.protocol

/** Result of interpreting an HTTP `Range` header against a resource of known length. */
sealed interface ByteRange {
    /** No (usable) Range header: serve the whole resource with 200. */
    data object Full : ByteRange

    /** Serve bytes [start]..[endInclusive] with 206. */
    data class Partial(val start: Long, val endInclusive: Long) : ByteRange {
        val length: Long get() = endInclusive - start + 1
        fun contentRange(total: Long) = "bytes $start-$endInclusive/$total"
    }

    /** Range cannot be satisfied: respond 416 with `Content-Range: bytes * /total`. */
    data object Unsatisfiable : ByteRange
}

/**
 * Parses a single-range `Range: bytes=...` header (RFC 9110 §14.1.2).
 * Supports `a-b`, `a-` and suffix `-n`. Multi-range requests are answered with only their first
 * range, which every media player accepts. Unknown units or malformed values fall back to [ByteRange.Full].
 */
fun parseRange(header: String?, totalLength: Long): ByteRange {
    if (header.isNullOrBlank() || totalLength < 0) return ByteRange.Full
    val trimmed = header.trim()
    if (!trimmed.startsWith("bytes=", ignoreCase = true)) return ByteRange.Full
    val spec = trimmed.substring(6).split(',').first().trim()
    val dash = spec.indexOf('-')
    if (dash < 0) return ByteRange.Full
    val startStr = spec.substring(0, dash).trim()
    val endStr = spec.substring(dash + 1).trim()

    if (startStr.isEmpty()) {
        // Suffix range: last N bytes.
        val suffix = endStr.toLongOrNull() ?: return ByteRange.Full
        if (suffix <= 0 || totalLength == 0L) return ByteRange.Unsatisfiable
        val start = (totalLength - suffix).coerceAtLeast(0L)
        return ByteRange.Partial(start, totalLength - 1)
    }

    val start = startStr.toLongOrNull() ?: return ByteRange.Full
    if (start < 0) return ByteRange.Full
    if (start >= totalLength) return ByteRange.Unsatisfiable
    val end = if (endStr.isEmpty()) {
        totalLength - 1
    } else {
        val parsed = endStr.toLongOrNull() ?: return ByteRange.Full
        if (parsed < start) return ByteRange.Full
        parsed.coerceAtMost(totalLength - 1)
    }
    return ByteRange.Partial(start, end)
}
