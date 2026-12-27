package com.zerobuffer.cast.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class ShowsTest {
    private val site = "https://moviebox.example"
    private fun ep(path: String) = Shows.of(site + path)?.let { Triple(it.show.removePrefix("moviebox.example/"), it.season, it.episode) }

    @Test fun readsTheUsualWaysToWriteAnEpisode() {
        assertEquals(Triple("watch/tv/1399", 5, 13), ep("/watch/tv/1399/5/13"))
        assertEquals(Triple("tv/planet-stories", 1, 3), ep("/tv/planet-stories/season-1/episode-3"))
        assertEquals(Triple("watch/planet-stories-x7k2p", null, 12), ep("/watch/planet-stories-x7k2p/ep-12"))
        assertEquals(Triple("watch/planet-stories", null, 1104), ep("/watch/planet-stories/episode-1104"))
        assertEquals(Triple("planet-stories", 1, 3), ep("/planet-stories-s01e03"))
        assertEquals(Triple("planet-stories", 2, 3), ep("/planet-stories-season-2-episode-3-hd"))
        assertEquals(Triple("planet-stories", null, 7), ep("/planet-stories-episode-7"))
        assertEquals(Triple("watch/id=1399", 1, 3), ep("/watch?id=1399&season=1&episode=3"))
    }

    @Test fun otherPagesAreNoEpisodes() {
        for (path in listOf("", "/", "/movie/693134", "/watch/movie/693134", "/movie/the-long-road-2024", "/tv/1399", "/watch?v=dQw4w9WgXcQ", "/watch/planet-stories?ep=107257", "/2024/11/some-news", "/e/abc123"))
            assertNull(ep(path), path)
        assertNull(Shows.of(null))
        assertNull(Shows.of("content://media/external/video/1"))
    }

    @Test fun oneNameForAllEpisodesOfASeries() {
        assertEquals(Shows.keyOf("$site/tv/1399/1/3"), Shows.keyOf("$site/tv/1399/2/11?server=2"))
        assertEquals(Shows.keyOf("https://www.moviebox.example/watch/a-b/ep-1"), Shows.keyOf("$site/watch/a-b/ep-2"))
        assertNotEquals(Shows.keyOf("$site/tv/1399/1/3"), Shows.keyOf("$site/tv/1421/1/3"))
        assertNotEquals(Shows.keyOf("$site/movie/1"), Shows.keyOf("$site/movie/2"))
        assertNotEquals(Shows.keyOf("$site/watch?v=a"), Shows.keyOf("$site/watch?v=b"))
        assertNotEquals(Shows.keyOf("$site/#/movie/1"), Shows.keyOf("$site/#/movie/2"))
    }

    @Test fun titles() {
        assertEquals("Planet Stories S05E13", Shows.titled("Planet Stories", "$site/tv/1399/5/13"))
        assertEquals("Planet Stories Episode 12", Shows.titled("Planet Stories", "$site/watch/x/ep-12"))
        assertEquals("Planet Stories S05E13", Shows.titled("Planet Stories S05E13", "$site/tv/1399/5/13"))
        assertEquals("The Long Road", Shows.titled("The Long Road", "$site/movie/1"))
        assertEquals("Planet Stories" to "S5 E13", Shows.split("Planet Stories S05E13"))
        assertEquals("Planet Stories" to "Episode 12", Shows.split("Planet Stories - Episode 12"))
        assertEquals("Planet Stories" to "Episode 12", Shows.split("Planet Stories Episode 12"))
        for (whole in listOf("The Long Road", "Episode 3", "S1 E3", "Star Wars Episode IV", "Apollo 13")) assertEquals(whole to null, Shows.split(whole))
    }

    @Test fun aPageThatOnlyNamesItsSiteStillSaysWhichEpisode() {
        assertEquals("Moviebox S05E13", PageNames.best(listOf("Moviebox"), "$site/watch/tv/1421/5/13"))
        assertEquals("Moviebox S05E13", PageNames.best(listOf("Moviebox S05E13"), "$site/watch/tv/1421/5/13"))
        assertEquals("Planet Stories S05E13", PageNames.best(listOf("Moviebox S05E13", "Planet Stories"), "$site/watch/tv/1421/5/13"))
        assertEquals(true, PageNames.isSiteName("Moviebox S05E13", "$site/watch/tv/1421/5/13"))
        assertEquals("Planet stories Episode 12", PageNames.best(listOf("Moviebox"), "$site/watch/planet-stories/ep-12"))
        assertEquals("Planet stories S02E03", PageNames.best(listOf("Moviebox"), "$site/planet-stories-season-2-episode-3"))
    }

    @Test fun onlyTheLatestEpisodeIsUnfinishedBusiness() {
        fun saved(path: String, at: Long) = SavedVideo(PlayRequest(url = "https://cdn.example/$at", title = "x", key = "web:$site$path"), positionMs = 600_000, durationMs = 1_500_000, updatedAt = at)
        val e12 = saved("/tv/1421/5/12", 10)
        val e13 = saved("/tv/1421/5/13", 20)
        val film = saved("/movie/7", 5)
        assertEquals(listOf(e13, film), Shows.current(listOf(e13, e12, film), emptyList()))
        // Episode 14 was watched to the end: nothing of the series is half-way any more.
        assertEquals(listOf(film), Shows.current(listOf(e13, e12, film), listOf(WatchMark("web:$site/tv/1421/5/14", 1_500_000, 1_500_000, 30))))
        assertEquals(listOf(e13), Shows.current(listOf(e13), listOf(WatchMark("web:$site/tv/1421/5/13", 600_000, 1_500_000, 20))))
        // A glance at episode 14 changes nothing.
        assertEquals(listOf(e13, film), Shows.current(listOf(e13, e12, film), listOf(WatchMark("web:$site/tv/1421/5/14", 9_000, 1_500_000, 30))))
    }

    @Test fun carriesOnWithTheRightEpisode() {
        // "a1h": episode 1 of series a, stopped half-way; d is done, g only a glance.
        fun front(vararg newestFirst: String) = Shows.front(newestFirst.toList(), { it.take(1) }, { it.endsWith("h") }, { it.endsWith("d") })
        assertEquals(listOf("a2h"), front("a2h", "a1h"))
        assertEquals(listOf("a1h"), front("a2g", "a1h"))
        assertEquals(listOf("a2g"), front("a2g", "a1d"))
        assertEquals(emptyList(), front("a2d", "a1h"))
        assertEquals(emptyList(), front("a1g"))
        assertEquals(listOf("b1h", "a3h"), front("b1h", "a3h", "a2d", "a1h"))
    }
}
