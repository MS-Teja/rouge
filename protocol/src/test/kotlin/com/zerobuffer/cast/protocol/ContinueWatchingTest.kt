package com.zerobuffer.cast.protocol

import kotlinx.serialization.builtins.ListSerializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ContinueWatchingTest {
    private val hour = 3_600_000L
    private fun req(n: Int, url: String = "https://cdn.example/$n.mp4?token=a") = PlayRequest("Movie $n", url, key = "web:page$n")

    @Test fun newestFirstAndOneEntryPerVideo() {
        var list = ContinueWatching.update(emptyList(), req(1), 600_000, hour, false, 1)
        list = ContinueWatching.update(list, req(2), 700_000, hour, false, 2)
        list = ContinueWatching.update(list, req(1, "https://other.example/x.mp4?token=b"), 900_000, hour, false, 3)
        assertEquals(listOf("Movie 1", "Movie 2"), list.map { it.request.title })
        assertEquals("https://other.example/x.mp4?token=b", list.first().request.url)
        assertEquals(900_000, list.first().positionMs)
    }

    @Test fun finishedVideosLeaveTheList() {
        val list = ContinueWatching.update(emptyList(), req(1), 600_000, hour, false, 1)
        assertTrue(ContinueWatching.update(list, req(1), hour - 1_000, hour, false, 2).isEmpty())
    }

    @Test fun briefRestartKeepsTheOlderPosition() {
        val list = ContinueWatching.update(emptyList(), req(1), 600_000, hour, false, 1)
        assertEquals(list, ContinueWatching.update(list, req(1), 5_000, hour, false, 2))
    }

    @Test fun liveAndPrivateVideosAreNotSaved() {
        assertTrue(ContinueWatching.update(emptyList(), req(1), 600_000, 0, true, 1).isEmpty())
        assertTrue(ContinueWatching.update(emptyList(), req(1).copy(key = null), 600_000, hour, false, 1).isEmpty())
    }

    @Test fun listIsCapped() {
        var list = emptyList<SavedVideo>()
        repeat(30) { list = ContinueWatching.update(list, req(it), 600_000, hour, false, it.toLong()) }
        assertEquals(ContinueWatching.MAX_ITEMS, list.size)
        assertEquals("Movie 29", list.first().request.title)
    }

    @Test fun resumesSlightlyBeforeTheSavedPosition() {
        assertEquals(597_000, SavedVideo(req(1), 600_000, hour).resumed().startPositionMs)
    }

    @Test fun queueRoundTripsAndOldMessagesStillParse() {
        val q = QueueRequest(listOf(req(1), req(2)), autoPlay = false)
        assertEquals(q, Protocol.json.decodeFromString(QueueRequest.serializer(), Protocol.json.encodeToString(QueueRequest.serializer(), q)))
        val old = Protocol.json.decodeFromString(PlayRequest.serializer(), """{"title":"T","url":"http://x/y.mp4"}""")
        assertNull(old.key)
        val saved = listOf(SavedVideo(req(1), 5, 10, 1))
        val ser = ListSerializer(SavedVideo.serializer())
        assertEquals(saved, Protocol.json.decodeFromString(ser, Protocol.json.encodeToString(ser, saved)))
    }
}
