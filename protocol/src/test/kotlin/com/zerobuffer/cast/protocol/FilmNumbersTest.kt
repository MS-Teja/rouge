package com.zerobuffer.cast.protocol

import com.zerobuffer.cast.protocol.FilmNumbers.Number
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FilmNumbersTest {
    @Test fun readsPublicNumbers() {
        assertEquals(Number("P4983", "1399"), FilmNumbers.of("https://moviebox.example/watch/tv/1399/5/13"))
        assertEquals(Number("P4983", "1399"), FilmNumbers.of("https://moviebox.example/#/series/1399"))
        assertEquals(Number("P4947", "45745"), FilmNumbers.of("https://moviebox.example/watch/movie/45745?x=1"))
        assertEquals(Number("P345", "tt1727587"), FilmNumbers.of("https://moviebox.example/title/tt1727587/"))
        assertEquals(Number("P345", "tt1727587"), FilmNumbers.of("https://moviebox.example/embed?imdb=tt1727587"))
    }

    @Test fun leavesOtherAddressesAlone() {
        assertNull(FilmNumbers.of("https://moviebox.example/watch/planet-stories-odmau/ep-12"))
        assertNull(FilmNumbers.of("https://moviebox.example/movie/the-long-road-118340"))
        assertNull(FilmNumbers.of("https://moviebox.example/tv"))
        assertNull(FilmNumbers.of("https://moviebox.example/video/118340"))
        assertNull(FilmNumbers.of("local:content://media/1"))
        assertNull(FilmNumbers.of(null))
    }
}
