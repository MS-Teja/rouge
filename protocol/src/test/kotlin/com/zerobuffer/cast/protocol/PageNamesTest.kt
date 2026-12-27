package com.zerobuffer.cast.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PageNamesTest {
    private fun best(url: String, vararg titles: String?) = PageNames.best(titles.toList(), url)

    @Test fun theSitesOwnNameIsNotATitle() {
        assertEquals("The Long Road", best("https://moviebox.example/movie/118340", "Moviebox", "The Long Road"))
        assertEquals("The Long Road", best("https://www.moviebox.example/x", "The Long Road - Moviebox"))
        assertEquals("The Long Road", best("https://moviebox.example/x", "Moviebox | Watch Free Movies Online", "The Long Road"))
        assertTrue(PageNames.isSiteName("Moviebox", "https://moviebox.example/movie/1"))
        assertTrue(PageNames.isSiteName("Moviebox.example", "https://moviebox.example/movie/1"))
        assertFalse(PageNames.isSiteName("The Long Road", "https://moviebox.example/movie/1"))
    }

    @Test fun aGoodTitleStaysAsItIs() {
        assertEquals("Spider-Man: No Way Home", best("https://a.example/x", "Spider-Man: No Way Home"))
        assertEquals("Big Buck Bunny : Blender Foundation", best("https://archive.org/details/BigBuckBunny", "Big Buck Bunny : Blender Foundation"))
        assertEquals("The Road - Part 2", best("https://a.example/x", "The Road - Part 2"))
    }

    @Test fun slogansGo() {
        assertEquals("Big Buck Bunny", best("https://archive.org/details/x", "Big Buck Bunny - Free Download, Borrow, and Streaming - Internet Archive", "Big Buck Bunny"))
        assertEquals("The Road - Part 2", best("https://a.example/x", "The Road - Part 2", "The Road"))
    }

    @Test fun slogansAroundTheNameGo() {
        val ep = "https://movieboxtv.example/watch/planet-stories-odmau/ep-12"
        assertEquals("Planet Stories Episode 12", best(ep, "Anime Planet Stories Episode 12 Watch Online Free - Moviebox", "Planet Stories"))
        // The heading may be hidden on a small screen.
        assertEquals("Planet Stories Episode 12", best(ep, "Anime Planet Stories Episode 12 Watch Online Free - Moviebox"))
        val title = "Watch Planet Stories Season 2: Out of the Dark Online with SUB/DUB - Moviebox"
        assertEquals("Planet Stories Season 2: Out of the Dark", best("https://movieboxtv.example/watch/planet-stories-3eukp", title, "Planet Stories Season 2: Out of the Dark"))
        assertEquals("Planet Stories Season 2: Out of the Dark", best("https://movieboxtv.example/watch/planet-stories-3eukp", title))
        // Only the title knows the episode here, so it stays.
        assertEquals("Planet Stories Episode 12", best("https://moviebox.example/watch/planet", "Planet Stories Episode 12 Watch Online Free", "Planet Stories"))
        // Names that merely contain such words are left alone.
        assertEquals("Watch the Skies", best("https://a.example/x", "Watch the Skies"))
        assertEquals("The Movie Show", best("https://a.example/x", "The Movie Show", "Show"))
        assertEquals("Home Online", best("https://a.example/x", "Home Online: The Return", "Home Online").substringBefore(":"))
        assertTrue(PageNames.isSiteName("Moviebox", "https://movieboxtv.example/movie/1"))
        assertFalse(PageNames.isSiteName("Movieb", "https://movieboxtv.example/movie/1"))
    }

    @Test fun namesFromTheAddress() {
        assertEquals("The long road", best("https://moviebox.example/movie/the-long-road-118340", "Moviebox"))
        assertEquals("The long road 2024", best("https://moviebox.example/watch-the-long-road-2024.html", "Moviebox"))
        assertEquals("Sintel", best("https://moviebox.example/movie/sintel", "Moviebox"))
        assertEquals("Sintel", best("https://moviebox.example/#/movie/sintel", "Moviebox"))
        // Nothing to go by: better the site than a number.
        assertEquals("Moviebox", best("https://moviebox.example/movie/118340", "Moviebox"))
        assertEquals("Moviebox", best("https://moviebox.example/watch", "Moviebox"))
        assertEquals("", best("https://moviebox.example/"))
    }

    @Test fun episodesKeepTheirNumbers() {
        assertEquals("Planet stories S01E03", best("https://moviebox.example/tv/planet-stories/season-1/episode-3", "Moviebox"))
        assertEquals("Planet Stories S02E11", best("https://moviebox.example/tv/1399/2/11", "Planet Stories"))
        assertEquals("Planet Stories S01E03", best("https://moviebox.example/watch/1399?season=1&episode=3", "Planet Stories"))
        assertEquals("Planet Stories S01E03", best("https://moviebox.example/tv/1399/1/3", "Planet Stories S01E03"))
        assertEquals("Planet Stories", best("https://moviebox.example/tv/1399", "Planet Stories"))
    }
}
