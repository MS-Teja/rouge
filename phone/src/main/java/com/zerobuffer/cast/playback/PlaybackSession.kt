package com.zerobuffer.cast.playback

import android.net.Uri
import com.zerobuffer.cast.data.Library
import com.zerobuffer.cast.data.SavedItem
import com.zerobuffer.cast.data.SavedQueue
import com.zerobuffer.cast.data.WatchEntry
import com.zerobuffer.cast.protocol.ControlAction
import com.zerobuffer.cast.protocol.ControlRequest
import com.zerobuffer.cast.protocol.PlayRequest
import com.zerobuffer.cast.protocol.PlaybackState
import com.zerobuffer.cast.protocol.PlayerStatus
import com.zerobuffer.cast.protocol.QueueRequest
import com.zerobuffer.cast.protocol.QueueSync
import com.zerobuffer.cast.protocol.ResumePolicy
import com.zerobuffer.cast.protocol.Series
import com.zerobuffer.cast.protocol.WatchMark
import com.zerobuffer.cast.tv.CastItem
import com.zerobuffer.cast.tv.CastResult
import com.zerobuffer.cast.tv.CastRouter
import com.zerobuffer.cast.tv.CastTarget
import com.zerobuffer.cast.tv.CompanionClient
import com.zerobuffer.cast.tv.SubtitleSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/** A video in the session, with what's needed to record it in watch history. */
data class QueueItem(
    val item: CastItem,
    /** Watch-history key; null = don't record (e.g. ad clips). */
    val historyKey: String?,
    /** Page the stream came from, so history can re-open it when the stream link has expired. */
    val pageUrl: String? = null,
    val id: Long = nextId.incrementAndGet(),
    /** The playlist it was queued from; null when added by hand. */
    val playlistId: String? = null,
    /** Picture of the page it came from. Videos on the phone picture themselves. */
    val art: String? = null,
    val durationMs: Long = 0,
    /** When its link was found; links wear out. */
    val foundAt: Long = System.currentTimeMillis(),
) {
    val title: String get() = item.title
    val localUri: Uri? get() = (item.source as? CastItem.Source.Local)?.uri

    fun startingAt(positionMs: Long) = copy(item = item.copy(startPositionMs = positionMs))

    fun toSaved(): SavedItem {
        val web = item.source as? CastItem.Source.Web
        val local = item.source as? CastItem.Source.Local
        return SavedItem(
            historyKey, title, local?.uri?.toString(), local?.name, item.mimeType, pageUrl, web?.url, web?.headers.orEmpty(),
            item.isLive, art, durationMs, foundAt, id, playlistId,
        )
    }

    /** This entry's name in the TV's queue. */
    val tvId: String get() = id.toString()

    companion object {
        /** Starts at the clock, so ids stay unique when the app restarts while the TV still has a queue. */
        private val nextId = AtomicLong(System.currentTimeMillis() * 1_000)

        fun newId(): Long = nextId.incrementAndGet()

        /** [fresh] gives it a new place in the queue; otherwise it is the entry that was saved. */
        fun of(saved: SavedItem, fresh: Boolean = true, playlistId: String? = saved.playlistId): QueueItem? {
            val source = when {
                saved.localUri != null -> CastItem.Source.Local(Uri.parse(saved.localUri), saved.localName ?: saved.title)
                saved.streamUrl != null -> CastItem.Source.Web(saved.streamUrl, saved.headers)
                else -> return null
            }
            return QueueItem(
                CastItem(saved.title, source, saved.mimeType, isLive = saved.isLive), saved.key, saved.pageUrl,
                if (fresh || saved.id == 0L) newId() else saved.id, playlistId, saved.art, saved.durationMs, saved.foundAt,
            )
        }
    }
}

/**
 * What's playing, what's next, and where you stopped:
 * - keeps the queue. The ZeroBuffer TV app gets a copy and plays it by itself, and this class follows along;
 *   for a Chromecast (or an older TV app) the phone starts each next item after a 10 s countdown;
 * - saves the position of the current video to watch history every 10 s and on stop/finish.
 * Runs in the app scope, so it keeps working with the phone screen off (StreamService keeps the process).
 */
class PlaybackSession(
    private val scope: CoroutineScope,
    private val router: CastRouter,
    private val companion: CompanionClient,
    private val library: Library,
) {
    private val _current = MutableStateFlow<QueueItem?>(null)
    val current: StateFlow<QueueItem?> = _current.asStateFlow()

    private val _queue = MutableStateFlow<List<QueueItem>>(emptyList())
    /** Upcoming items, not including [current]. */
    val queue: StateFlow<List<QueueItem>> = _queue.asStateFlow()

    private val _countdown = MutableStateFlow<Int?>(null)
    /** Seconds until the next item starts, or null when no countdown is running. */
    val countdown: StateFlow<Int?> = _countdown.asStateFlow()

    private var countdownJob: Job? = null
    private var lastSavedAt = 0L
    private var lastStatus = PlayerStatus()
    /** Last status that had a real position (playing/paused); stop/idle reports carry none. */
    private var lastGoodStatus = PlayerStatus()
    private var advancing = false

    // ---- copy of the queue on the TV
    private val syncRequests = Channel<Unit>(Channel.CONFLATED)
    /** The local queue has changes the TV hasn't been given yet. */
    private var dirty = false
    private var sentRev = 0L
    private var sentIds = emptySet<String>()
    /** Items this phone has handled lately, to recognise them when the TV moves on to one. */
    private val recent = LinkedHashMap<String, QueueItem>()

    /** Nothing is sent to the TV before the queue from last time is back. */
    private var restored = false

    init {
        scope.launch {
            val stored = library.storedQueue.await()
            val items = stored.items.mapNotNull { QueueItem.of(it, fresh = false) }
            items.forEach(::remember)
            _queue.value = (items + _queue.value).distinctBy { it.id }
            sentRev = stored.sentRev
            sentIds = stored.sentIds
            // Links to files on this phone stop working when the app restarts: send fresh ones.
            dirty = dirty || stored.dirty || items.any { it.localUri != null }
            restored = true
            syncRequests.trySend(Unit)
            _queue.drop(1).collect { store() }
        }
        scope.launch { companion.status.collect { if (router.tvRunsQueue) followTv(it) } }
        scope.launch {
            companion.connected.collect { up ->
                if (!up || !router.tvRunsQueue) return@collect
                syncRequests.trySend(Unit)
                companion.fetchContinueWatching()?.let(library::mergeFromTv)
            }
        }
        scope.launch {
            for (request in syncRequests) {
                if (restored && router.tvRunsQueue && !syncQueue()) {
                    delay(2_000)
                    syncRequests.trySend(Unit)
                }
            }
        }
        scope.launch {
            library.settings.map { it.autoPlayNext }.distinctUntilChanged().drop(1).collect { if (_queue.value.isNotEmpty()) queueChanged() }
        }
        scope.launch { router.status.collect(::onStatus) }
        scope.launch {
            router.target.collect { target ->
                if (target == CastTarget.NONE) {
                    saveProgress(force = true)
                    cancelCountdown()
                    _current.value = null
                }
            }
        }
    }

    private fun store() = library.saveQueue(SavedQueue(_queue.value.map { it.toSaved() }, sentRev, sentIds, dirty))

    suspend fun play(entry: QueueItem): CastResult {
        saveProgress(force = true)
        cancelCountdown()
        remember(entry)
        val result = router.cast(entry)
        if (result is CastResult.Started) {
            _current.value = entry
            _queue.value = _queue.value.filterNot { it.id == entry.id }
            lastSavedAt = 0
            lastGoodStatus = PlayerStatus()
            recordStart(entry, entry.item.startPositionMs)
        }
        return result
    }

    private fun recordStart(entry: QueueItem, positionMs: Long?) {
        val key = entry.historyKey ?: return
        val old = library.watchEntry(key) ?: WatchEntry(key = key, title = entry.title)
        library.upsertWatch(
            old.copy(
                title = entry.title,
                localUri = (entry.item.source as? CastItem.Source.Local)?.uri?.toString(),
                localName = (entry.item.source as? CastItem.Source.Local)?.name,
                mimeType = entry.item.mimeType,
                pageUrl = entry.pageUrl,
                streamUrl = (entry.item.source as? CastItem.Source.Web)?.url,
                isLive = entry.item.isLive,
                positionMs = positionMs ?: old.positionMs,
                updatedAt = System.currentTimeMillis(),
                art = entry.art ?: old.art,
                headers = (entry.item.source as? CastItem.Source.Web)?.headers.orEmpty(),
                foundAt = entry.foundAt,
                durationMs = old.durationMs.takeIf { it > 0 } ?: entry.durationMs,
            ),
        )
    }

    // ---------------------------------------------------------------- following the TV's queue

    private fun remember(entry: QueueItem) {
        recent.remove(entry.tvId)
        recent[entry.tvId] = entry
        while (recent.size > 100) recent.remove(recent.keys.first())
    }

    private fun followTv(status: PlayerStatus) {
        _countdown.value = status.upNextInSec
        followCurrent(status)
        if (dirty || status.queueRev != sentRev) {
            syncRequests.trySend(Unit)
        } else {
            _queue.value = QueueSync.reconcile(_queue.value, sentIds, status.queueIds) { it.tvId }
        }
    }

    /** The TV moved on by itself, or something was started with its remote: make that the current video here too. */
    private fun followCurrent(status: PlayerStatus) {
        if (status.state == PlaybackState.IDLE || (status.itemId == null && status.key == null)) return
        val now = _current.value
        if (now != null && (if (status.itemId != null) now.tvId == status.itemId else now.historyKey == status.key)) return
        val entry = status.itemId?.let(recent::get) ?: status.key?.let { fromHistory(it) ?: fromPlaylists(it) } ?: return
        saveProgress(force = true)
        _current.value = entry
        lastSavedAt = 0
        lastGoodStatus = PlayerStatus()
        recordStart(entry, positionMs = null)
    }

    private fun fromHistory(key: String): QueueItem? {
        val e = library.watchEntry(key) ?: return null
        val source = when {
            e.localUri != null -> CastItem.Source.Local(Uri.parse(e.localUri), e.localName ?: e.title)
            e.streamUrl != null -> CastItem.Source.Web(e.streamUrl, e.headers)
            else -> return null
        }
        return QueueItem(CastItem(e.title, source, e.mimeType, isLive = e.isLive), key, e.pageUrl, art = e.art, durationMs = e.durationMs, foundAt = e.foundAt)
    }

    /** An episode started with the TV's remote. */
    private fun fromPlaylists(key: String): QueueItem? =
        library.playlists.value.firstNotNullOfOrNull { list -> list.items.firstOrNull { it.key == key }?.let { QueueItem.of(it, playlistId = list.id) } }

    /** An item queued before this app was restarted, as the TV describes it. */
    private fun fromTv(request: PlayRequest): QueueItem {
        request.itemId?.let(recent::get)?.let { return it }
        val key = request.key
        val source = if (key != null && key.startsWith("local:")) {
            CastItem.Source.Local(Uri.parse(key.removePrefix("local:")), request.title)
        } else {
            CastItem.Source.Web(request.url, request.headers)
        }
        val item = CastItem(request.title, source, request.mimeType, startPositionMs = request.startPositionMs)
        val page = key?.takeIf { it.startsWith("web:") }?.removePrefix("web:")
        val id = request.itemId?.toLongOrNull() ?: QueueItem.newId()
        val art = request.art.takeIf { source is CastItem.Source.Web }
        return QueueItem(item, key, page, id, request.playlistId, art, request.durationMs).also(::remember)
    }

    /** Brings both queues in line. False when the TV didn't answer. */
    private suspend fun syncQueue(): Boolean {
        val onTv = companion.fetchQueue() ?: return false
        if (onTv.rev != sentRev) {
            val theirs = onTv.items.map(::fromTv)
            _queue.value = QueueSync.merge(
                theirs,
                // Ours only counts where the TV doesn't know it yet: what it had and dropped was played or removed there.
                if (dirty) QueueSync.reconcile(_queue.value, sentIds, onTv.items.mapNotNull { it.itemId }) { it.tvId } else emptyList(),
            ) { it.tvId }
            sentRev = onTv.rev
            sentIds = onTv.items.mapNotNull { it.itemId }.toSet()
            store()
            // Links to files on this phone stop working when the app restarts: send fresh ones.
            if (theirs.any { it.item.source is CastItem.Source.Local || it.tvId !in sentIds }) dirty = true
        } else {
            _queue.value = QueueSync.reconcile(_queue.value, sentIds, onTv.items.mapNotNull { it.itemId }) { it.tvId }
        }
        while (dirty) {
            dirty = false
            val items = _queue.value
            val rev = maxOf(System.currentTimeMillis(), sentRev + 1)
            val requests = items.mapNotNull(router::tvRequest)
            if (companion.sendQueue(QueueRequest(requests, library.settings.value.autoPlayNext, rev)).isFailure) {
                dirty = true
                return false
            }
            sentRev = rev
            sentIds = items.map { it.tvId }.toSet()
            store()
        }
        return true
    }

    private fun queueChanged() {
        dirty = true
        if (router.tvRunsQueue) syncRequests.trySend(Unit)
    }

    /** Re-sends the current video (e.g. with a new subtitle) from where it is now. */
    suspend fun replayCurrent(subtitle: SubtitleSource?): CastResult? {
        val cur = _current.value ?: return null
        val position = router.status.value.positionMs
        val updated = cur.copy(item = cur.item.copy(subtitle = subtitle, startPositionMs = if (cur.item.isLive) 0 else position))
        return play(updated)
    }

    /** Adds to the end of the queue, or with [next] to its front. */
    fun enqueue(items: List<QueueItem>, next: Boolean = false) {
        items.forEach(::remember)
        _queue.value = if (next) items + _queue.value else _queue.value + items
        queueChanged()
        // The video before it is already over: don't wait for an "ended" that has been and gone.
        if (!router.tvRunsQueue && router.target.value != CastTarget.NONE && isOver(router.status.value.state)) startCountdown()
    }

    private fun isOver(state: PlaybackState) = state == PlaybackState.ENDED || state == PlaybackState.ERROR

    fun remove(id: Long) {
        _queue.value = _queue.value.filterNot { it.id == id }
        queueChanged()
    }

    fun move(id: Long, to: Int) {
        val list = _queue.value
        val moved = Series.moved(list, list.indexOfFirst { it.id == id }, to)
        if (moved === list) return
        _queue.value = moved
        queueChanged()
    }

    /** What follows once [index] of [episodes] is playing: the rest of them, then whatever was added by hand. */
    fun queueRest(episodes: List<QueueItem>, index: Int) {
        episodes.forEach(::remember)
        _queue.value = Series.queueAfter(episodes, index, _queue.value) { it.playlistId != null }
        queueChanged()
    }

    /** Puts back entries just removed, for "Undo". */
    /** Other names for the same videos. */
    fun retitle(name: (QueueItem) -> String) {
        val items = _queue.value.map { q -> name(q).let { if (it == q.title) q else q.copy(item = q.item.copy(title = it)) } }
        if (items != _queue.value) restore(items)
    }

    fun restore(items: List<QueueItem>) {
        items.forEach(::remember)
        _queue.value = items
        queueChanged()
    }

    fun clearQueue() {
        _queue.value = emptyList()
        queueChanged()
        cancelCountdown()
    }

    fun playNext() {
        val next = _queue.value.firstOrNull() ?: return
        if (router.tvRunsQueue && !dirty) {
            scope.launch { companion.control(ControlRequest(ControlAction.NEXT)) }
            return
        }
        cancelCountdown()
        scope.launch { play(next) }
    }

    fun cancelCountdown() {
        countdownJob?.cancel()
        countdownJob = null
        if (_countdown.value != null) {
            _countdown.value = null
            if (router.tvRunsQueue) scope.launch { companion.control(ControlRequest(ControlAction.UP_NEXT)) }
            else router.control(ControlAction.UP_NEXT, 0, null)
        }
    }

    private fun onStatus(status: PlayerStatus) {
        val previous = lastStatus
        lastStatus = status
        if (status.state == PlaybackState.PLAYING || status.state == PlaybackState.PAUSED) {
            // Ignore late reports from the previous video right after switching.
            if (status.title == _current.value?.title) lastGoodStatus = status
            saveProgress(force = false)
        }

        val justEnded = status.state == PlaybackState.ENDED && previous.state != PlaybackState.ENDED
        val justFailed = status.state == PlaybackState.ERROR && previous.state != PlaybackState.ERROR
        if (justEnded) saveProgress(force = true, finished = true)
        // A broken link must not hold up the rest. The TV app does this by itself.
        if ((justEnded || justFailed) && !router.tvRunsQueue) {
            if (library.settings.value.autoPlayNext && _queue.value.isNotEmpty() && countdownJob == null && !advancing) startCountdown()
        }
    }

    private fun startCountdown() {
        val next = _queue.value.firstOrNull() ?: return
        if (countdownJob != null || !library.settings.value.autoPlayNext) return
        countdownJob = scope.launch {
            for (s in 10 downTo 1) {
                _countdown.value = s
                router.control(ControlAction.UP_NEXT, s.toLong(), next.title)
                delay(1_000)
            }
            _countdown.value = null
            countdownJob = null
            advancing = true
            try {
                play(next)
            } finally {
                advancing = false
            }
        }
    }

    private fun saveProgress(force: Boolean, finished: Boolean = false) {
        val cur = _current.value ?: return
        val key = cur.historyKey ?: return
        val now = System.currentTimeMillis()
        if (!force && now - lastSavedAt < 5_000) return
        val status = if (finished) lastStatus else lastGoodStatus
        if (status.durationMs <= 0 && status.positionMs <= 0 && !finished) return
        lastSavedAt = now
        val entry = library.watchEntry(key) ?: WatchEntry(key = key, title = cur.title)
        library.upsertWatch(
            entry.copy(
                positionMs = if (finished) status.durationMs else status.positionMs,
                durationMs = status.durationMs.takeIf { it > 0 } ?: entry.durationMs,
                isLive = status.isLive || entry.isLive,
                updatedAt = now,
            ),
        )
        if (!status.isLive) {
            library.mark(WatchMark(key, if (finished) status.durationMs else status.positionMs, status.durationMs, now))
        }
    }

    /** Resume point for an item about to be cast, per [ResumePolicy]. */
    fun resumePointFor(historyKey: String?): Long? {
        val e = historyKey?.let(library::watchEntry) ?: return null
        return ResumePolicy.resumeFrom(e.positionMs, e.durationMs, e.isLive)
    }
}
