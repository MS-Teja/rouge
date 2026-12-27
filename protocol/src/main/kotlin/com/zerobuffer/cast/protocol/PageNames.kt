package com.zerobuffer.cast.protocol

import java.net.URLDecoder

/**
 * What to call a video found on a web page. Many sites give every page the same title, their own name, and put
 * the real one in a heading or only in the address.
 */
object PageNames {
    private val dividers = Regex("""\s+[|\-–—·•:]+\s+|\s*[|]\s*""")
    private val filler = setOf(
        "watch", "stream", "streaming", "download", "borrow", "free", "online", "hd", "full", "latest", "new", "best", "unlimited", "movie", "movies",
        "film", "films", "tv", "show", "shows", "series", "episode", "episodes", "video", "videos", "anime", "and", "or", "in", "the", "for", "on", "your", "all",
        "of", "to", "a", "at", "with", "no", "ads", "home", "homepage", "official", "site", "website", "player", "play", "embed", "loading", "untitled", "now", "title",
        "sub", "dub", "subbed", "dubbed", "subtitles", "subtitled",
    )
    private val kinds = setOf("movie", "movies", "film", "films", "watch", "tv", "show", "shows", "series", "video", "videos", "title", "play", "anime", "details", "stream", "episode")
    /** What sites add to their own name in the address: "moviebox" lives at movieboxtv.example. */
    private val siteTails = setOf("tv", "hd", "to", "app", "web", "online", "free", "plus", "site", "official", "stream", "movies", "films", "video", "anime")
    /** "... Watch Online Free", "... Online with SUB/DUB": from here on it's a slogan, and so is a "Watch" or "Anime" in front. */
    private val slogan = Regex("""\s+(?:watch\s+)?online(?:\s+(?:for\s+)?free)?(?:\s+(?:with|in)\s+[\p{L}/&+ ]{2,24})?$""", RegexOption.IGNORE_CASE)
    private val sloganStart = Regex("""^(?:(?:watch|stream|free)\s+)?(?:anime\s+)?""", RegexOption.IGNORE_CASE)
    private val season = Regex("""^(?:season|s)[-_ ]?(\d{1,2})$""", RegexOption.IGNORE_CASE)
    private val episode = Regex("""^(?:episode|ep|e)[-_ ]?(\d{1,3})$""", RegexOption.IGNORE_CASE)

    /** The first of [candidates] that says more than which site this is, or a name read from [url]. */
    fun best(candidates: List<String?>, url: String, siteName: String? = null): String {
        val given = candidates.filterNotNull().map { it.replace(Regex("""\s+"""), " ").trim() }.filter(String::isNotEmpty)
        val owned = given.mapNotNull { own(it, url, siteName) }.map(::withoutSlogan)
        val numbered = Shows.of(url) != null
        val name = owned.firstOrNull()?.let { long -> owned.filter { saysTheSame(it, long) || isInside(it, long, numbered) }.minByOrNull(String::length) ?: long }
            ?: slug(url) ?: given.firstOrNull().orEmpty()
        return Shows.titled(name, url)
    }

    /** The heading "The Long Road" next to the title "The Long Road - in glorious colour". */
    private fun saysTheSame(short: String, long: String): Boolean =
        short.length > 2 && long.startsWith(short, ignoreCase = true) && Regex("""^\s+[|\-–—·]\s+(?!(part|season|episode|chapter|vol|s\d|e\d|\d))""", RegexOption.IGNORE_CASE).containsMatchIn(long.drop(short.length))

    private fun withoutSlogan(title: String): String {
        val cut = slogan.find(title) ?: return title
        return title.substring(0, cut.range.first).replace(sloganStart, "").trim().ifEmpty { title }
    }

    /**
     * The heading "Planet Stories" next to the title "Anime Planet Stories Episode 12 Free": nothing but filler around it.
     * The episode may only go when the address says it too ([numbered]).
     */
    private fun isInside(short: String, long: String, numbered: Boolean): Boolean {
        if (short.length < 3 || short.length >= long.length) return false
        val at = Regex("""(?<![\p{L}\p{N}])""" + Regex.escape(short) + """(?![\p{L}\p{N}])""", RegexOption.IGNORE_CASE).find(long) ?: return false
        var rest = long.removeRange(at.range)
        if (numbered) rest = rest.replace(Regex("""\b(?:episode|ep)\.?\s*\d{1,4}\b""", RegexOption.IGNORE_CASE), " ")
        return isFiller(rest, emptySet()) && !(!numbered && Shows.saysEpisode(long) && !Shows.saysEpisode(short))
    }

    /** True for "Cinema" on cinema.example, and for "Watch free movies online" anywhere. */
    fun isSiteName(title: String, url: String, siteName: String? = null): Boolean = title.isBlank() || own(title, url, siteName) == null

    /** [title] without the parts that name or advertise the site, or null when nothing is left. */
    private fun own(title: String, url: String, siteName: String?): String? {
        if (title.startsWith("http://") || title.startsWith("https://")) return null
        val site = siteNames(url) + listOfNotNull(siteName?.let(::squash)?.takeIf(String::isNotEmpty))
        // "Moviebox S05E13" says which episode, but still not of what.
        val bare = Shows.split(title).first
        if (bare != title && own(bare, url, siteName) == null) return null
        val parts = title.split(dividers).filter(String::isNotBlank)
        // "Moviebox" at movieboxtv.example is the site as well.
        fun isSite(name: String) = name in site || (name.length >= 4 && site.any { it.startsWith(name) && it.drop(name.length) in siteTails })
        val kept = parts.filterNot { isSite(squash(it)) || isFiller(it, site) }
        return when {
            kept.isEmpty() -> null
            kept.size == parts.size -> title
            else -> kept.joinToString(" - ")
        }
    }

    private fun isFiller(text: String, site: Set<String>) =
        text.lowercase().split(Regex("""[^\p{L}\p{N}]+""")).filter(String::isNotEmpty).all { it in filler || it in site }

    private fun squash(text: String) = text.lowercase().filter(Char::isLetterOrDigit)

    private fun siteNames(url: String): Set<String> {
        val labels = host(url).removePrefix("www.").split('.').filter(String::isNotEmpty)
        if (labels.size < 2) return labels.toSet()
        return labels.dropLast(1).filterTo(HashSet()) { it.length > 2 } + labels.joinToString("") + labels.takeLast(2).joinToString("")
    }

    internal fun host(url: String) = url.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').substringBefore(':').lowercase()

    /** The parts of the address, the ones of a "#/film/name" address included. */
    internal fun segments(url: String): List<String> {
        val rest = url.substringAfter("://").substringAfter('/', "")
        val hash = rest.substringAfter('#', "").trimStart('!').takeIf { it.startsWith("/") }.orEmpty()
        return (rest.substringBefore('#').substringBefore('?') + "/" + hash.substringBefore('?')).split('/').filter(String::isNotEmpty)
            .map { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
    }

    private fun slug(url: String): String? {
        val all = segments(url)
        for (i in all.indices.reversed()) {
            val part = all[i].replace(Regex("""\.(html?|php|aspx?)$""", RegexOption.IGNORE_CASE), "")
            if (season.matches(part) || episode.matches(part)) continue
            Shows.of(url)?.let { ep -> if (Shows.saysEpisode(part.replace('-', ' ').replace('_', ' '))) return ep.show.substringAfterLast('/').replace(Regex("""[-_.]+"""), " ").trim().takeIf(String::isNotEmpty)?.replaceFirstChar(Char::uppercase) }
            var words = part.split(Regex("""[-_+. ]+""")).filter(String::isNotEmpty)
            // Numbers the site keeps its pages by, at either end: "the-long-road-118340".
            fun isId(w: String) = (w.length >= 5 && w.all(Char::isDigit)) || (w.length >= 8 && w.any(Char::isDigit) && w.any(Char::isLetter))
            while (words.size > 1 && isId(words.last())) words = words.dropLast(1)
            while (words.size > 1 && isId(words.first())) words = words.drop(1)
            while (words.size > 2 && words.first().lowercase() in setOf("watch", "stream", "download")) words = words.drop(1)
            if (words.none { w -> w.count(Char::isLetter) > 1 && w.lowercase() !in filler } || words.any(::isId)) continue
            val known = all.getOrNull(i - 1)?.lowercase() in kinds || all.getOrNull(i - 2)?.lowercase() in kinds
            if (words.size > 1 || known) return words.joinToString(" ").replaceFirstChar(Char::uppercase)
        }
        return null
    }
}
