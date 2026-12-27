package com.zerobuffer.cast.protocol

/** Video sites hand out links that stop working after a while. Tells whether one is worth trying. */
object LinkAge {
    /** For links that don't say when they end. */
    const val ASSUMED_LIFE_MS = 8 * 3_600_000L

    private val stamp = Regex("""(?:^|[?&/;,~_])(?:e|exp|expire|expires|expiry|expiration|validto|valid_until|expires_at|token_expires|x-expires)[=/](\d{10}|\d{13})(?!\d)""", RegexOption.IGNORE_CASE)

    /** When the link says it ends, in ms, or null. */
    fun endsAt(url: String): Long? = stamp.findAll(url).map { it.groupValues[1] }.minOfOrNull { if (it.length == 10) it.toLong() * 1000 else it.toLong() }

    fun isOld(url: String, foundAt: Long, now: Long): Boolean = endsAt(url)?.let { now > it - 60_000 } ?: (now - foundAt > ASSUMED_LIFE_MS)
}
