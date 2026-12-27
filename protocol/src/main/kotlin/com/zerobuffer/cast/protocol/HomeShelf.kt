package com.zerobuffer.cast.protocol

import java.security.MessageDigest

/**
 * What the TV offers to the home screen app: what was left half-way, the next episode of every series, the queue.
 * Pure functions, so they can be unit-tested; the wording comes in through [Labels].
 */
object HomeShelf {
    const val MAX_ROWS = 10
    private const val MAX_LISTS = 3
    private const val MAX_TITLE = 160
    private const val DARK = 24
    private const val BLACK_FRACTION = 0.98

    enum class Kind(val wire: String) { RESUME("resume"), LIST("list"), NEXT("next") }

    class Labels(
        val minutesLeft: (Int) -> String,
        val resume: String,
        val upNext: String,
        val untitled: String,
        val videos: (Int) -> String = { "$it" },
    )

    data class Row(
        val id: String,
        val kind: Kind,
        val title: String,
        val subtitle: String,
        /** 0..1000, or -1 when there is nothing to show. */
        val progress: Int,
        /** Name of the still that pictures this row, or null if none may be used. */
        val still: String?,
    )

    /** What a row plays: exactly one of the three is set. */
    data class Target(val saved: SavedVideo? = null, val queued: PlayRequest? = null, val list: Playlist? = null)

    /** A "Continue watching" entry is one per video, whatever link the site handed out this time. */
    fun resumeId(video: SavedVideo): String = hash(video.id)

    /** A queue entry also depends on the link: two videos from one page share a key. */
    fun queuedId(request: PlayRequest): String = "q" + hash(ContinueWatching.idOf(request) + "\n" + request.url.substringBefore('?'))

    fun stillName(request: PlayRequest): String = hash(ContinueWatching.idOf(request))

    fun listId(list: Playlist): String = "l" + hash(list.id)

    fun find(saved: List<SavedVideo>, queue: List<PlayRequest>, id: String, lists: List<Playlist> = emptyList()): Target? =
        saved.firstOrNull { resumeId(it) == id }?.let { Target(saved = it) }
            ?: queue.firstOrNull { queuedId(it) == id }?.let { Target(queued = it) }
            ?: lists.firstOrNull { listId(it) == id }?.let { Target(list = it) }

    fun rows(
        saved: List<SavedVideo>,
        queue: List<PlayRequest>,
        labels: Labels,
        limit: Int = MAX_ROWS,
        lists: List<Playlist> = emptyList(),
        mark: (String) -> WatchMark? = { null },
        marks: Collection<WatchMark> = emptyList(),
    ): List<Row> {
        val resume = Shows.current(saved, marks).sortedByDescending { it.updatedAt }.distinctBy { it.id }.take(limit)
        // A series whose next episode is already up there as "half-way" would be the same thing twice.
        val half = resume.mapTo(HashSet()) { it.id }
        val series = lists.filter { it.items.isNotEmpty() }
            .map { it to Series.nextIndex(it.items.map(PlayRequest::key), mark) }
            .filter { (list, i) -> ContinueWatching.idOf(list.items[i]) !in half }
            .sortedByDescending { (list, _) -> list.items.maxOf { e -> e.key?.let(mark)?.updatedAt ?: 0L } }
            .take((limit - resume.size).coerceAtMost(MAX_LISTS))
        val next = queue.distinctBy(::queuedId).take(limit - resume.size - series.size)
        // One still per video key: don't show it where the same key stands for a different link.
        val links = (resume.map { it.request } + next).groupBy(::stillName) { it.url.substringBefore('?') }

        return resume.map { video ->
            val left = ((video.durationMs - video.positionMs) / 60_000).toInt().coerceAtLeast(1)
            val known = video.durationMs > 0
            Row(
                id = resumeId(video),
                kind = Kind.RESUME,
                title = Shows.split(displayTitle(video.request.title, labels.untitled)).first,
                subtitle = listOfNotNull(Shows.split(video.request.title).second, if (known) labels.minutesLeft(left) else labels.resume).joinToString(" · "),
                progress = if (known) (video.progress * 1000).toInt().coerceIn(0, 1000) else -1,
                still = stillName(video.request),
            )
        } + series.map { (list, i) ->
            val keys = list.items.map { it.key }
            Row(
                id = listId(list),
                kind = Kind.LIST,
                title = list.name,
                subtitle = if (Series.started(keys, mark)) Series.episodeNames(list.items.map { it.title })[i] else labels.videos(list.items.size),
                progress = -1,
                still = stillName(list.items[i]),
            )
        } + next.map { request ->
            val name = stillName(request)
            Row(
                id = queuedId(request),
                kind = Kind.NEXT,
                title = displayTitle(request.title, labels.untitled),
                subtitle = labels.upNext,
                progress = -1,
                still = name.takeIf { links[name].orEmpty().distinct().size == 1 },
            )
        }
    }

    private val fileName = Regex("""\.(mkv|mp4|m4v|avi|mov|webm|ts|m2ts|wmv|flv|mpe?g|3gp|m3u8|mpd)$""", RegexOption.IGNORE_CASE)
    private val sitePhrase = Regex("""^(watch|stream)\s""", RegexOption.IGNORE_CASE)
    private val spaces = Regex("""\s+""")

    /**
     * [TitleCleaner] is made for file names and video-site page titles. An ordinary title is left alone, since
     * the cleaner would cut "Dr. No" or "Show - Part 2" short.
     */
    fun displayTitle(title: String, untitled: String): String {
        val raw = title.replace(spaces, " ").trim()
        val messy = fileName.containsMatchIn(raw) || sitePhrase.containsMatchIn(raw) ||
            (' ' !in raw && (raw.count { it == '.' } > 1 || '_' in raw))
        val cleaned = if (messy) TitleCleaner.clean(raw) else raw
        return listOf(cleaned, raw).firstOrNull { text -> text.any(Char::isLetterOrDigit) }?.take(MAX_TITLE) ?: untitled
    }

    /**
     * Tells whether the home screen needs to reload. The short form covers which rows there are, in what order,
     * and whether they have a picture; [full] adds what moves during playback (time left, progress, a new still).
     * [stillStamp] is the still's modification time, 0 when there is none.
     */
    fun signature(rows: List<Row>, full: Boolean, stillStamp: (String) -> Long): List<String> = rows.map { row ->
        val stamp = row.still?.let(stillStamp) ?: 0L
        val short = "${row.id}|${row.kind}|${row.title}|${stamp != 0L}"
        if (full) "$short|${row.subtitle}|${row.progress}|$stamp" else short
    }

    /** DRM and overlay video reads back as black; such a frame is no picture of anything. ARGB pixels. */
    fun isMostlyBlack(pixels: IntArray): Boolean {
        val dark = pixels.count { (it shr 16 and 0xFF) <= DARK && (it shr 8 and 0xFF) <= DARK && (it and 0xFF) <= DARK }
        return dark >= pixels.size * BLACK_FRACTION
    }

    private fun hash(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(8).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
}
