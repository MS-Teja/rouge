package com.zerobuffer.cast.protocol

import java.math.BigInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LibraryTest {
    @Test fun resumeRules() {
        assertNull(ResumePolicy.resumeFrom(30_000, 6_000_000, false), "too early")
        assertEquals(1_197_000, ResumePolicy.resumeFrom(1_200_000, 6_000_000, false))
        assertNull(ResumePolicy.resumeFrom(5_800_000, 6_000_000, false), "basically finished")
        assertNull(ResumePolicy.resumeFrom(1_200_000, 0, true), "live")
        assertEquals(597_000, ResumePolicy.resumeFrom(600_000, 0, false), "unknown duration still resumes")
    }

    @Test fun naturalSortForEpisodes() {
        val names = listOf("Show S01E10.mkv", "Show S01E2.mkv", "Show S01E01.mkv", "show s01e03.mkv", "Extras.mkv")
        assertEquals(
            listOf("Extras.mkv", "Show S01E01.mkv", "Show S01E2.mkv", "show s01e03.mkv", "Show S01E10.mkv"),
            names.sortedWith(NaturalOrder),
        )
        assertTrue(NaturalOrder.compare("Episode 9", "Episode 10") < 0)
    }

    @Test fun openSubtitlesHashMatchesReference() {
        val size = 200_000L
        val head = ByteArray(OpenSubtitlesHash.CHUNK) { (it * 31 + 7).toByte() }
        val tail = ByteArray(OpenSubtitlesHash.CHUNK) { (it * 17 + 3).toByte() }
        // Independent reference implementation with BigInteger arithmetic.
        val mod = BigInteger.ONE.shiftLeft(64)
        var ref = BigInteger.valueOf(size)
        for (chunk in listOf(head, tail)) {
            for (i in chunk.indices step 8) {
                val le = chunk.copyOfRange(i, i + 8).reversedArray()
                ref = ref.add(BigInteger(1, le))
            }
        }
        val expected = ref.mod(mod).toString(16).padStart(16, '0')
        assertEquals(expected, OpenSubtitlesHash.compute(size, head, tail))
    }

    @Test fun cleansTitles() {
        assertEquals("Movie Name 2019", TitleCleaner.clean("Movie.Name.2019.1080p.WEB-DL.x264-GRP.mkv"))
        assertEquals("Big Buck Bunny", TitleCleaner.clean("Watch Big Buck Bunny online free - SomeSite"))
        assertEquals("Show Name S02E05", TitleCleaner.clean("Show.Name.S02E05.720p.HDTV.x264.mp4"))
        assertEquals(2 to 5, TitleCleaner.episodeOf("Show.Name.S02E05.720p"))
        assertEquals(1 to 12, TitleCleaner.episodeOf("Show 1x12"))
    }

    @Test fun retitlesStreamsWhenPageTitleImproves() {
        val c = StreamCollector()
        c.offerVideo("https://cdn/x.m3u8", null, emptyMap(), "Loading…", "https://site/watch")
        assertTrue(c.retitle("https://site/watch", "Big Buck Bunny (2008)"))
        assertEquals("Big Buck Bunny (2008)", c.videos.single().pageTitle)
    }
}
