package com.zerobuffer.cast.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StreamCollectorTest {
    private fun StreamCollector.video(url: String, ct: String? = null, headers: Map<String, String> = emptyMap(), trusted: Boolean = false) =
        offerVideo(url, ct, headers, "Page", "https://site.example/watch", trusted)

    @Test fun foldsHlsRenditionsIntoMaster() {
        val c = StreamCollector()
        assertTrue(c.video("https://cdn.example/v/master.m3u8?t=1"))
        assertFalse(c.video("https://cdn.example/v/720/index.m3u8?t=1"))
        assertFalse(c.video("https://cdn.example/v/audio/index.m3u8"))
        assertEquals(1, c.videos.size)
        assertEquals("https://cdn.example/v/master.m3u8?t=1", c.videos[0].url)
        assertEquals(2, c.videos[0].variantsHidden)
    }

    @Test fun differentHostsAreSeparateVideos() {
        val c = StreamCollector()
        c.video("https://a.example/x.m3u8")
        c.video("https://b.example/y.m3u8")
        assertEquals(listOf("https://b.example/y.m3u8", "https://a.example/x.m3u8"), c.videos.map { it.url })
    }

    @Test fun ignoresSegmentsAndNonHttp() {
        val c = StreamCollector()
        assertFalse(c.video("https://cdn.example/v/seg-1.ts"))
        assertFalse(c.video("https://cdn.example/v/init.mp4"))
        assertFalse(c.video("blob:https://site.example/123"))
        assertFalse(c.video("https://cdn.example/page.html"))
        assertTrue(c.videos.isEmpty())
    }

    @Test fun repeatedRequestUpdatesHeadersInPlace() {
        val c = StreamCollector()
        assertTrue(c.video("https://cdn.example/movie.mp4?token=1", headers = mapOf("Referer" to "a")))
        assertFalse(c.video("https://cdn.example/movie.mp4?token=2", headers = mapOf("Referer" to "b"), trusted = true))
        assertEquals(1, c.videos.size)
        assertEquals("https://cdn.example/movie.mp4?token=2", c.videos[0].url)
        assertEquals("b", c.videos[0].headers["Referer"])
    }

    @Test fun laterSightingWithFewerHeadersKeepsEarlierOnes() {
        val c = StreamCollector()
        c.video("https://cdn.example/x.m3u8", headers = mapOf("Referer" to "https://player.example/e/1", "Origin" to "https://player.example"))
        c.video("https://cdn.example/x.m3u8", headers = mapOf("User-Agent" to "UA", "Cookie" to "a=1"))
        assertEquals(
            mapOf("Referer" to "https://player.example/e/1", "Origin" to "https://player.example", "User-Agent" to "UA", "Cookie" to "a=1"),
            c.videos.single().headers,
        )
    }

    @Test fun untrustedSightingNeverOverridesTrustedHeaders() {
        val c = StreamCollector()
        c.video("https://cdn.example/x.m3u8", headers = mapOf("Referer" to "https://player.example/"), trusted = true)
        c.video("https://cdn.example/x.m3u8", headers = mapOf("Referer" to "https://top.example/watch", "Cookie" to "a=1"))
        assertEquals(mapOf("Referer" to "https://player.example/", "Cookie" to "a=1"), c.videos.single().headers)
    }

    @Test fun trustedSightingFixesEarlierUntrustedHeaders() {
        val c = StreamCollector()
        c.video("https://cdn.example/x.m3u8", headers = mapOf("Referer" to "https://top.example/watch"))
        c.video("https://cdn.example/x.m3u8", headers = mapOf("Referer" to "https://player.example/"), trusted = true)
        assertEquals("https://player.example/", c.videos.single().headers["Referer"])
    }

    @Test fun usesContentTypeWhenUrlHasNoExtension() {
        val c = StreamCollector()
        assertTrue(c.video("https://cdn.example/play?id=9", ct = "application/vnd.apple.mpegurl"))
        assertEquals(MediaTypes.HLS, c.videos[0].mimeType)
    }

    @Test fun collectsSubtitlesOnce() {
        val c = StreamCollector()
        assertTrue(c.offerSubtitle("https://cdn.example/subs/en.vtt?x=1", null, emptyMap()))
        assertFalse(c.offerSubtitle("https://cdn.example/subs/en.vtt?x=2", null, emptyMap()))
        assertTrue(c.offerSubtitle("https://cdn.example/subs/es.srt", null, emptyMap()))
        assertEquals(listOf(MediaTypes.SRT, MediaTypes.VTT), c.subtitles.map { it.mimeType })
    }

    @Test fun capsListSize() {
        val c = StreamCollector(maxItems = 3)
        (1..5).forEach { c.video("https://h$it.example/v.mp4") }
        assertEquals(3, c.videos.size)
        assertEquals("https://h5.example/v.mp4", c.videos[0].url)
    }
}
