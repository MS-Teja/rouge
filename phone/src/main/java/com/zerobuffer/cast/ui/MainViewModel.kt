package com.zerobuffer.cast.ui

import com.zerobuffer.cast.protocol.PageNames
import com.zerobuffer.cast.protocol.Shows
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.core.content.IntentCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.zerobuffer.cast.browser.SnifferWebView
import com.zerobuffer.cast.data.AppSettings
import com.zerobuffer.cast.data.LocalVideo
import com.zerobuffer.cast.data.SavedItem
import com.zerobuffer.cast.data.SavedPlaylist
import com.zerobuffer.cast.data.WatchEntry
import com.zerobuffer.cast.graph
import com.zerobuffer.cast.playback.QueueItem
import com.zerobuffer.cast.protocol.HomeShelf
import com.zerobuffer.cast.protocol.ControlAction
import com.zerobuffer.cast.protocol.DetectedStream
import com.zerobuffer.cast.protocol.DetectedSubtitle
import com.zerobuffer.cast.protocol.LinkAge
import com.zerobuffer.cast.protocol.ManifestInspector
import com.zerobuffer.cast.protocol.MediaTypes
import com.zerobuffer.cast.protocol.NaturalOrder
import com.zerobuffer.cast.protocol.PlaybackState
import com.zerobuffer.cast.protocol.Protocol
import com.zerobuffer.cast.protocol.ResumePolicy
import com.zerobuffer.cast.protocol.Series
import com.zerobuffer.cast.protocol.StreamCollector
import com.zerobuffer.cast.protocol.StreamVariant
import com.zerobuffer.cast.protocol.TitleCleaner
import com.zerobuffer.cast.subtitles.SubtitleResult
import com.zerobuffer.cast.tv.CastItem
import com.zerobuffer.cast.tv.CastResult
import com.zerobuffer.cast.tv.CastTarget
import com.zerobuffer.cast.tv.SubtitleSource
import com.zerobuffer.cast.util.Network
import com.zerobuffer.cast.util.formatTime
import com.zerobuffer.cast.util.queryUriInfo
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/** A page load for the browser; [nonce] makes repeated loads of the same URL distinct. */
data class BrowserLoad(val url: String, val newTab: Boolean = false, val nonce: Long = System.nanoTime())

enum class AppTab { WATCH, BROWSE, LIBRARY, QUEUE }

/** Pages that slide over the tabs. */
sealed interface Page {
    data object Settings : Page
    data class Playlist(val id: String) : Page
}

/** Where a video was picked, which decides what can be removed from where. */
sealed interface Origin {
    data object Other : Origin
    data object Shared : Origin
    data object Queue : Origin
    data class Playlist(val id: String, val index: Int) : Origin
    data class History(val key: String) : Origin
}

/** The one sheet that is open. */
sealed interface Sheet {
    data class Actions(val items: List<QueueItem>, val origin: Origin = Origin.Other) : Sheet
    data class ToPlaylist(val items: List<QueueItem>) : Sheet
    /** A new playlist with [items], or a new name for [rename]. */
    data class Name(val items: List<QueueItem>, val rename: String? = null) : Sheet
    /** Pick videos on this phone for the queue, or for a playlist. */
    data class Pick(val playlistId: String? = null) : Sheet
    data class PlaylistMenu(val id: String) : Sheet
    /** Another name for the film or series on [pageUrl]. */
    data class Rename(val title: String, val pageUrl: String) : Sheet
    data object AddToQueue : Sheet
    data object QueueMenu : Sheet
    data object Tvs : Sheet
    data object Found : Sheet
    data object Subtitles : Sheet
    data object FindSubtitles : Sheet
    data object Audio : Sheet
    data object Speed : Sheet
}

/** One line at the bottom of the screen, with at most one thing to do about it. */
data class Notice(val text: String, val action: String? = null, val nonce: Long = System.nanoTime(), val run: () -> Unit = {})

/** State of the online subtitle search sheet. */
data class SubtitleSearchState(
    val query: String = "",
    val loading: Boolean = false,
    val results: List<SubtitleResult> = emptyList(),
    val error: String? = null,
    val usedFileMatch: Boolean = false,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = app.graph
    val router = graph.router
    val discovery = graph.discovery
    val companion = graph.companion
    val chromecast = graph.chromecast
    val adBlocker = graph.adBlocker
    val library = graph.library
    val session = graph.session
    val phoneVideos = graph.phoneVideos
    private val subtitlesClient = graph.subtitles

    // ---------------------------------------------------------------- navigation

    private val _tab = MutableStateFlow(AppTab.WATCH)
    val tab: StateFlow<AppTab> = _tab.asStateFlow()

    /** Tapping the tab you're on goes back to its start. */
    fun setTab(t: AppTab) {
        _pages.value = emptyList()
        if (_tab.value == t) _toTop.tryEmit(t)
        _tab.value = t
    }

    private val _toTop = MutableSharedFlow<AppTab>(extraBufferCapacity = 1)
    val toTop: SharedFlow<AppTab> = _toTop.asSharedFlow()

    /** 0 = on this phone, 1 = playlists, 2 = history. */
    val librarySection = MutableStateFlow(0)

    fun openLibrary(section: Int) {
        librarySection.value = section
        _pages.value = emptyList()
        _tab.value = AppTab.LIBRARY
    }

    private val _pages = MutableStateFlow<List<Page>>(emptyList())
    val pages: StateFlow<List<Page>> = _pages.asStateFlow()
    fun open(page: Page) {
        if (_pages.value.lastOrNull() != page) _pages.value = _pages.value + page
    }

    fun back() {
        _pages.value = _pages.value.dropLast(1)
    }

    private val _sheet = MutableStateFlow<Sheet?>(null)
    val sheet: StateFlow<Sheet?> = _sheet.asStateFlow()
    fun show(sheet: Sheet) {
        _sheet.value = sheet
    }

    fun closeSheet() {
        if (_sheet.value == Sheet.FindSubtitles) closeSubtitleSearch()
        _sheet.value = null
    }

    private val _nowPlaying = MutableStateFlow(false)
    /** The full-screen remote. */
    val nowPlaying: StateFlow<Boolean> = _nowPlaying.asStateFlow()
    fun setNowPlaying(open: Boolean) {
        _nowPlaying.value = open
    }

    private val _notices = MutableSharedFlow<Notice>(extraBufferCapacity = 4)
    val notices: SharedFlow<Notice> = _notices.asSharedFlow()
    private fun say(text: String, action: String? = null, run: () -> Unit = {}) {
        _notices.tryEmit(Notice(text, action, run = run))
    }

    // ---------------------------------------------------------------- browser (detections per tab)

    private val collectors = HashMap<Long, StreamCollector>()
    private var activeTabId = -1L
    private val _videos = MutableStateFlow<List<DetectedStream>>(emptyList())
    /** Best first. */
    val videos: StateFlow<List<DetectedStream>> = _videos.asStateFlow()
    private val _webSubtitles = MutableStateFlow<List<DetectedSubtitle>>(emptyList())
    val webSubtitles: StateFlow<List<DetectedSubtitle>> = _webSubtitles.asStateFlow()
    private val _webSubtitle = MutableStateFlow<DetectedSubtitle?>(null)
    /** The page's subtitle that goes along with its video. */
    val webSubtitle: StateFlow<DetectedSubtitle?> = _webSubtitle.asStateFlow()
    /** Chosen by hand, per tab; a null value means "none". */
    private val pickedSubtitles = HashMap<Long, DetectedSubtitle?>()
    private val _blockedCount = MutableStateFlow(0)
    val blockedCount: StateFlow<Int> = _blockedCount.asStateFlow()

    private val _browserLoad = MutableStateFlow<BrowserLoad?>(null)
    val browserLoad: StateFlow<BrowserLoad?> = _browserLoad.asStateFlow()

    /** Pictures of the pages visited lately, by page. */
    private val pageImages = LinkedHashMap<String, String>()

    fun onPageImage(pageUrl: String, image: String) {
        pageImages[pathOf(pageUrl)] = image
        while (pageImages.size > 60) pageImages.remove(pageImages.keys.first())
    }

    /** A video whose link has worn out: play it as soon as its page shows it again. */
    private data class Refind(val entry: QueueItem, val streamPath: String?, val expiresAt: Long, val onStarted: () -> Unit)
    private var refind: Refind? = null

    private fun collector(tabId: Long) = collectors.getOrPut(tabId) { StreamCollector() }

    fun setActiveTab(tabId: Long) {
        activeTabId = tabId
        publishDetections()
    }

    fun onTabClosed(tabId: Long) {
        collectors.remove(tabId)
        pickedSubtitles.remove(tabId)
    }

    fun onPageStarted(tabId: Long) {
        collector(tabId).clear()
        pickedSubtitles.remove(tabId)
        if (tabId == activeTabId) {
            publishDetections()
            _blockedCount.value = 0
        }
    }

    fun onPageTitle(tabId: Long, url: String, title: String) {
        library.retitleVisit(url, title)
        if (collector(tabId).retitle(url, library.titled(title, url)) && tabId == activeTabId) publishDetections()
    }

    fun onPageFinished(url: String, title: String) = library.recordVisit(url, title)

    fun loadInBrowser(input: String, newTab: Boolean = false) {
        val text = input.trim()
        if (text.isEmpty()) return
        val url = when {
            text.startsWith("http://") || text.startsWith("https://") -> text
            text.contains('.') && !text.contains(' ') -> "https://$text"
            else -> library.settings.value.searchEngine + Uri.encode(text)
        }
        _browserLoad.value = BrowserLoad(url, newTab)
        _pages.value = emptyList()
        _nowPlaying.value = false
        _tab.value = AppTab.BROWSE
    }

    fun onVideoFound(
        tabId: Long,
        url: String,
        mimeHint: String?,
        headers: Map<String, String>,
        pageTitle: String,
        pageUrl: String,
        manifestText: String? = null,
        trusted: Boolean = false,
    ) {
        val c = collector(tabId)
        c.offerVideo(url, mimeHint, headers, library.titled(pageTitle, pageUrl), pageUrl, trusted)
        if (manifestText != null) {
            manifestTexts[url] = manifestText
            while (manifestTexts.size > 64) manifestTexts.remove(manifestTexts.keys.first())
        }
        label(tabId)
        if (tabId == activeTabId) publishDetections()
        maybeAutoCast(tabId)
        findName(tabId, pageUrl)
    }

    /** For a page that only ever says which site it is. It gets a moment to come up with more. */
    private fun findName(tabId: Long, pageUrl: String) {
        fun nameless() = !library.isNamed(pageUrl) && collectors[tabId]?.videos?.any { it.pageUrl == pageUrl && PageNames.isSiteName(it.pageTitle, pageUrl) } == true
        if (!nameless()) return
        viewModelScope.launch {
            delay(2_000)
            if (!nameless()) return@launch
            val name = graph.nameLookup.find(pageUrl) ?: return@launch
            library.learn(pageUrl, name)
            session.retitle { library.titled(it.title, it.pageUrl) }
            collectors[tabId]?.let { c ->
                val old = c.videos.firstOrNull { it.pageUrl == pageUrl }?.pageTitle ?: return@let
                if (c.retitle(pageUrl, library.titled(old, pageUrl)) && tabId == activeTabId) publishDetections()
            }
        }
    }

    /**
     * Playlists the page itself downloaded, by URL. Streams are labelled (quality, live, length, ad) from
     * these only: requesting a manifest again ourselves can use up single-use / rate-limited stream tokens,
     * which then makes the TV's request fail with 403.
     */
    private val manifestTexts = LinkedHashMap<String, String>()

    private fun label(tabId: Long) {
        val c = collector(tabId)
        for (stream in c.videos) {
            val text = manifestTexts[stream.url] ?: continue
            val info = when (stream.mimeType) {
                MediaTypes.HLS -> {
                    val parsed = ManifestInspector.parseHls(text, stream.url)
                    if (parsed.isMaster) {
                        // Live / length come from a rendition playlist the player loaded next.
                        val media = parsed.variants.firstNotNullOfOrNull { v -> renditionText(v.url) }
                            ?.let { (t, u) -> ManifestInspector.parseHls(t, u) }
                        parsed.copy(isLive = media?.isLive, durationSec = media?.durationSec)
                    } else {
                        parsed
                    }
                }
                MediaTypes.DASH -> ManifestInspector.parseDash(text)
                else -> continue
            }
            if (info != stream.info) c.enrich(stream.url, info)
        }
    }

    private fun renditionText(variantUrl: String): Pair<String, String>? {
        manifestTexts[variantUrl]?.let { return it to variantUrl }
        val path = variantUrl.substringBefore('?')
        return manifestTexts.entries.firstOrNull { it.key.substringBefore('?') == path }?.let { it.value to it.key }
    }

    fun onSubtitleFound(tabId: Long, url: String, headers: Map<String, String>) {
        collector(tabId).offerSubtitle(url, null, headers)
        if (tabId == activeTabId) publishDetections()
    }

    fun pickWebSubtitle(sub: DetectedSubtitle?) {
        pickedSubtitles[activeTabId] = sub
        publishDetections()
    }

    private fun subtitleOf(tabId: Long): DetectedSubtitle? =
        if (tabId in pickedSubtitles) pickedSubtitles[tabId] else collectors[tabId]?.subtitles?.firstOrNull()

    fun onBlockedCountChanged(tabId: Long, count: Int) {
        if (tabId == activeTabId) _blockedCount.value = count
    }

    fun setAdBlockOnSite(site: String, blockAds: Boolean) = adBlocker.setAllowed(site, allowed = !blockAds)

    private val _blockedRedirects = MutableSharedFlow<Pair<Long, String>>(extraBufferCapacity = 2)
    val blockedRedirects: SharedFlow<Pair<Long, String>> = _blockedRedirects.asSharedFlow()
    private var lastBlockedAt = 0L

    fun onRedirectBlocked(tabId: Long, url: String) {
        if (tabId != activeTabId) return
        val now = System.currentTimeMillis()
        if (now - lastBlockedAt < 3_000) return // ad scripts often fire several in a row: one notice is enough
        lastBlockedAt = now
        _blockedRedirects.tryEmit(tabId to url)
    }

    private fun publishDetections() {
        val c = collectors[activeTabId]
        _videos.value = c?.videos.orEmpty()
        _webSubtitles.value = c?.subtitles.orEmpty()
        _webSubtitle.value = subtitleOf(activeTabId)
    }

    private fun maybeAutoCast(tabId: Long) {
        val wanted = refind ?: return
        if (System.currentTimeMillis() > wanted.expiresAt) {
            refind = null
            return
        }
        val page = wanted.entry.pageUrl ?: return
        val match = collector(tabId).videos.firstOrNull { s ->
            !s.looksLikeAd && pathOf(s.pageUrl) == pathOf(page) &&
                (wanted.streamPath == null || pathOf(s.url) == wanted.streamPath || s.info != null)
        } ?: return
        refind = null
        val found = webItem(match, null, tabId)
        val old = wanted.entry
        val live = found.item.isLive
        val entry = old.copy(
            item = found.item.copy(title = old.title, startPositionMs = if (live) 0 else old.item.startPositionMs),
            art = found.art ?: old.art,
            foundAt = found.foundAt,
        )
        renewLink(entry)
        send(entry, wanted.onStarted)
    }

    /** Playlists get the new link too, for the TV to use. */
    private fun renewLink(entry: QueueItem) {
        val fresh = entry.toSaved()
        library.playlists.value.filter { list -> list.items.any { it.key == entry.historyKey } }.forEach { list ->
            library.putPlaylist(
                list.copy(items = list.items.map {
                    if (it.key != entry.historyKey) it
                    else it.copy(streamUrl = fresh.streamUrl, headers = fresh.headers, mimeType = fresh.mimeType, foundAt = fresh.foundAt, art = it.art ?: fresh.art)
                }),
            )
        }
    }

    private fun pathOf(url: String) = url.substringBefore('#').substringBefore('?').trimEnd('/')

    // ---------------------------------------------------------------- videos from anywhere

    /** [variant] pins one quality instead of automatic. */
    fun webItem(stream: DetectedStream, variant: StreamVariant? = null, tabId: Long = activeTabId): QueueItem {
        val live = stream.info?.isLive == true
        val url = variant?.url?.takeIf { it.isNotBlank() } ?: stream.url
        val sub = subtitleOf(tabId)?.let { SubtitleSource.Web(it.url, it.mimeType, it.headers, it.label) }
        return QueueItem(
            CastItem(
                title = stream.pageTitle,
                source = CastItem.Source.Web(url, SnifferWebView.withFreshCookies(url, stream.headers)),
                mimeType = stream.mimeType,
                subtitle = sub,
                isLive = live,
            ),
            historyKey = if (stream.looksLikeAd) null else "web:${stream.pageUrl}",
            pageUrl = stream.pageUrl,
            art = pageImages[pathOf(stream.pageUrl)],
            durationMs = ((stream.info?.durationSec ?: 0.0) * 1000).toLong(),
        )
    }

    fun localItem(video: LocalVideo) = QueueItem(
        CastItem(video.name.substringBeforeLast('.'), CastItem.Source.Local(video.uri, video.name), video.mimeType),
        historyKey = "local:${video.uri}",
        durationMs = video.durationMs,
    )

    fun historyItem(e: WatchEntry): QueueItem? = QueueItem.of(
        SavedItem(e.key, e.title, e.localUri, e.localName, e.mimeType, e.pageUrl, e.streamUrl, e.headers, e.isLive, e.art, e.durationMs, e.foundAt),
    )

    fun playlistItems(list: SavedPlaylist): List<QueueItem> = list.items.mapNotNull { QueueItem.of(it, playlistId = list.id) }

    private suspend fun describe(uri: Uri): LocalVideo {
        val ctx = getApplication<Application>()
        val info = ctx.queryUriInfo(uri)
        phoneVideos.match(info.name, info.size)?.let { return it }
        val mime = ctx.contentResolver.getType(uri)?.takeIf { it.startsWith("video/") || "mpegurl" in it }
            ?: MediaTypes.guessVideoMime(info.name)
            ?: MediaTypes.MP4
        return LocalVideo(uri, info.name, info.size, mime)
    }

    /** Files picked or shared: in episode order, whatever order they were tapped in. */
    fun withFiles(uris: List<Uri>, use: (List<QueueItem>) -> Unit) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val resolver = getApplication<Application>().contentResolver
            val readable = withContext(Dispatchers.IO) { uris.filter { uri -> runCatching { resolver.openFileDescriptor(uri, "r")!!.close() }.isSuccess } }
            if (readable.size < uris.size) say(if (uris.size == 1) "Rouge isn't allowed to open that file. Pick it in Library instead." else "${uris.size - readable.size} files couldn't be opened.")
            if (readable.isNotEmpty()) use(inOrder(readable.map { describe(it) }).map(::localItem))
        }
    }

    fun inOrder(videos: List<LocalVideo>) = videos.sortedWith(compareBy(NaturalOrder) { it.name })

    /** False for a file that another app lent us for now: it would be gone from a playlist tomorrow. */
    fun isLasting(entry: QueueItem): Boolean {
        val uri = entry.localUri ?: return true
        if (uri.authority == MediaStore.AUTHORITY && phoneVideos.allowed) return true
        return getApplication<Application>().contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
    }

    private var warnedAboutBand = false
    private fun warnAboutBand() {
        val freq = Network.wifiFrequencyMhz(getApplication())
        if (!warnedAboutBand && freq != null && freq < 3000) {
            warnedAboutBand = true
            say("Your phone is on 2.4 GHz Wi-Fi. Large files may stutter; 5 GHz or hotspot is faster.")
        }
    }

    // ---------------------------------------------------------------- playing

    private val _castProgress = MutableStateFlow<String?>(null)
    /** "Starting on TV…", shown until the TV actually plays (or fails). */
    val castProgress: StateFlow<String?> = _castProgress.asStateFlow()
    private var progressJob: Job? = null
    private var sending = false

    /** Fired after a web video starts on the TV, so the page's own player can be paused. */
    private val _pausePage = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val pausePage: SharedFlow<Unit> = _pausePage.asSharedFlow()

    /** Waiting for a TV; sent as soon as one connects. */
    private var pending: Pair<QueueItem, () -> Unit>? = null
    /** Entries whose page was already opened again, so a dead page is not tried for ever. */
    private val refound = HashSet<Long>()

    init {
        phoneVideos.refresh()
        viewModelScope.launch {
            combine(companion.connected, chromecast.sessionActive) { a, b -> a || b }.collect { ready ->
                val (entry, onStarted) = pending ?: return@collect
                if (!ready) return@collect
                pending = null
                send(entry, onStarted)
            }
        }
        viewModelScope.launch {
            var before = PlaybackState.IDLE
            router.status.collect { s ->
                // An error that was already on the TV when Rouge opened is old news.
                val failed = s.state == PlaybackState.ERROR && before != PlaybackState.ERROR && (before != PlaybackState.IDLE || _castProgress.value != null)
                before = s.state
                if (failed) onFailed(s.error)
            }
        }
    }

    /** An old link that no longer works is looked up again on its page, once. */
    private fun onFailed(error: String?) {
        val entry = session.current.value ?: return
        val old = System.currentTimeMillis() - entry.foundAt > 10 * 60_000
        if (entry.item.source is CastItem.Source.Web && entry.pageUrl != null && old && refound.add(entry.id)) {
            session.cancelCountdown()
            openPageFor(entry.startingAt(session.resumePointFor(entry.historyKey) ?: 0)) {}
        } else {
            say(error ?: "The TV couldn't play this video.")
        }
    }

    /** Plays [entry] now, from where it was left unless [fromStart]. */
    fun play(entry: QueueItem, fromStart: Boolean = false, onStarted: () -> Unit = {}) {
        val at = if (fromStart || entry.item.isLive) 0L else session.resumePointFor(entry.historyKey) ?: 0L
        val ready = entry.copy(item = entry.item.copy(startPositionMs = at, subtitle = entry.item.subtitle ?: subtitlesFor[entry.historyKey]))
        if (entry.localUri != null) warnAboutBand()
        val web = entry.item.source as? CastItem.Source.Web
        if (web != null && entry.pageUrl != null && LinkAge.isOld(web.url, entry.foundAt, System.currentTimeMillis())) {
            refound += entry.id
            openPageFor(ready, onStarted)
        } else {
            send(ready, onStarted)
        }
        if (at > 0) say("Carrying on from ${formatTime(at)}", "Start over") { router.control(ControlAction.SEEK, 0) }
    }

    /** Plays the first and queues the others in front. */
    fun playAll(items: List<QueueItem>) {
        val first = items.firstOrNull() ?: return
        play(first) { if (items.size > 1) session.enqueue(items.drop(1), next = true) }
    }

    /** [index] null carries on with the episode you reached. The rest of the list becomes the queue. */
    fun playPlaylist(id: String, index: Int? = null) {
        val list = library.playlist(id) ?: return
        val items = playlistItems(list)
        val at = index ?: Series.nextIndex(items.map { it.historyKey }) { library.marks.value[it] }
        play(items.getOrNull(at) ?: return) { session.queueRest(items, at) }
    }

    private fun openPageFor(entry: QueueItem, onStarted: () -> Unit) {
        val url = (entry.item.source as? CastItem.Source.Web)?.url
        refind = Refind(entry, url?.let(::pathOf), System.currentTimeMillis() + 90_000, onStarted)
        say("Getting a new link from the page. If nothing happens, press play there.")
        loadInBrowser(entry.pageUrl ?: return, newTab = true)
    }

    private fun send(entry: QueueItem, onStarted: () -> Unit) {
        if (sending) return
        sending = true
        progressJob?.cancel()
        _castProgress.value = "Connecting to your TV…"
        viewModelScope.launch {
            try {
                // Give a freshly opened app a moment to reconnect to the remembered TV.
                if (!router.canCast && discovery.selected.value != null) withTimeoutOrNull(2_500) { companion.connected.first { it } }
                when (val result = session.play(entry)) {
                    is CastResult.Started -> {
                        pending = null
                        onStarted()
                        if (entry.item.source is CastItem.Source.Web) _pausePage.tryEmit(Unit)
                        watchStartup(result.deviceName)
                    }
                    is CastResult.Failed -> {
                        _castProgress.value = null
                        waitForTv(entry, onStarted, result.message)
                    }
                    CastResult.NoDevice -> {
                        _castProgress.value = null
                        waitForTv(entry, onStarted, "No TV yet. This starts as soon as one connects.")
                    }
                }
            } finally {
                sending = false
            }
        }
    }

    private fun waitForTv(entry: QueueItem, onStarted: () -> Unit, why: String) {
        pending = entry to onStarted
        say(why, "Choose TV") { show(Sheet.Tvs) }
    }

    /** Keeps "Starting on <TV>…" visible until the TV reports playback. */
    private fun watchStartup(deviceName: String) {
        _castProgress.value = "Starting on $deviceName…"
        progressJob = viewModelScope.launch {
            delay(300) // the TV still reports the video before this one
            val settled = withTimeoutOrNull(20_000) {
                router.status.first { it.state == PlaybackState.PLAYING || it.state == PlaybackState.PAUSED || it.state == PlaybackState.ERROR }
            }
            _castProgress.value = null
            if (settled == null) say(router.status.value.error ?: "The TV is taking a long time to start this video.")
        }
    }

    fun setVolume(percent: Int) = router.control(ControlAction.VOLUME, percent.toLong())

    /** The TV app can be told a level; an older one only "up" and "down". */
    fun canSetVolume(): Boolean = router.target.value == CastTarget.CHROMECAST || (companion.tvProtocolVersion.value ?: 0) >= Protocol.VERSION_PLAYLISTS

    // ---------------------------------------------------------------- queue

    fun enqueue(items: List<QueueItem>, next: Boolean = false) {
        if (items.isEmpty()) return
        val before = session.queue.value
        val fresh = items.map { it.copy(id = QueueItem.newId(), playlistId = null, item = it.item.copy(subtitle = it.item.subtitle ?: subtitlesFor[it.historyKey])) }
        session.enqueue(fresh, next)
        val text = when {
            items.size > 1 && next -> "${items.size} videos play next"
            items.size > 1 -> "${items.size} videos added to the queue"
            next -> "Plays next"
            else -> "Added to the queue"
        }
        if (router.target.value == CastTarget.NONE) say(text, "Play") { startQueue() } else say(text, "Undo") { session.restore(before) }
    }

    fun startQueue() {
        session.queue.value.firstOrNull()?.let { play(it) }
    }

    /** Plays one that is waiting; the ones before it stay. */
    fun playQueued(entry: QueueItem) = play(entry)

    fun removeQueued(entry: QueueItem) {
        val before = session.queue.value
        session.remove(entry.id)
        say("Removed from the queue", "Undo") { session.restore(before) }
    }

    fun clearQueue() {
        val before = session.queue.value
        session.clearQueue()
        say("Queue cleared", "Undo") { session.restore(before) }
    }

    // ---------------------------------------------------------------- playlists

    fun createPlaylist(name: String, items: List<QueueItem>): String {
        val id = UUID.randomUUID().toString()
        library.putPlaylist(SavedPlaylist(id, name.trim().ifBlank { "Playlist" }, merged(emptyList(), items)))
        say("“${name.trim()}” is ready", "Open") { open(Page.Playlist(id)) }
        return id
    }

    fun addToPlaylist(id: String, items: List<QueueItem>) {
        val list = library.playlist(id) ?: return
        val all = merged(list.items, items)
        library.putPlaylist(list.copy(items = all))
        val added = all.size - list.items.size
        say(if (added == 0) "Already in “${list.name}”" else if (added == 1) "Added to “${list.name}”" else "$added added to “${list.name}”", "Open") { open(Page.Playlist(id)) }
    }

    /** Videos are told apart by page, so a second one from the same page gets a name of its own. */
    private fun merged(old: List<SavedItem>, new: List<QueueItem>): List<SavedItem> {
        val out = old.toMutableList()
        for (entry in new) {
            val item = entry.toSaved().copy(id = 0, playlistId = null)
            val key = item.key ?: continue
            val path = item.streamUrl?.let(::pathOf)
            val same = out.firstOrNull { it.key == key }
            when {
                same == null -> out += item
                path == null || same.streamUrl?.let(::pathOf) == path -> Unit
                else -> {
                    val own = key + "#" + Integer.toHexString(path.hashCode())
                    if (out.none { it.key == own }) out += item.copy(key = own)
                }
            }
        }
        return out
    }

    fun renamePlaylist(id: String, name: String) {
        library.playlist(id)?.let { if (name.isNotBlank()) library.putPlaylist(it.copy(name = name.trim())) }
    }

    fun movePlaylistItem(id: String, from: Int, to: Int) {
        library.playlist(id)?.let { library.putPlaylist(it.copy(items = Series.moved(it.items, from, to))) }
    }

    fun removeFromPlaylist(id: String, index: Int) {
        val list = library.playlist(id) ?: return
        library.putPlaylist(list.copy(items = list.items.filterIndexed { i, _ -> i != index }))
        say("Removed from “${list.name}”", "Undo") { library.putPlaylist(list) }
    }

    fun sortPlaylist(id: String) {
        library.playlist(id)?.let { list -> library.putPlaylist(list.copy(items = list.items.sortedWith(compareBy(NaturalOrder) { it.localName ?: it.title }))) }
    }

    fun deletePlaylist(id: String) {
        val list = library.playlist(id) ?: return
        _pages.value = _pages.value.filterNot { it == Page.Playlist(id) }
        library.removePlaylist(id)
        say("“${list.name}” deleted", "Undo") { library.putPlaylist(list) }
    }

    /** Starts the series over. */
    fun forgetProgress(id: String) {
        val playlist = library.playlist(id) ?: return
        val keys = playlist.items.mapNotNull { it.key }
        library.unmark(keys)
        keys.forEach { key -> library.watchEntry(key)?.let { library.upsertWatch(it.copy(positionMs = 0)) } }
        library.putPlaylist(playlist) // the TV gets told
        say("Starts from the first episode again")
    }

    // ---------------------------------------------------------------- history

    fun rename(pageUrl: String, name: String) {
        if (name.isBlank()) return
        library.rename(pageUrl, name)
        session.retitle { library.titled(it.title, it.pageUrl) }
        val series = Shows.of(pageUrl) != null
        say(if (series) "Every episode is now called “${name.trim()}”" else "Now called “${name.trim()}”")
    }

    fun clearWatched() {
        val past = library.forget()
        say("History cleared", "Undo") { library.restore(past) }
    }

    fun clearPages() {
        val before = library.history.value
        library.setHistory(emptyList())
        say("Pages cleared", "Undo") { library.setHistory((library.history.value + before).distinctBy { it.url }) }
    }

    fun removeFromHistory(key: String) {
        if (library.watchEntry(key) == null) return
        val past = library.forget(key)
        say("Removed", "Undo") { library.restore(past) }
    }

    // ---------------------------------------------------------------- subtitles

    /** Subtitles picked ahead for a video, by its key. */
    private val subtitlesFor = HashMap<String?, SubtitleSource>()
    /** The video subtitles are being looked for; null = what's on the TV. */
    private var subtitleTarget: QueueItem? = null

    fun setLocalSubtitle(uri: Uri) = applySubtitle(SubtitleSource.Local(uri, getApplication<Application>().queryUriInfo(uri).name))

    private fun applySubtitle(sub: SubtitleSource) {
        val target = subtitleTarget
        if (target != null && target.historyKey != session.current.value?.historyKey) {
            subtitlesFor[target.historyKey] = sub
            say("Subtitles are ready for “${target.title}”", "Play") { play(target) }
            return
        }
        if (session.current.value == null) return
        viewModelScope.launch {
            session.replayCurrent(sub)
            say("Subtitles: ${sub.label}")
        }
    }

    private val _subtitleSearch = MutableStateFlow<SubtitleSearchState?>(null)
    val subtitleSearch: StateFlow<SubtitleSearchState?> = _subtitleSearch.asStateFlow()
    private var searchJob: Job? = null
    /** Local file the search is for (enables exact hash matching). */
    private var searchFile: Uri? = null

    fun openSubtitleSearch(target: QueueItem? = null) {
        val entry = target ?: session.current.value
        subtitleTarget = target
        searchFile = entry?.localUri
        val name = (entry?.item?.source as? CastItem.Source.Local)?.name ?: entry?.title.orEmpty()
        _subtitleSearch.value = SubtitleSearchState(query = TitleCleaner.clean(name))
        _sheet.value = Sheet.FindSubtitles
        if (library.settings.value.openSubtitlesApiKey.isNotBlank()) searchSubtitles()
    }

    fun closeSubtitleSearch() {
        searchJob?.cancel()
        _subtitleSearch.value = null
    }

    fun setSubtitleQuery(q: String) {
        _subtitleSearch.value = _subtitleSearch.value?.copy(query = q)
    }

    fun searchSubtitles() {
        val state = _subtitleSearch.value ?: return
        searchJob?.cancel()
        _subtitleSearch.value = state.copy(loading = true, error = null)
        searchJob = viewModelScope.launch {
            try {
                val settings = library.settings.value
                val hash = searchFile?.let { subtitlesClient.hashOf(it) }?.first
                val episode = TitleCleaner.episodeOf(state.query)
                var results = subtitlesClient.search(settings, state.query, hash, episode?.first, episode?.second)
                if (results.isEmpty() && hash != null) results = subtitlesClient.search(settings, state.query, null, episode?.first, episode?.second)
                _subtitleSearch.value = _subtitleSearch.value?.copy(
                    loading = false,
                    results = results,
                    usedFileMatch = results.any { it.hashMatch },
                    error = if (results.isEmpty()) "No subtitles found. Try a shorter title." else null,
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                _subtitleSearch.value = _subtitleSearch.value?.copy(loading = false, error = t.message ?: "Search failed")
            }
        }
    }

    fun pickSubtitle(result: SubtitleResult) {
        val state = _subtitleSearch.value ?: return
        _subtitleSearch.value = state.copy(loading = true, error = null)
        viewModelScope.launch {
            try {
                val uri = subtitlesClient.download(library.settings.value, result)
                closeSheet()
                applySubtitle(SubtitleSource.Local(uri, "${result.language.uppercase()} · ${result.release.take(40)}"))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                _subtitleSearch.value = _subtitleSearch.value?.copy(loading = false, error = t.message ?: "Download failed")
            }
        }
    }

    // ---------------------------------------------------------------- shared by other apps

    fun handleIntent(intent: Intent?) {
        intent ?: return
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val stream = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                if (stream != null) return offerFiles(listOf(stream))
                val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
                val url = URL_REGEX.find(text)?.value ?: return loadInBrowser(text, newTab = true)
                handleUrl(url)
            }
            Intent.ACTION_SEND_MULTIPLE ->
                offerFiles(IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty())
            Intent.ACTION_VIEW -> {
                val data = intent.data ?: return
                when (data.scheme) {
                    "content", "file" -> offerFiles(listOf(data))
                    "http", "https" -> handleUrl(data.toString(), intent.type)
                }
            }
        }
    }

    /** What was shared can play now, or join the queue or a playlist. */
    private fun offerFiles(uris: List<Uri>) = withFiles(uris) { _sheet.value = Sheet.Actions(it, Origin.Shared) }

    private fun handleUrl(url: String, type: String? = null) {
        val mime = MediaTypes.guessVideoMime(url, type)
        if (mime != null && !MediaTypes.isSegment(url)) {
            // A direct video link: there is no page to look through.
            val title = HomeShelf.displayTitle(Uri.decode(url.substringBefore('?').substringAfterLast('/')).substringBeforeLast('.').ifBlank { url }, "Video")
            val entry = QueueItem(CastItem(title, CastItem.Source.Web(url, emptyMap()), mime), historyKey = "web:${url.substringBefore('?')}")
            _sheet.value = Sheet.Actions(listOf(entry), Origin.Shared)
        } else {
            loadInBrowser(url, newTab = true)
        }
    }

    // ---------------------------------------------------------------- settings

    val settings: StateFlow<AppSettings> get() = library.settings
    fun updateSettings(transform: (AppSettings) -> AppSettings) = library.updateSettings(transform)

    companion object {
        private val URL_REGEX = Regex("""https?://[^\s"'<>]+""")

        /** Started, but not to the end: what "Continue watching" shows. */
        fun isUnfinished(e: WatchEntry) = !e.isLive && ResumePolicy.resumeFrom(e.positionMs, e.durationMs, false) != null
    }
}
