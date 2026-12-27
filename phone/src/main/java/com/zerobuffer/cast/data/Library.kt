package com.zerobuffer.cast.data

import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.builtins.MapSerializer
import com.zerobuffer.cast.protocol.Shows
import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.zerobuffer.cast.protocol.Forgotten
import com.zerobuffer.cast.protocol.PageNames
import com.zerobuffer.cast.protocol.Protocol
import com.zerobuffer.cast.protocol.SavedVideo
import com.zerobuffer.cast.protocol.Series
import com.zerobuffer.cast.protocol.WatchMark
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

@Serializable
data class Bookmark(val url: String, val title: String, val addedAt: Long = System.currentTimeMillis())

@Serializable
data class VisitedPage(val url: String, val title: String, val visitedAt: Long = System.currentTimeMillis())

/** One thing you watched, with where you stopped. */
@Serializable
data class WatchEntry(
    /** "local:<uri>" or "web:<page url>". */
    val key: String,
    val title: String,
    val localUri: String? = null,
    val localName: String? = null,
    val mimeType: String? = null,
    val pageUrl: String? = null,
    val streamUrl: String? = null,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val isLive: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis(),
    /** Picture of the page the video came from. */
    val art: String? = null,
    /** What the site expects with [streamUrl], and when the link was found, so it can be used again while it's fresh. */
    val headers: Map<String, String> = emptyMap(),
    val foundAt: Long = 0,
) {
    val isLocal: Boolean get() = localUri != null
    val progress: Float get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
}

/** A video put aside: in a playlist, or waiting in the queue. */
@Serializable
data class SavedItem(
    val key: String?,
    val title: String,
    val localUri: String? = null,
    val localName: String? = null,
    val mimeType: String? = null,
    val pageUrl: String? = null,
    val streamUrl: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val isLive: Boolean = false,
    val art: String? = null,
    val durationMs: Long = 0,
    val foundAt: Long = 0,
    /** Queue only. */
    val id: Long = 0,
    val playlistId: String? = null,
)

@Serializable
data class SavedPlaylist(
    val id: String,
    val name: String,
    val items: List<SavedItem>,
    val updatedAt: Long = System.currentTimeMillis(),
)

/** The queue as it was, with what the TV had been given of it. */
@Serializable
data class SavedQueue(val items: List<SavedItem> = emptyList(), val sentRev: Long = 0, val sentIds: Set<String> = emptySet(), val dirty: Boolean = false)

@Serializable
data class AppSettings(
    val openSubtitlesApiKey: String = "",
    val openSubtitlesUsername: String = "",
    val openSubtitlesPassword: String = "",
    /** Comma-separated ISO 639-1 codes in order of preference. */
    val subtitleLanguages: String = "en",
    val autoPlayNext: Boolean = true,
    val searchEngine: String = "https://duckduckgo.com/?q=",
)

private val Context.libraryStore by preferencesDataStore("library")

/** Bookmarks, browsing history, watch history, playlists, the queue and settings, stored as JSON in DataStore. */
class Library(context: Context, private val scope: CoroutineScope) {
    private val store = context.applicationContext.libraryStore

    private val _bookmarks = MutableStateFlow<List<Bookmark>>(emptyList())
    val bookmarks: StateFlow<List<Bookmark>> = _bookmarks.asStateFlow()

    private val _history = MutableStateFlow<List<VisitedPage>>(emptyList())
    val history: StateFlow<List<VisitedPage>> = _history.asStateFlow()

    private val _watch = MutableStateFlow<List<WatchEntry>>(emptyList())
    val watch: StateFlow<List<WatchEntry>> = _watch.asStateFlow()

    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _playlists = MutableStateFlow<List<SavedPlaylist>>(emptyList())
    /** Newest change first. */
    val playlists: StateFlow<List<SavedPlaylist>> = _playlists.asStateFlow()

    private val _marks = MutableStateFlow<Map<String, WatchMark>>(emptyMap())
    /** How far each video was watched, by key. Outlives the watch history, which can be cleared. */
    val marks: StateFlow<Map<String, WatchMark>> = _marks.asStateFlow()

    /** Names given by hand, by series or page ([Shows.keyOf]). They win over whatever a site calls itself. */
    private var names: Map<String, String> = emptyMap()

    /** Names looked up for pages that say only which site they are, by the same keys. */
    private var found: Map<String, String> = emptyMap()

    private val _forgotten = MutableStateFlow(Forgotten())
    /** What the watch history was cleared of, for the TV to forget as well. */
    val forgotten: StateFlow<Forgotten> = _forgotten.asStateFlow()

    /** The queue from last time; ready once everything has been read. */
    val storedQueue = CompletableDeferred<SavedQueue>()

    init {
        scope.launch {
            val prefs = store.data.first()
            prefs[K_NAMES]?.let { decode(NAMES, it) }?.let { names = it }
            prefs[K_FOUND]?.let { decode(NAMES, it) }?.let { found = it }
            prefs[K_FORGOTTEN]?.let { decode(Forgotten.serializer(), it) }?.let { _forgotten.value = it }
            prefs[K_BOOKMARKS]?.let { decode(ListSerializer(Bookmark.serializer()), it) }?.let { _bookmarks.value = it }
            prefs[K_HISTORY]?.let { decode(ListSerializer(VisitedPage.serializer()), it) }?.let { all -> _history.value = (_history.value + all.map { it.copy(title = named(it.title, it.url)) }).distinctBy { it.url } }
            prefs[K_WATCH]?.let { decode(ListSerializer(WatchEntry.serializer()), it) }?.let { all -> _watch.value = (_watch.value + all.map { it.copy(title = named(it.title, it.pageUrl)) }).distinctBy { it.key } }
            prefs[K_PLAYLISTS]?.let { decode(ListSerializer(SavedPlaylist.serializer()), it) }?.let { all -> _playlists.value = (_playlists.value + all).distinctBy { it.id } }
            prefs[K_MARKS]?.let { decode(ListSerializer(WatchMark.serializer()), it) }?.let { list ->
                _marks.value = Series.forget(list.associateBy { it.key }, _forgotten.value, inPlaylists()) + _marks.value
            }
            // Coming from version 1: what was watched counts for playlists too.
            if (prefs[K_MARKS] == null) _watch.value.forEach { e -> mark(WatchMark(e.key, e.positionMs, e.durationMs, e.updatedAt)) }
            prefs[K_SETTINGS]?.let { decode(AppSettings.serializer(), it) }?.let { _settings.value = it }
            if (prefs[K_BOOKMARKS] == null) _bookmarks.value = DEFAULT_BOOKMARKS
            storedQueue.complete(prefs[K_QUEUE]?.let { decode(SavedQueue.serializer(), it) } ?: SavedQueue())
        }
    }

    // ---- bookmarks

    fun isBookmarked(url: String) = _bookmarks.value.any { it.url == url }

    fun toggleBookmark(url: String, title: String) {
        val list = _bookmarks.value
        _bookmarks.value = if (list.any { it.url == url }) list.filterNot { it.url == url } else list + Bookmark(url, title.ifBlank { url })
        save(K_BOOKMARKS, ListSerializer(Bookmark.serializer())) { _bookmarks.value }
    }

    fun removeBookmark(url: String) {
        _bookmarks.value = _bookmarks.value.filterNot { it.url == url }
        save(K_BOOKMARKS, ListSerializer(Bookmark.serializer())) { _bookmarks.value }
    }

    /** Entries from before Rouge looked further than the site's own name. */
    private fun named(title: String, url: String?) = titled(if (url != null && PageNames.isSiteName(title, url)) PageNames.best(listOf(title), url) else title, url)

    // ---- names given by hand

    fun titled(title: String, url: String?): String {
        val key = Shows.keyOf(url ?: return title)
        val name = names[key] ?: found[key]?.takeIf { PageNames.isSiteName(title, url) } ?: return title
        return Shows.titled(name, url)
    }

    fun isNamed(url: String): Boolean = Shows.keyOf(url).let { it in names || it in found }

    /** Calls the page at [url] [name], and with it every other episode of the same series: seen, saved and still to come. */
    fun rename(url: String, name: String) {
        val key = Shows.keyOf(url)
        names = names + (key to name.trim())
        save(K_NAMES, NAMES) { names }
        nameAgain(key)
    }

    /** What a page is really called, looked up. Only counts where the page itself doesn't say. */
    fun learn(url: String, name: String) {
        val key = Shows.keyOf(url)
        found = (found - key + (key to name.trim())).entries.toList().takeLast(300).associate { it.key to it.value }
        save(K_FOUND, NAMES) { found }
        nameAgain(key)
    }

    private fun nameAgain(key: String) {
        fun again(title: String, u: String?) = if (u != null && Shows.keyOf(u) == key) titled(title, u) else title
        _history.value = _history.value.map { it.copy(title = again(it.title, it.url)) }
        _watch.value = _watch.value.map { it.copy(title = again(it.title, it.pageUrl)) }
        val lists = _playlists.value.map { p ->
            val items = p.items.map { it.copy(title = again(it.title, it.pageUrl)) }
            if (items == p.items) p else p.copy(items = items, updatedAt = System.currentTimeMillis())
        }
        save(K_HISTORY, ListSerializer(VisitedPage.serializer())) { _history.value }
        save(K_WATCH, ListSerializer(WatchEntry.serializer())) { _watch.value }
        if (lists != _playlists.value) {
            _playlists.value = lists
            savePlaylists()
        }
    }

    // ---- browsing history

    fun recordVisit(url: String, title: String) {
        if (!url.startsWith("http")) return
        val list = _history.value.filterNot { it.url == url }
        _history.value = (listOf(VisitedPage(url, titled(title, url).ifBlank { url })) + list).take(200)
        save(K_HISTORY, ListSerializer(VisitedPage.serializer())) { _history.value }
    }

    /** The page turned out to have a better name than it started with. */
    fun retitleVisit(url: String, title: String) {
        val old = _history.value.firstOrNull { it.url == url } ?: return
        if (old.title == titled(old.title, url) && names.containsKey(Shows.keyOf(url))) return
        if (title.isBlank() || old.title == title || PageNames.isSiteName(title, url)) return
        _history.value = _history.value.map { if (it === old) it.copy(title = title) else it }
        save(K_HISTORY, ListSerializer(VisitedPage.serializer())) { _history.value }
    }

    fun removeVisit(url: String) {
        _history.value = _history.value.filterNot { it.url == url }
        save(K_HISTORY, ListSerializer(VisitedPage.serializer())) { _history.value }
    }

    /** Also brings a cleared list back. */
    fun setHistory(pages: List<VisitedPage>) {
        _history.value = pages
        save(K_HISTORY, ListSerializer(VisitedPage.serializer())) { _history.value }
    }

    // ---- watch history

    fun watchEntry(key: String): WatchEntry? = _watch.value.firstOrNull { it.key == key }

    fun upsertWatch(entry: WatchEntry) {
        val list = _watch.value.filterNot { it.key == entry.key }
        _watch.value = (listOf(entry) + list).take(100)
        save(K_WATCH, ListSerializer(WatchEntry.serializer())) { _watch.value }
    }

    /** Takes over newer positions from the TV, for what was watched there while the phone was away. */
    fun mergeFromTv(saved: List<SavedVideo>) {
        saved.sortedBy { it.updatedAt }.forEach { video ->
            val entry = video.request.key?.let(::watchEntry) ?: return@forEach
            mark(WatchMark(entry.key, video.positionMs, video.durationMs, video.updatedAt))
            if (video.updatedAt > entry.updatedAt) {
                upsertWatch(entry.copy(positionMs = video.positionMs, durationMs = video.durationMs, updatedAt = video.updatedAt))
            }
        }
    }

    /** Everything [forget] takes away, to bring it back. */
    class Past internal constructor(
        internal val watch: List<WatchEntry>, internal val marks: Map<String, WatchMark>, internal val forgotten: Forgotten, internal val found: Map<String, String>,
    )

    /** Forgets one video, or with no [key] everything watched: the list, how far, and the names looked up for it. */
    fun forget(key: String? = null): Past {
        val past = Past(_watch.value, _marks.value, _forgotten.value, found)
        _forgotten.value = if (key == null) Forgotten(before = System.currentTimeMillis()) else _forgotten.value + key
        _watch.value = if (key == null) emptyList() else _watch.value.filterNot { it.key == key }
        _marks.value = Series.forget(_marks.value, _forgotten.value, inPlaylists())
        if (key == null) found = emptyMap()
        saveWatched()
        return past
    }

    /** Takes [forget] back; what was watched since stays. */
    fun restore(past: Past) {
        _forgotten.value = past.forgotten
        _watch.value = (_watch.value + past.watch).distinctBy { it.key }.sortedByDescending { it.updatedAt }
        _marks.value = _marks.value.values.fold(past.marks, Series::record)
        found = past.found + found
        saveWatched()
    }

    private fun saveWatched() {
        save(K_FORGOTTEN, Forgotten.serializer()) { _forgotten.value }
        save(K_WATCH, ListSerializer(WatchEntry.serializer())) { _watch.value }
        save(K_MARKS, ListSerializer(WatchMark.serializer())) { _marks.value.values.toList() }
        save(K_FOUND, NAMES) { found }
    }

    /** Playlists keep their positions, or they wouldn't know the next episode. */
    private fun inPlaylists(): Set<String> = _playlists.value.flatMapTo(HashSet()) { p -> p.items.mapNotNull { it.key } }

    // ---- how far

    /** Finished and barely started videos count too, unlike in "Continue watching". */
    fun mark(mark: WatchMark) {
        if (mark.durationMs <= 0) return
        if (_forgotten.value.covers(mark.key, mark.updatedAt) && mark.key !in inPlaylists()) return // the TV still had it
        val all = Series.record(_marks.value, mark)
        if (all === _marks.value) return
        _marks.value = all
        save(K_MARKS, ListSerializer(WatchMark.serializer())) { _marks.value.values.toList() }
    }

    /** Back to "not started". Kept as a mark, or the TV's older one would bring the old position back. */
    fun unmark(keys: List<String>) {
        val now = System.currentTimeMillis()
        _marks.value = _marks.value + keys.associateWith { WatchMark(it, 0, _marks.value[it]?.durationMs ?: 0, now) }
        save(K_MARKS, ListSerializer(WatchMark.serializer())) { _marks.value.values.toList() }
    }

    // ---- playlists

    fun playlist(id: String): SavedPlaylist? = _playlists.value.firstOrNull { it.id == id }

    fun putPlaylist(playlist: SavedPlaylist) {
        val fresh = playlist.copy(updatedAt = System.currentTimeMillis())
        _playlists.value = listOf(fresh) + _playlists.value.filterNot { it.id == playlist.id }
        savePlaylists()
    }

    fun removePlaylist(id: String) {
        _playlists.value = _playlists.value.filterNot { it.id == id }
        savePlaylists()
    }

    private fun savePlaylists() = save(K_PLAYLISTS, ListSerializer(SavedPlaylist.serializer())) { _playlists.value }

    fun saveQueue(queue: SavedQueue) = save(K_QUEUE, SavedQueue.serializer()) { queue }

    // ---- settings

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        _settings.value = transform(_settings.value)
        save(K_SETTINGS, AppSettings.serializer()) { _settings.value }
    }

    // ----

    /** Waits for everything to be read first: a page opened in that instant would otherwise replace the whole list with itself. */
    private fun <T> save(key: androidx.datastore.preferences.core.Preferences.Key<String>, serializer: KSerializer<T>, value: () -> T) {
        scope.launch {
            storedQueue.await()
            val json = Protocol.json.encodeToString(serializer, value())
            store.edit { it[key] = json }
        }
    }

    private fun <T> decode(serializer: KSerializer<T>, json: String): T? = runCatching { Protocol.json.decodeFromString(serializer, json) }.getOrNull()

    companion object {
        private val K_BOOKMARKS = stringPreferencesKey("bookmarks")
        private val K_HISTORY = stringPreferencesKey("history")
        private val K_WATCH = stringPreferencesKey("watch")
        private val K_PLAYLISTS = stringPreferencesKey("playlists")
        private val K_MARKS = stringPreferencesKey("marks")
        private val K_QUEUE = stringPreferencesKey("queue")
        private val K_SETTINGS = stringPreferencesKey("settings")
        private val K_NAMES = stringPreferencesKey("names")
        private val K_FOUND = stringPreferencesKey("found_names")
        private val K_FORGOTTEN = stringPreferencesKey("forgotten")
        private val NAMES = MapSerializer(String.serializer(), String.serializer())

        private val DEFAULT_BOOKMARKS = listOf(
            Bookmark("https://archive.org/details/movies", "Internet Archive", 0),
            Bookmark("https://www.dailymotion.com/", "Dailymotion", 0),
            Bookmark("https://vimeo.com/watch", "Vimeo", 0),
        )
    }
}
