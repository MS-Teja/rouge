package com.zerobuffer.cast.protocol

import kotlinx.serialization.Serializable

/** A video the TV can start again on its own, with where it stopped. */
@Serializable
data class SavedVideo(
    val request: PlayRequest,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val updatedAt: Long = 0L,
) {
    val id: String get() = ContinueWatching.idOf(request)
    val progress: Float get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f

    /** The request to send to the player: from the saved position, or from the start when there is none. */
    fun resumed(): PlayRequest =
        request.copy(itemId = null, startPositionMs = ResumePolicy.resumeFrom(positionMs, durationMs, isLive = false) ?: 0L)
}

/** Rules for the TV's "Continue watching" row. Pure functions, so they can be unit-tested. */
object ContinueWatching {
    const val MAX_ITEMS = 12

    /** The same video cast twice is one entry, even when the site hands out a new link each time. */
    fun idOf(request: PlayRequest): String = request.key ?: request.url.substringBefore('?')

    /** Records progress: newest first; finished, live and barely started videos are left out. */
    fun update(list: List<SavedVideo>, request: PlayRequest, positionMs: Long, durationMs: Long, isLive: Boolean, now: Long): List<SavedVideo> {
        val id = idOf(request)
        val others = list.filterNot { it.id == id }
        if (isLive || request.key == null || ResumePolicy.isFinished(positionMs, durationMs)) return others
        if (positionMs < ResumePolicy.MIN_POSITION_MS) return list // keep an older, further position
        return (listOf(SavedVideo(request, positionMs, durationMs, now)) + others).take(MAX_ITEMS)
    }

    fun remove(list: List<SavedVideo>, id: String): List<SavedVideo> = list.filterNot { it.id == id }
}
