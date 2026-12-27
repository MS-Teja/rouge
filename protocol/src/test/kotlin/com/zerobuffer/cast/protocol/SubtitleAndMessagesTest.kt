package com.zerobuffer.cast.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SubtitleAndMessagesTest {
    @Test fun convertsSrtToVtt() {
        val srt = "﻿1\r\n00:01:20,500 --> 00:01:22,04\r\nHello, world\r\n\r\n2\r\n0:01:23,000 --> 00:01:24,000\r\nBye\r\n"
        val vtt = SubtitleConverter.toVtt(srt)
        assertEquals(
            "WEBVTT\n\n1\n00:01:20.500 --> 00:01:22.040\nHello, world\n\n2\n00:01:23.000 --> 00:01:24.000\nBye\n\n",
            vtt,
        )
    }

    @Test fun commaInsideTextIsKept() {
        val vtt = SubtitleConverter.srtToVtt("1\n00:00:01,000 --> 00:00:02,000\nAt 00:00:05,000 we go\n")
        assertTrue(vtt.contains("At 00:00:05,000 we go"))
    }

    @Test fun vttPassesThrough() {
        val vtt = "WEBVTT\n\n00:00.000 --> 00:01.000\nHi\n"
        assertEquals(vtt, SubtitleConverter.toVtt(vtt))
    }

    @Test fun messagesRoundTrip() {
        val req = PlayRequest(
            title = "Movie",
            url = "https://cdn.example.com/master.m3u8",
            mimeType = MediaTypes.HLS,
            headers = mapOf("Referer" to "https://site.example/"),
            subtitle = SubtitleTrack("http://192.168.1.5:8766/sub/1.vtt", MediaTypes.VTT),
        )
        val json = Protocol.json.encodeToString(PlayRequest.serializer(), req)
        assertEquals(req, Protocol.json.decodeFromString(PlayRequest.serializer(), json))

        val ctl = Protocol.json.decodeFromString(ControlRequest.serializer(), """{"action":"seekBy","value":-10000}""")
        assertEquals(ControlRequest(ControlAction.SEEK_BY, -10_000), ctl)

        val status = Protocol.json.decodeFromString(PlayerStatus.serializer(), """{"state":"playing","positionMs":5,"future":1}""")
        assertEquals(PlaybackState.PLAYING, status.state)
    }

    @Test fun mediaTypeGuesses() {
        assertEquals(MediaTypes.HLS, MediaTypes.guessVideoMime("https://a/b.m3u8?x"))
        assertEquals(MediaTypes.MKV, MediaTypes.guessVideoMime("file.MKV"))
        assertEquals(MediaTypes.DASH, MediaTypes.guessVideoMime("https://a/x", "application/dash+xml; charset=utf-8"))
        assertEquals(MediaTypes.SRT, MediaTypes.guessSubtitleMime("https://a/en.srt"))
        assertTrue(MediaTypes.isSegment("https://a/v/seg-12.ts"))
        assertTrue(MediaTypes.isSegment("https://a/v/init.mp4"))
        assertTrue(MediaTypes.isSegment("https://a/v/chunk_33.m4s?x=1"))
        assertFalse(MediaTypes.isSegment("https://a/v/initial_d_ep1.mp4"))
        assertFalse(MediaTypes.isSegment("https://a/v/movie.mp4"))
    }
}

class SubtitleShiftTest {
    private val vtt = "WEBVTT\n\n1\n00:00:01.000 --> 00:00:02.500 align:center\nHello\n\n00:59.900 --> 01:00.100\nShort form\n"

    @Test fun shiftsLater() {
        val out = SubtitleConverter.shift(vtt, 1_500)
        kotlin.test.assertTrue(out.contains("00:00:02.500 --> 00:00:04.000 align:center"))
        kotlin.test.assertTrue(out.contains("00:01:01.400 --> 00:01:01.600"))
        kotlin.test.assertTrue(out.contains("Hello"))
    }

    @Test fun shiftsEarlierAndClamps() {
        val out = SubtitleConverter.shift(vtt, -1_200)
        kotlin.test.assertTrue(out.contains("00:00:00.000 --> 00:00:01.300"))
    }

    @Test fun zeroIsIdentity() = kotlin.test.assertEquals(vtt, SubtitleConverter.shift(vtt, 0))

    @Test fun newStatusFieldsDecodeWithDefaults() {
        val s = Protocol.json.decodeFromString(PlayerStatus.serializer(), """{"state":"playing","isLive":true,"tracks":[{"id":3,"type":"audio","label":"English","selected":true}]}""")
        kotlin.test.assertTrue(s.isLive)
        kotlin.test.assertEquals(TrackType.AUDIO, s.tracks.single().type)
        kotlin.test.assertEquals(1f, s.speed)
    }
}
