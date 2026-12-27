package com.zerobuffer.cast.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.zerobuffer.cast.browser.SnifferWebView

/** Page state reported by a tab's WebView, observed by Compose. */
class BrowserPageState {
    var url by mutableStateOf("")
    var title by mutableStateOf("")
    var canGoBack by mutableStateOf(false)
    var progress by mutableIntStateOf(100)
}

/** One browser tab. The WebView is created on first navigation; until then the tab shows the start page. */
class BrowserTab(
    val id: Long,
    private val context: Context,
    private val vm: MainViewModel,
    /** Tab this one was opened from (shared link, history); Back on its first page returns there. */
    val parentId: Long? = null,
) {
    val page = BrowserPageState()

    /**
     * Our own record of main-frame pages, because many sites navigate with location.replace() or
     * rewrite history, leaving WebView with nothing to go back to.
     */
    private val visited = ArrayList<String>()
    var fallbackDepth by mutableIntStateOf(0)
        private set

    private fun recordVisit(url: String) {
        if (!url.startsWith("http") || visited.lastOrNull() == url) return
        visited += url
        if (visited.size > 50) visited.removeAt(0)
        fallbackDepth = visited.size
    }

    val canGoBack: Boolean get() = fallbackDepth > 1
    var isStartPage by mutableStateOf(true)
    var desktopMode by mutableStateOf(false)
        private set
    var webView: SnifferWebView? = null
        private set

    fun ensureWebView(): SnifferWebView = webView ?: SnifferWebView(context, vm.adBlocker, object : SnifferWebView.Listener {
        override fun onVideoFound(
            url: String,
            mimeHint: String?,
            headers: Map<String, String>,
            pageTitle: String,
            pageUrl: String,
            manifestText: String?,
            trusted: Boolean,
        ) = vm.onVideoFound(id, url, mimeHint, headers, pageTitle, pageUrl, manifestText, trusted)
        override fun onSubtitleFound(url: String, headers: Map<String, String>) = vm.onSubtitleFound(id, url, headers)
        override fun onHistoryEntry(url: String) = recordVisit(url)
        override fun onPageChanged(url: String, title: String, canGoBack: Boolean) {
            page.url = url
            page.title = title
            page.canGoBack = canGoBack
            vm.onPageTitle(id, url, title)
        }
        override fun onProgress(percent: Int) {
            page.progress = percent
        }
        override fun onBlockedCountChanged(count: Int) = vm.onBlockedCountChanged(id, count)
        override fun onPageStarted(url: String) {
            failure = null
            retrying = false
            vm.onPageStarted(id)
        }
        override fun onPageFailed(why: String) {
            failure = why
            retrying = false
            vm.onPageStarted(id) // what the page before it offered is gone
        }
        override fun onPageFinished(url: String, title: String) = vm.onPageFinished(url, title)
        override fun onRedirectBlocked(url: String) = vm.onRedirectBlocked(id, url)
        override fun onPageImage(pageUrl: String, image: String) = vm.onPageImage(pageUrl, image)
        override fun onCrashed() = revive()
    }).also {
        webView = it
        if (desktopMode) it.desktopMode = true
        SnifferWebView.setActive(it)
        lost?.let { url ->
            lost = null
            it.loadUrl(url)
        }
    }

    /** Why the page didn't open, or null when it did. */
    var failure by mutableStateOf<String?>(null)
        private set
    var retrying by mutableStateOf(false)
        private set

    fun retry() {
        retrying = true
        webView?.retry()
    }

    /** Counts the WebViews this tab has had, so that the screen takes the new one. */
    var generation by mutableIntStateOf(0)
        private set
    private var lost: String? = null
    private var crashedAt = 0L

    /** The page comes back when the tab is next on screen. One that crashes again right away doesn't get a third try. */
    private fun revive() {
        val now = android.os.SystemClock.elapsedRealtime()
        val again = crashedAt > 0 && now - crashedAt < 30_000
        crashedAt = now
        failure = null
        lost = page.url.takeIf { it.startsWith("http") && !again }
        destroy()
        if (lost == null) isStartPage = true
        page.progress = 100
        generation++
    }

    fun load(url: String) {
        isStartPage = false
        ensureWebView().loadUrl(url)
    }

    /**
     * Goes to the previous page; returns false when there is none (caller decides what Back does then).
     * Our visit list is the source of truth: WebView's own history can be emptied (location.replace) or
     * hold stale entries, so we only use its goBack() when it agrees with us (keeps scroll position).
     */
    fun goBack(): Boolean {
        val wv = webView ?: return false
        if (isStartPage || visited.size < 2) return false
        val previous = visited[visited.size - 2]
        visited.removeAt(visited.lastIndex)
        fallbackDepth = visited.size
        val list = wv.copyBackForwardList()
        val webPrevious = if (list.currentIndex > 0) list.getItemAtIndex(list.currentIndex - 1)?.url else null
        if (webPrevious == previous) wv.goBack() else wv.loadUrl(previous)
        return true
    }

    fun toggleDesktop() {
        desktopMode = !desktopMode
        webView?.desktopMode = desktopMode
    }

    /** The name the video gets, too: looked up or given by hand when the page only says which site it is. */
    val displayTitle: String get() = if (isStartPage) "New tab" else vm.library.titled(page.title, page.url).ifBlank { page.url }

    fun destroy() {
        webView?.let {
            (it.parent as? android.view.ViewGroup)?.removeView(it)
            it.destroy()
        }
        webView = null
    }
}

/** Up to [MAX_TABS] tabs, each with its own WebView kept alive. */
class BrowserTabsState(private val context: Context, private val vm: MainViewModel) {
    val tabs = mutableStateListOf<BrowserTab>()
    var currentId by mutableLongStateOf(-1L)
        private set
    private var nextId = 1L

    /** Nonce of the last [BrowserLoad] already handled. */
    var handledLoad: Long = -1L

    init {
        newTab()
    }

    val current: BrowserTab get() = tabs.firstOrNull { it.id == currentId } ?: tabs.first()

    fun newTab(url: String? = null, fromCurrent: Boolean = false): BrowserTab {
        if (tabs.size >= MAX_TABS) close(tabs.first { it.id != currentId }.id)
        val parent = if (fromCurrent) tabs.firstOrNull { it.id == currentId }?.id else null
        val tab = BrowserTab(nextId++, context, vm, parent)
        tabs += tab
        select(tab.id)
        url?.let(tab::load)
        return tab
    }

    fun select(id: Long) {
        tabs.forEach { if (it.id != id) it.webView?.onPause() }
        currentId = id
        current.webView?.let {
            it.onResume()
            SnifferWebView.setActive(it)
        }
        vm.setActiveTab(id)
    }

    fun close(id: Long) {
        val tab = tabs.firstOrNull { it.id == id } ?: return
        val index = tabs.indexOf(tab)
        tabs.remove(tab)
        tab.destroy()
        vm.onTabClosed(id)
        if (tabs.isEmpty()) {
            newTab()
        } else if (id == currentId) {
            val parent = tab.parentId?.let { p -> tabs.firstOrNull { it.id == p } }
            select(parent?.id ?: tabs[(index - 1).coerceAtLeast(0)].id)
        }
    }

    companion object {
        const val MAX_TABS = 5
    }
}
