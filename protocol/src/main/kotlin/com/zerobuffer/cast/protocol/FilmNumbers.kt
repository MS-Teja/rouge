package com.zerobuffer.cast.protocol

/**
 * Many sites put a public film database's number in the address and never say the name anywhere a program can read it.
 * Wikidata, the open database behind Wikipedia, knows which film or series such a number stands for.
 */
object FilmNumbers {
    /** [property] is Wikidata's name for the kind of number: P345 IMDb, P4947 a TMDB film, P4983 a TMDB series. */
    data class Number(val property: String, val value: String)

    private val imdb = Regex("""\btt\d{7,8}\b""")
    private val films = setOf("movie", "movies", "film", "films")
    private val series = setOf("tv", "series", "show", "shows")

    fun of(url: String?): Number? {
        if (url == null || !url.startsWith("http")) return null
        imdb.find(url.substringAfter("://").substringAfter('/', ""))?.let { return Number("P345", it.value) }
        val parts = PageNames.segments(url)
        for (i in 0 until parts.lastIndex) {
            val kind = parts[i].lowercase()
            val number = parts[i + 1].takeIf { it.length in 1..8 && it.all { c -> c in '0'..'9' } } ?: continue
            if (kind in films) return Number("P4947", number)
            if (kind in series) return Number("P4983", number)
        }
        return null
    }
}
