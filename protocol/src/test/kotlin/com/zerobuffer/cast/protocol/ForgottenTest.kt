package com.zerobuffer.cast.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ForgottenTest {
    private val marks = listOf(WatchMark("a", 5, 10, 100), WatchMark("b", 5, 10, 200), WatchMark("c", 5, 10, 300)).associateBy { it.key }

    @Test fun nothingClearedForgetsNothing() {
        assertEquals(marks, Series.forget(marks, Forgotten(), emptySet()))
        assertFalse(Forgotten().covers("a", 0))
    }

    @Test fun clearingKeepsPlaylistsAndWhatCameLater() {
        assertEquals(setOf("c"), Series.forget(marks, Forgotten(before = 200), emptySet()).keys)
        assertEquals(setOf("a", "c"), Series.forget(marks, Forgotten(before = 200), setOf("a")).keys)
    }

    @Test fun oneVideo() {
        val one = Forgotten().plus("b", 250)
        assertEquals(setOf("a", "c"), Series.forget(marks, one, emptySet()).keys)
        assertEquals(250, one.at)
        assertTrue(one.covers("b", 200))
        assertFalse(one.covers("b", 260)) // watched again
        assertFalse(one.covers(null, 200))
    }

    @Test fun anOlderPhoneSendsNone() {
        val request = Protocol.json.decodeFromString(PlaylistsRequest.serializer(), """{"playlists":[]}""")
        assertEquals(Forgotten(), request.forgotten)
    }
}
