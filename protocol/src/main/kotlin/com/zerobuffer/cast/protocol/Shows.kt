package com.zerobuffer.cast.protocol

/**
 * Which series a web page belongs to and which episode it is, read from the address alone. Sites write that in only
 * a handful of ways, so this needs to know nothing about any one of them.
 */
object Shows {
    /** [show] is the same for every episode of a series on one site. Many addresses leave the season out. */
    data class Episode(val show: String, val season: Int?, val episode: Int) {
        /** How titles are written everywhere in Rouge: "S05E13", or "Episode 12". */
        val tag: String get() = if (season != null) "S%02dE%02d".format(season, episode) else "Episode $episode"
    }

    private val seasonPart = Regex("""^(?:season|s)[-_ ]?(\d{1,2})$""", RegexOption.IGNORE_CASE)
    private val episodePart = Regex("""^(?:episode|ep|e)[-_ ]?(\d{1,4})$""", RegexOption.IGNORE_CASE)
    private val both = Regex("""^(.*?)[-_. ]*\b(?:s(\d{1,2})[-_. ]?e(\d{1,3})|(\d{1,2})x(\d{2,3}))\b.*$""", RegexOption.IGNORE_CASE)
    private val spelledOut = Regex("""^(.+?)[-_. ]+(?:season[-_. ]?(\d{1,2})[-_. ]+)?(?:episode|ep)[-_. ]?(\d{1,4})(?:[-_. ].*)?$""", RegexOption.IGNORE_CASE)
    private val seriesKinds = setOf("tv", "series", "show", "shows")
    private val seasonNames = setOf("season", "s")
    private val episodeNames = setOf("episode", "ep", "e")
    private val titleTag = Regex("""\s*(?:[-–—:|]\s*)?\b(?:S(\d{1,2})\s?E(\d{1,4})|Episode\s(\d{1,4}))$""", RegexOption.IGNORE_CASE)

    fun of(url: String?): Episode? {
        if (url == null || !url.startsWith("http")) return null
        val parts = PageNames.segments(url)
        val site = PageNames.host(url).removePrefix("www.")
        fun show(vararg path: List<String>) = (listOf(site) + path.toList().flatten()).joinToString("/").lowercase()

        // "/planet-stories/season-1/episode-3" and "/watch/planet-stories/ep-3"
        val at = parts.indexOfLast { episodePart.matches(it) }
        if (at > 0) {
            val before = parts.take(at)
            val season = before.firstNotNullOfOrNull { seasonPart.find(it)?.groupValues?.get(1)?.toIntOrNull() }
            return Episode(show(before.filterNot(seasonPart::matches)), season, episodePart.find(parts[at])!!.groupValues[1].toInt())
        }

        // "/planet-stories-s01e03" and "/planet-stories-season-1-episode-3"
        parts.lastOrNull()?.let { last ->
            both.find(last)?.let { m ->
                val (name, s, e, s2, e2) = m.destructured
                return Episode(show(parts.dropLast(1), listOfNotNull(name.trim('-', '_', '.', ' ').takeIf(String::isNotEmpty))), (s + s2).toInt(), (e + e2).toInt())
            }
            spelledOut.find(last)?.let { m ->
                val (name, s, e) = m.destructured
                return Episode(show(parts.dropLast(1), listOf(name)), s.toIntOrNull(), e.toInt())
            }
        }

        // "?id=1399&season=1&episode=3"
        val query = url.substringBefore('#').substringAfter('?', "").split('&').filter { '=' in it }.map { it.substringBefore('=').lowercase() to it.substringAfter('=') }
        fun number(names: Set<String>) = query.firstOrNull { it.first in names }?.second?.takeIf { it.length <= 3 }?.toIntOrNull()
        number(episodeNames)?.let { e ->
            val rest = query.filter { it.first in setOf("id", "v", "show", "series", "tmdb", "imdb", "slug", "name") }.map { it.first + "=" + it.second }.sorted()
            return Episode(show(parts, rest), number(seasonNames), e)
        }

        // "/tv/1399/1/3"
        val kind = parts.indexOfFirst { it.lowercase() in seriesKinds }
        val tail = parts.takeLast(2).mapNotNull { it.takeIf { n -> n.length <= 3 }?.toIntOrNull() }
        return if (kind >= 0 && parts.size - kind >= 4 && tail.size == 2) Episode(show(parts.dropLast(2)), tail[0], tail[1]) else null
    }

    /** The series, or for anything else the page itself: what a name given by hand belongs to. */
    fun keyOf(url: String): String = of(url)?.show ?: (if ("#/" in url || "#!/" in url) url else url.substringBefore('#')).trimEnd('/')

    /** [name] with the episode behind it, unless it already says which one it is. */
    fun titled(name: String, url: String?): String {
        val episode = of(url) ?: return name
        return if (saysEpisode(name)) name else "$name ${episode.tag}".trim()
    }

    fun saysEpisode(title: String): Boolean =
        TitleCleaner.episodeOf(title) != null || Regex("""\b(?:episode|ep)\.?\s*\d""", RegexOption.IGNORE_CASE).containsMatchIn(title)

    /** "Planet Stories S01E03" is "Planet Stories" with "S1 E3" in the line below. The second is null for anything else. */
    fun split(title: String): Pair<String, String?> {
        val m = titleTag.find(title)?.takeIf { it.range.first > 0 } ?: return title to null
        val (s, e, only) = m.destructured
        return title.substring(0, m.range.first) to if (only.isNotEmpty()) "Episode ${only.toInt()}" else "S${s.toInt()} E${e.toInt()}"
    }

    /**
     * The one video of every series to carry on with, from a list with the newest first: the episode stopped half-way
     * last. One that was only glanced at counts just when the episode before it was finished.
     */
    fun <T> front(newestFirst: List<T>, showOf: (T) -> String, half: (T) -> Boolean, done: (T) -> Boolean): List<T> =
        newestFirst.groupBy(showOf).values.mapNotNull { episodes ->
            val last = episodes.firstOrNull { half(it) || done(it) }
            when {
                last == null -> null
                half(last) -> last
                else -> episodes.first().takeIf { it != last }
            }
        }

    /**
     * What to offer under "Continue": of every series only the episode watched last. The one before it, stopped during
     * the credits, is no unfinished business. [marks] are all videos ever watched, finished ones too.
     */
    fun current(saved: List<SavedVideo>, marks: Collection<WatchMark>): List<SavedVideo> {
        fun showOf(key: String?) = key?.removePrefix("web:")?.let(::of)?.show
        val latest = HashMap<String, Long>()
        for (m in marks) if (m.finished || m.positionMs >= ResumePolicy.MIN_POSITION_MS) showOf(m.key)?.let { latest[it] = maxOf(latest[it] ?: 0L, m.updatedAt) }
        for (v in saved) showOf(v.request.key)?.let { latest[it] = maxOf(latest[it] ?: 0L, v.updatedAt) }
        return saved.filter { v -> showOf(v.request.key)?.let { v.updatedAt >= (latest[it] ?: 0L) } ?: true }
    }
}
