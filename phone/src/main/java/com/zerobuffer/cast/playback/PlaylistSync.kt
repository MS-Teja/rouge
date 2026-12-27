package com.zerobuffer.cast.playback

import com.zerobuffer.cast.data.Library
import com.zerobuffer.cast.protocol.Playlist
import com.zerobuffer.cast.protocol.PlaylistsRequest
import com.zerobuffer.cast.protocol.Protocol
import com.zerobuffer.cast.tv.CastRouter
import com.zerobuffer.cast.tv.CompanionClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Gives the TV a copy of the playlists, so they can be played with the remote, and learns what was watched there. */
class PlaylistSync(
    scope: CoroutineScope,
    private val router: CastRouter,
    private val companion: CompanionClient,
    private val library: Library,
) {
    init {
        scope.launch {
            library.storedQueue.await() // everything has been read
            combine(companion.connected, companion.tvProtocolVersion, library.playlists, library.forgotten) { up, version, lists, forgotten ->
                (lists to forgotten).takeIf { up && (version ?: 0) >= Protocol.VERSION_PLAYLISTS }
            }.distinctUntilChanged().collectLatest { news ->
                news ?: return@collectLatest
                // Several changes in a row are one. The TV can't undo, so it hears of a cleared history once "Undo" is gone.
                delay(maxOf(400, news.second.at + UNDO_MS - System.currentTimeMillis()).coerceAtMost(UNDO_MS))
                companion.fetchMarks()?.forEach(library::mark)
                while (!send()) delay(5_000)
            }
        }
    }

    private suspend fun send(): Boolean {
        val lists = library.playlists.value.map { list ->
            val items = list.items.mapNotNull { QueueItem.of(it, playlistId = list.id) }.mapNotNull(router::tvRequest)
            Playlist(list.id, list.name, items.map { it.copy(itemId = null) }, list.updatedAt)
        }
        val keys = lists.flatMap { list -> list.items.mapNotNull { it.key } }.toSet()
        return companion.sendPlaylists(PlaylistsRequest(lists, library.marks.value.values.filter { it.key in keys }, library.forgotten.value)).isSuccess
    }

    private companion object {
        const val UNDO_MS = 8_000L
    }
}
