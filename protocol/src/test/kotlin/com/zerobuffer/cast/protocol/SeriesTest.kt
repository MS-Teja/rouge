package com.zerobuffer.cast.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SeriesTest {
    private val hour = 3_600_000L
    private fun marks(vararg m: WatchMark) = m.associateBy { it.key }
    private fun done(key: String, at: Long) = WatchMark(key, hour, hour, at)
    private fun half(key: String, at: Long) = WatchMark(key, hour / 2, hour, at)
    private val keys = listOf("a", "b", "c")

    @Test fun startsAtTheFirst() = assertEquals(0, Series.nextIndex(keys) { null })

    @Test fun carriesOnInTheMiddleOfAnEpisode() = assertEquals(1, Series.nextIndex(keys, marks(done("a", 1), half("b", 2))::get))

    @Test fun movesOnAfterAFinishedEpisode() = assertEquals(2, Series.nextIndex(keys, marks(done("a", 1), done("b", 2))::get))

    @Test fun theLastWatchedCounts() = assertEquals(0, Series.nextIndex(keys, marks(half("a", 9), done("b", 2))::get))

    @Test fun startsOverAfterTheLast() = assertEquals(0, Series.nextIndex(keys, marks(done("a", 1), done("b", 2), done("c", 3))::get))

    @Test fun anUnrecordedVideoIsNoTrouble() = assertEquals(1, Series.nextIndex(listOf(null, "b"), marks(half("b", 1))::get))

    @Test fun countsWatched() {
        val m = marks(done("a", 1), half("b", 2))
        assertEquals(1, Series.watchedCount(keys, m::get))
        assertTrue(Series.started(keys, m::get))
        assertFalse(Series.started(keys) { null })
    }

    @Test fun anOlderMarkDoesNotWin() {
        val m = marks(done("a", 5))
        assertEquals(m, Series.record(m, half("a", 3)))
        assertEquals(half("a", 7), Series.record(m, half("a", 7))["a"])
    }

    @Test fun keepsTheNewestMarks() {
        var m = emptyMap<String, WatchMark>()
        for (i in 0..Series.MAX_MARKS) m = Series.record(m, half("k$i", i.toLong()))
        assertEquals(Series.MAX_MARKS, m.size)
        assertFalse("k0" in m)
    }

    @Test fun startingAPlaylistReplacesTheLastOneButKeepsWhatWasAddedByHand() {
        val queue = listOf("old 2", "mine", "old 3")
        assertEquals(listOf("c", "mine"), Series.queueAfter(listOf("a", "b", "c"), 1, queue) { it.startsWith("old") })
    }

    @Test fun movesOneEntry() {
        assertEquals(listOf("b", "c", "a"), Series.moved(listOf("a", "b", "c"), 0, 2))
        assertEquals(listOf("c", "a", "b"), Series.moved(listOf("a", "b", "c"), 2, 0))
        assertEquals(listOf("a", "b"), Series.moved(listOf("a", "b"), 5, 0))
        assertEquals(listOf("b", "a"), Series.moved(listOf("a", "b"), 0, 9))
    }

    @Test fun namesASeries() {
        assertEquals("Planet Stories", Series.suggestName(listOf("Planet.Stories.S01E03.1080p.mkv", "Planet.Stories.S01E04.1080p.mkv")))
        assertEquals("Planet Stories", Series.suggestName(listOf("Planet Stories Episode 1", "Planet Stories Episode 2")))
        assertEquals("", Series.suggestName(listOf("One film", "Another")))
        assertEquals("Sintel", Series.suggestName(listOf("Sintel")))
    }

    @Test fun episodesDropTheNameOfTheirSeries() {
        assertEquals(listOf("Episode 3", "Episode 4"), Series.episodeNames(listOf("Planet.Stories.S01E03.1080p.mkv", "Planet Stories S01E04")))
        assertEquals(listOf("S1 E10", "S2 E1"), Series.episodeNames(listOf("Planet Stories S01E10", "Planet Stories S02E01")))
        assertEquals(listOf("Part one", "Part two"), Series.episodeNames(listOf("Holiday - part one", "Holiday - part two")))
        assertEquals(listOf("Sintel", "Big Buck Bunny"), Series.episodeNames(listOf("Sintel", "Big Buck Bunny")))
        assertEquals(listOf("Show 1", "Show 2"), Series.episodeNames(listOf("Show 1", "Show 2")))
        assertEquals(listOf("Sintel"), Series.episodeNames(listOf("Sintel")))
        assertEquals(emptyList(), Series.episodeNames(emptyList()))
    }
}
