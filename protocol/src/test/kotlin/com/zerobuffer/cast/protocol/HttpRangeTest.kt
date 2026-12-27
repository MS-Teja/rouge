package com.zerobuffer.cast.protocol

import kotlin.test.Test
import kotlin.test.assertEquals

class HttpRangeTest {
    private val len = 1000L

    @Test fun noHeaderIsFull() = assertEquals(ByteRange.Full, parseRange(null, len))
    @Test fun otherUnitIsFull() = assertEquals(ByteRange.Full, parseRange("items=0-5", len))
    @Test fun closedRange() = assertEquals(ByteRange.Partial(0, 99), parseRange("bytes=0-99", len))
    @Test fun openEnded() = assertEquals(ByteRange.Partial(500, 999), parseRange("bytes=500-", len))
    @Test fun suffix() = assertEquals(ByteRange.Partial(900, 999), parseRange("bytes=-100", len))
    @Test fun suffixLargerThanFile() = assertEquals(ByteRange.Partial(0, 999), parseRange("bytes=-5000", len))
    @Test fun endClampedToLength() = assertEquals(ByteRange.Partial(10, 999), parseRange("bytes=10-5000", len))
    @Test fun startPastEofIs416() = assertEquals(ByteRange.Unsatisfiable, parseRange("bytes=1000-", len))
    @Test fun zeroSuffixIs416() = assertEquals(ByteRange.Unsatisfiable, parseRange("bytes=-0", len))
    @Test fun reversedIsFull() = assertEquals(ByteRange.Full, parseRange("bytes=50-10", len))
    @Test fun garbageIsFull() = assertEquals(ByteRange.Full, parseRange("bytes=abc-def", len))
    @Test fun multiRangeUsesFirst() = assertEquals(ByteRange.Partial(0, 9), parseRange("bytes=0-9, 20-29", len))
    @Test fun whitespaceTolerated() = assertEquals(ByteRange.Partial(5, 9), parseRange("  bytes= 5-9 ", len))

    @Test fun lengthAndContentRange() {
        val r = parseRange("bytes=0-99", len) as ByteRange.Partial
        assertEquals(100, r.length)
        assertEquals("bytes 0-99/1000", r.contentRange(len))
    }
}
