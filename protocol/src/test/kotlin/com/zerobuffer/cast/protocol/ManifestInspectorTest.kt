package com.zerobuffer.cast.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ManifestInspectorTest {
    @Test fun parsesMasterVariants() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360,CODECS="avc1.4d401e,mp4a.40.2"
            360/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=5000000,AVERAGE-BANDWIDTH=4500000,RESOLUTION=1920x1080,FRAME-RATE=23.976
            https://cdn.example/1080.m3u8
        """.trimIndent()
        val info = ManifestInspector.parseHls(master, "https://cdn.example/show/master.m3u8")
        assertTrue(info.isMaster)
        assertEquals(listOf(1080, 360), info.variants.map { it.height })
        assertEquals("https://cdn.example/show/360/index.m3u8", info.variants[1].url)
        assertEquals("avc1.4d401e,mp4a.40.2", info.variants[1].codecs)
        assertEquals(4_500_000, info.variants[0].bandwidth)
        assertEquals(1080, info.maxHeight)
        assertNull(info.isLive)
    }

    @Test fun vodMediaPlaylistHasDuration() {
        val media = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6.0,\na.ts\n#EXTINF:4.5,\nb.ts\n#EXT-X-ENDLIST\n"
        val info = ManifestInspector.parseHls(media, "https://x/y.m3u8")
        assertEquals(false, info.isLive)
        assertEquals(10.5, info.durationSec)
    }

    @Test fun liveMediaPlaylist() {
        val media = "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:123\n#EXTINF:6.0,\na.ts\n#EXTINF:6.0,\nb.ts\n"
        val info = ManifestInspector.parseHls(media, "https://x/y.m3u8")
        assertEquals(true, info.isLive)
        assertNull(info.durationSec)
    }

    @Test fun dashManifests() {
        val vod = """<MPD type="static" mediaPresentationDuration="PT1H52M3.5S"><Representation height="720"/><Representation height="1080"/></MPD>"""
        val v = ManifestInspector.parseDash(vod)
        assertEquals(false, v.isLive)
        assertEquals(6723.5, v.durationSec)
        assertEquals(1080, v.maxHeight)
        assertEquals(true, ManifestInspector.parseDash("""<MPD xmlns="x" type="dynamic">""").isLive)
    }

    @Test fun shortClipsSortLast() {
        val c = StreamCollector()
        c.offerVideo("https://ads.example/preroll.m3u8", null, emptyMap(), "P", "u")
        c.offerVideo("https://cdn.example/movie.m3u8", null, emptyMap(), "P", "u")
        c.enrich("https://ads.example/preroll.m3u8", ManifestInfo(isLive = false, durationSec = 15.0))
        c.enrich("https://cdn.example/movie.m3u8", ManifestInfo(isLive = false, durationSec = 6000.0))
        assertEquals("https://cdn.example/movie.m3u8", c.videos.first().url)
        assertTrue(c.videos.last().looksLikeAd)
        assertFalse(c.videos.first().looksLikeAd)
    }
}
