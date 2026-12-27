package com.zerobuffer.cast.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LinkAgeTest {
    private val now = 1_800_000_000_000L

    @Test fun readsTheEndFromTheLink() {
        assertEquals(1_800_000_500_000, LinkAge.endsAt("https://a.b/v.m3u8?token=x&expires=1800000500"))
        assertEquals(1_800_000_500_000, LinkAge.endsAt("https://a.b/exp=1800000500~acl=/v.mp4"))
        assertEquals(1_800_000_500_123, LinkAge.endsAt("https://a.b/v.mp4?e=1800000500123"))
        assertNull(LinkAge.endsAt("https://a.b/time=1800000500/v.mp4"))
        assertNull(LinkAge.endsAt("https://a.b/v.mp4?size=1800000500"))
    }

    @Test fun theStatedEndCounts() {
        assertFalse(LinkAge.isOld("https://a.b/v?exp=1800000500", 0, now))
        assertTrue(LinkAge.isOld("https://a.b/v?exp=1799999000", now, now))
    }

    @Test fun otherwiseItsAge() {
        assertFalse(LinkAge.isOld("https://a.b/v.mp4", now - 3_600_000, now))
        assertTrue(LinkAge.isOld("https://a.b/v.mp4", now - 9 * 3_600_000, now))
    }
}
