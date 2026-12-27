package com.zerobuffer.cast.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HlsRewriterTest {
    private val proxy: (String) -> String = { "P[$it]" }

    @Test fun rewritesMasterVariantsAndMediaUris() {
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="en",URI="audio/en.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360
            360p/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2400000
            https://cdn2.example.com/720p.m3u8?token=abc
        """.trimIndent()
        val out = HlsRewriter.rewrite(master, "https://cdn.example.com/show/master.m3u8?sig=1", proxy)
        assertEquals(
            """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="en",URI="P[https://cdn.example.com/show/audio/en.m3u8]"
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360
            P[https://cdn.example.com/show/360p/index.m3u8]
            #EXT-X-STREAM-INF:BANDWIDTH=2400000
            P[https://cdn2.example.com/720p.m3u8?token=abc]
            """.trimIndent(),
            out,
        )
    }

    @Test fun rewritesSegmentsKeysAndMap() {
        val media = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXT-X-KEY:METHOD=AES-128,URI="/keys/k1.bin",IV=0x1
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:6.0,
            seg-1.m4s
            #EXTINF:6.0,
            ../other/seg-2.m4s

            #EXT-X-ENDLIST
        """.trimIndent()
        val out = HlsRewriter.rewrite(media, "https://h.example.com/a/b/index.m3u8", proxy)
        val lines = out.lines()
        assertEquals("#EXT-X-KEY:METHOD=AES-128,URI=\"P[https://h.example.com/keys/k1.bin]\",IV=0x1", lines[2])
        assertEquals("#EXT-X-MAP:URI=\"P[https://h.example.com/a/b/init.mp4]\"", lines[3])
        assertEquals("P[https://h.example.com/a/b/seg-1.m4s]", lines[5])
        assertEquals("P[https://h.example.com/a/other/seg-2.m4s]", lines[7])
        assertEquals("", lines[8])
        assertEquals("#EXT-X-ENDLIST", lines[9])
    }

    @Test fun leavesDataAndSkdUrisAlone() {
        val p = "#EXT-X-SESSION-KEY:METHOD=SAMPLE-AES,URI=\"skd://key\"\n#EXT-X-KEY:METHOD=AES-128,URI=\"data:text/plain;base64,AA==\""
        assertEquals(p, HlsRewriter.rewrite(p, "https://x.com/a.m3u8", proxy))
    }

    @Test fun detectsPlaylists() {
        assertTrue(HlsRewriter.isPlaylist("https://x.com/a.m3u8?x=1", null))
        assertTrue(HlsRewriter.isPlaylist("https://x.com/playlist", "application/vnd.apple.mpegurl"))
        assertFalse(HlsRewriter.isPlaylist("https://x.com/seg.ts", "video/mp2t"))
    }
}
