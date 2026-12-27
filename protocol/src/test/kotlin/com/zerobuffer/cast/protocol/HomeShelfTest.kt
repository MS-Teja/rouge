package com.zerobuffer.cast.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HomeShelfTest {
    private val labels = HomeShelf.Labels({ "$it min left" }, "Continue watching", "Up next", "Video")

    private fun request(name: String, key: String? = name, url: String = "https://cdn/$name.mp4", title: String = name) =
        PlayRequest(title = title, url = url, key = key)

    private fun saved(name: String, at: Long, position: Long = 600_000, duration: Long = 2_640_000) =
        SavedVideo(request(name), position, duration, at)

    private fun rows(saved: List<SavedVideo> = emptyList(), queue: List<PlayRequest> = emptyList()) =
        HomeShelf.rows(saved, queue, labels)

    @Test fun nothingToShow() {
        assertTrue(rows().isEmpty())
        assertNull(HomeShelf.find(emptyList(), emptyList(), "anything"))
    }

    @Test fun resumeNewestFirstThenQueueInOrder() {
        val out = rows(listOf(saved("old", 1), saved("new", 2)), listOf(request("b"), request("a")))
        assertEquals(listOf("new", "old", "b", "a"), out.map { it.title })
        assertEquals(listOf("resume", "resume", "next", "next"), out.map { it.kind.wire })
        assertEquals(listOf("34 min left", "34 min left", "Up next", "Up next"), out.map { it.subtitle })
        assertEquals(listOf(227, 227, -1, -1), out.map { it.progress })
    }

    @Test fun atMostTenRows() {
        val many = (1..8).map { saved("s$it", it.toLong()) }
        val queue = (1..8).map { request("q$it") }
        val out = rows(many, queue)
        assertEquals(HomeShelf.MAX_ROWS, out.size)
        assertEquals(listOf("q1", "q2"), out.takeLast(2).map { it.title })
        assertEquals(10, rows((1..12).map { saved("s$it", it.toLong()) }, queue).count { it.kind == HomeShelf.Kind.RESUME })
    }

    @Test fun oddDurations() {
        val row = rows(listOf(saved("a", 1, position = 90_000, duration = 0))).single()
        assertEquals(-1, row.progress)
        assertEquals("Continue watching", row.subtitle)
        val past = rows(listOf(saved("a", 1, position = 9_000, duration = 1_000))).single()
        assertEquals(1000, past.progress)
        assertEquals("1 min left", past.subtitle)
    }

    @Test fun resumeIdSurvivesANewLinkAndProgress() {
        val first = SavedVideo(request("x", key = "page", url = "https://cdn/token1/v.m3u8"), 100_000, 900_000, 1)
        val again = SavedVideo(request("x", key = "page", url = "https://cdn/token2/v.m3u8"), 500_000, 900_000, 2)
        assertEquals(HomeShelf.resumeId(first), HomeShelf.resumeId(again))
        // A fixed value: the id must not change between app versions or restarts.
        assertEquals("ba7816bf8f01cfea", HomeShelf.resumeId(SavedVideo(request("x", key = "abc"))))
    }

    @Test fun queuedIdsTellVideosFromOnePageApart() {
        val one = request("one", key = "page", url = "https://cdn/1.mp4?sig=a")
        val two = request("two", key = "page", url = "https://cdn/2.mp4")
        assertNotEquals(HomeShelf.queuedId(one), HomeShelf.queuedId(two))
        assertEquals(HomeShelf.queuedId(one), HomeShelf.queuedId(one.copy(url = "https://cdn/1.mp4?sig=b")))
        val out = rows(queue = listOf(one, two))
        assertEquals(2, out.map { it.id }.distinct().size)
        assertEquals(listOf<String?>(null, null), out.map { it.still }, "one still can't picture both")
    }

    @Test fun aVideoBothSavedAndQueuedKeepsDistinctIdsAndItsStill() {
        val video = saved("a", 1)
        val out = rows(listOf(video), listOf(video.request))
        assertNotEquals(out[0].id, out[1].id)
        assertEquals(out[0].still, out[1].still)
        assertEquals(video, HomeShelf.find(listOf(video), listOf(video.request), out[0].id)?.saved)
        assertEquals(video.request, HomeShelf.find(listOf(video), listOf(video.request), out[1].id)?.queued)
    }

    @Test fun repeatedEntriesAreListedOnce() {
        assertEquals(2, rows(listOf(saved("a", 1), saved("a", 2)), listOf(request("b"), request("b"))).size)
    }

    @Test fun removedItemIsNotFound() {
        val id = rows(listOf(saved("a", 1))).single().id
        assertNull(HomeShelf.find(emptyList(), listOf(request("b")), id))
    }

    @Test fun titlesAreCleanedOnlyWhenTheyNeedIt() {
        fun title(raw: String) = HomeShelf.displayTitle(raw, "Video")
        assertEquals("Movie Name 2019", title("Movie.Name.2019.1080p.WEB-DL.x264-GRP.mkv"))
        assertEquals("Big Buck Bunny", title("Watch Big Buck Bunny online free - SomeSite"))
        assertEquals("Dr. No", title("Dr. No"))
        assertEquals("Show - Part 2", title("Show - Part 2"))
        assertEquals("Two lines", title(" Two\nlines "))
        assertEquals("Video", title("   "))
        assertEquals("Video", title("..."))
    }

    @Test fun signatureIgnoresPlaybackProgressUnlessAsked() {
        val before = rows(listOf(saved("a", 1, position = 100_000)))
        val after = rows(listOf(saved("a", 2, position = 700_000)))
        val none = { _: String -> 0L }
        assertEquals(HomeShelf.signature(before, false, none), HomeShelf.signature(after, false, none))
        assertNotEquals(HomeShelf.signature(before, true, none), HomeShelf.signature(after, true, none))
        assertNotEquals(HomeShelf.signature(before, false, none), HomeShelf.signature(before, false) { 5L }, "picture appeared")
        assertEquals(HomeShelf.signature(before, false) { 5L }, HomeShelf.signature(before, false) { 9L })
    }

    @Test fun signatureSeesAddRemoveAndReorder() {
        val none = { _: String -> 0L }
        fun sign(vararg names: String) = HomeShelf.signature(rows(queue = names.map { request(it) }), false, none)
        assertNotEquals(sign("a"), sign("a", "b"))
        assertNotEquals(sign("a", "b"), sign("b", "a"))
    }

    @Test fun blackFrames() {
        val black = IntArray(1000) { 0xFF000000.toInt() }
        assertTrue(HomeShelf.isMostlyBlack(black))
        assertTrue(HomeShelf.isMostlyBlack(IntArray(1000) { 0xFF101010.toInt() }))
        assertTrue(HomeShelf.isMostlyBlack(IntArray(0)))
        black.fill(0xFFFFFFFF.toInt(), 0, 10)
        assertTrue(HomeShelf.isMostlyBlack(black), "a little subtitle text on black")
        black.fill(0xFF206080.toInt(), 0, 100)
        assertFalse(HomeShelf.isMostlyBlack(black))
    }

    @Test fun aSeriesOffersItsNextEpisode() {
        val list = Playlist("p1", "Planet Stories", (1..3).map { request("e$it", title = "Planet Stories S01E0$it") })
        val done = mapOf("e1" to WatchMark("e1", 1_000_000, 1_000_000, 5))
        fun row(marks: Map<String, WatchMark>, saved: List<SavedVideo> = emptyList()) = HomeShelf.rows(saved, emptyList(), labels, lists = listOf(list), mark = marks::get)
        assertEquals("Episode 2", row(done).single().subtitle)
        assertEquals("Planet Stories", row(done).single().title)
        assertEquals(HomeShelf.stillName(list.items[1]), row(done).single().still)
        assertEquals("3", row(emptyMap()).single().subtitle) // not started: how many there are
        assertEquals(list, HomeShelf.find(emptyList(), emptyList(), row(done).single().id, listOf(list))?.list)
        // Half-way through episode 2: that is one row, not two.
        assertEquals(listOf(HomeShelf.Kind.RESUME), row(done, listOf(saved("e2", 9))).map { it.kind })
        assertTrue(HomeShelf.rows(emptyList(), emptyList(), labels, lists = listOf(Playlist("p2", "Empty", emptyList()))).isEmpty())
    }
}
