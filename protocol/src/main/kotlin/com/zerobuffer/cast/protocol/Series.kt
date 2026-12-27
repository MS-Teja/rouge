package com.zerobuffer.cast.protocol

import kotlinx.serialization.Serializable

/**
 * A saved set of videos in order, e.g. the episodes of a series. The phone owns it; the TV gets a copy it can play
 * by itself (protocol 4).
 */
@Serializable
data class Playlist(
    val id: String,
    val name: String,
    val items: List<PlayRequest>,
    val updatedAt: Long = 0L,
)

/** How far a video was watched, finished ones included. Both sides keep these and exchange them (protocol 4). */
@Serializable
data class WatchMark(
    val key: String,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val updatedAt: Long = 0L,
) {
    val finished: Boolean get() = ResumePolicy.isFinished(positionMs, durationMs)
}

/**
 * What the watch history was cleared of: everything up to [before], and single videos in [keys]. Both sides keep
 * positions, so without this the other one's copy would bring them back.
 */
@Serializable
data class Forgotten(val before: Long = 0L, val keys: Map<String, Long> = emptyMap()) {
    /** When something was last cleared. */
    val at: Long get() = maxOf(before, keys.values.maxOrNull() ?: 0L)

    fun covers(key: String?, updatedAt: Long): Boolean = maxOf(before, keys[key] ?: 0L).let { it > 0 && updatedAt <= it }

    operator fun plus(key: String): Forgotten = plus(key, System.currentTimeMillis())

    fun plus(key: String, now: Long): Forgotten =
        copy(keys = (keys + (key to now)).entries.sortedByDescending { it.value }.take(Series.MAX_MARKS).associate { it.key to it.value })
}

/** Where to carry on in a list of episodes. Pure functions, so both apps give the same answer. */
object Series {
    const val MAX_MARKS = 400

    /**
     * Index of the episode to play: the one watched last, or the one after it when that is finished. A list that was
     * watched to its end, and one that was never started, begin at the first.
     */
    fun nextIndex(keys: List<String?>, mark: (String) -> WatchMark?): Int {
        val last = keys.indices.mapNotNull { i -> keys[i]?.let(mark)?.let { i to it } }.maxByOrNull { it.second.updatedAt } ?: return 0
        return if (!last.second.finished) last.first else (last.first + 1).takeIf { it < keys.size } ?: 0
    }

    fun watchedCount(keys: List<String?>, mark: (String) -> WatchMark?): Int = keys.count { key -> key?.let(mark)?.finished == true }

    /** True once anything in the list was started, so a button can say "Resume" instead of "Play". */
    fun started(keys: List<String?>, mark: (String) -> WatchMark?): Boolean =
        keys.any { key -> key?.let(mark)?.let { it.positionMs >= ResumePolicy.MIN_POSITION_MS } == true }

    /** The queue after starting [index] of a playlist: its other episodes, then whatever was queued by hand. */
    fun <T> queueAfter(episodes: List<T>, index: Int, queue: List<T>, isFromPlaylist: (T) -> Boolean): List<T> =
        episodes.drop(index + 1) + queue.filterNot(isFromPlaylist)

    /** Moves the entry at [from] so that it ends up at [to]. */
    fun <T> moved(list: List<T>, from: Int, to: Int): List<T> {
        if (from !in list.indices || from == to) return list
        return list.toMutableList().apply { add(to.coerceIn(0, list.lastIndex), removeAt(from)) }
    }

    /** [marks] without the cleared ones. Playlists need theirs to know the next episode, so [keep] stays. */
    fun forget(marks: Map<String, WatchMark>, forgotten: Forgotten, keep: Set<String>): Map<String, WatchMark> =
        marks.filterValues { it.key in keep || !forgotten.covers(it.key, it.updatedAt) }

    /** Adds or replaces one mark; the oldest fall out. */
    fun record(marks: Map<String, WatchMark>, mark: WatchMark): Map<String, WatchMark> {
        val old = marks[mark.key]
        if (old != null && old.updatedAt > mark.updatedAt) return marks
        val all = marks + (mark.key to mark)
        if (all.size <= MAX_MARKS) return all
        return all.values.sortedByDescending { it.updatedAt }.take(MAX_MARKS).associateBy { it.key }
    }

    /** A name for a new playlist from the titles in it: "Planet Stories S01E03" and "Planet Stories S01E04" give "Planet Stories". */
    fun suggestName(titles: List<String>): String {
        val clean = titles.map { TitleCleaner.clean(it) }.filter { it.isNotBlank() }
        if (clean.isEmpty()) return ""
        val words = clean.map { it.split(' ') }
        val common = words.first().indices.takeWhile { i -> words.all { it.getOrNull(i).equals(words.first()[i], ignoreCase = true) } }
        val name = words.first().take(common.size).joinToString(" ")
        return name.replace(episodeTail, "").trim(' ', '-', '–', ':', '#').ifBlank { if (titles.size == 1) clean.first() else "" }
    }

    /**
     * What to call the videos of a playlist inside it, where its name is already on screen: "Planet Stories S01E03"
     * becomes "Episode 3", or "S1 E3" when the list has several seasons. Titles that share nothing stay whole.
     */
    fun episodeNames(titles: List<String>): List<String> {
        val whole = titles.map { HomeShelf.displayTitle(it, "Video") }
        val numbers = titles.map { numbered.find(it) }
        val seasons = numbers.mapNotNull { it?.groupValues?.get(1)?.toIntOrNull() }.distinct().size
        val words = whole.map { it.split(' ') }
        val shared = if (whole.size < 2) 0 else words.first().indices.takeWhile { i ->
            words.first()[i].lowercase() !in counters && words.all { it.getOrNull(i).equals(words.first()[i], ignoreCase = true) }
        }.size
        val rest = words.map { it.drop(shared).joinToString(" ").trim(' ', '-', '–', ':', '|') }
        val told = rest.all { text -> text.any(Char::isLetter) } && rest.distinct().size == rest.size
        return whole.indices.map { i ->
            val number = numbers[i]
            if (number != null) {
                val (season, episode) = number.destructured
                if (seasons > 1) "S${season.toInt()} E${episode.toInt()}" else "Episode ${episode.toInt()}"
            } else if (told) rest[i].replaceFirstChar(Char::uppercase) else whole[i]
        }
    }

    /** "Part" belongs to "Part one", also when every title has it. */
    private val counters = setOf("part", "episode", "ep", "chapter", "season", "volume", "vol")
    private val numbered = Regex("""\bS(\d{1,2})[ ._-]?E(\d{1,3})(?!\d)""", RegexOption.IGNORE_CASE)
    private val episodeTail = Regex("""\s*(\bS\d{1,2}([ ._-]?E\d{0,3})?|\b(season|episode|ep|part|chapter)\b.*)$""", RegexOption.IGNORE_CASE)
}
