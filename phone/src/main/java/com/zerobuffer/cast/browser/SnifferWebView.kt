package com.zerobuffer.cast.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Message
import android.util.Log
import android.os.SystemClock
import android.webkit.CookieManager
import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.zerobuffer.cast.protocol.MediaTypes
import com.zerobuffer.cast.protocol.PageNames
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicInteger

/**
 * In-app browser that finds video streams and subtitles on any page:
 * - a script injected into every frame (cross-origin iframes included) watches fetch/XHR/media
 *   elements and recognises manifests by content type or by their first bytes;
 * - every network request is also inspected natively (and via service workers) as a second net.
 * It also blocks ad domains, pop-ups, pop-unders and redirect hijacks.
 */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
class SnifferWebView(
    context: Context,
    private val adBlocker: AdBlocker,
    private val listener: Listener,
) : WebView(context) {

    interface Listener {
        /**
         * [manifestText]: the playlist the page itself downloaded (never fetched again by us).
         * [trusted]: headers were reconstructed from the frame that made the request (more exact than the native hook's).
         */
        fun onVideoFound(
            url: String,
            mimeHint: String?,
            headers: Map<String, String>,
            pageTitle: String,
            pageUrl: String,
            manifestText: String? = null,
            trusted: Boolean = false,
        )
        fun onSubtitleFound(url: String, headers: Map<String, String>)
        fun onPageChanged(url: String, title: String, canGoBack: Boolean)
        fun onProgress(percent: Int)
        fun onBlockedCountChanged(count: Int)
        fun onPageStarted(url: String) {}
        fun onPageFinished(url: String, title: String) {}
        /** A redirect to another site was blocked; the UI can offer "Open anyway". */
        fun onRedirectBlocked(url: String) {}
        /** The picture the page uses for itself when shared. */
        fun onPageImage(pageUrl: String, image: String) {}
        /** A page was committed to history (not called for redirect hops). */
        fun onHistoryEntry(url: String) {}

        /** The page's process is gone (a crash, or Android wanted the memory). This view is of no use any more. */
        fun onCrashed() {}
        /** The page couldn't be opened; [why] is a sentence for the screen. */
        fun onPageFailed(why: String) {}
    }

    /** Last link the user tapped / form they submitted, reported by the injected script. */
    @Volatile private var userNav: Pair<String, Long>? = null
    /** Until this time, server redirects (shortlinks, login hops) of an allowed navigation pass. */
    @Volatile private var redirectWindowUntil = 0L
    /** One-shot pass for "Open anyway". */
    @Volatile private var allowOnce: String? = null

    override fun loadUrl(url: String) {
        // Navigations the app starts itself (typed address, bookmark, shared link) may redirect anywhere.
        redirectWindowUntil = System.currentTimeMillis() + 8_000
        super.loadUrl(url)
    }

    /** Loads a URL the user explicitly allowed after it was blocked. */
    fun openAnyway(url: String) {
        allowOnce = url
        loadUrl(url)
    }

    /**
     * Main-frame navigation policy while the ad blocker is on:
     * - same site: always allowed;
     * - another site: only if the user tapped a link / submitted a form pointing there in the last few
     *   seconds, or it's a server redirect right after an allowed navigation.
     * Everything else is how pop-under scripts hijack a tap ("click play → land on a casino"): blocked.
     */
    private fun shouldBlockMainFrame(target: Uri, isRedirect: Boolean): Boolean {
        val url = target.toString()
        if (allowOnce == url) {
            allowOnce = null
            redirectWindowUntil = System.currentTimeMillis() + 8_000
            return false
        }
        val pageHost = Uri.parse(pageUrl).host
        if (!adBlocker.activeOn(pageHost)) return false
        if (adBlocker.isAd(target.host)) return true
        val currentSite = AdBlocker.siteOf(pageHost)
        val targetSite = AdBlocker.siteOf(target.host)
        if (currentSite.isEmpty() || targetSite == currentSite) return false
        val now = System.currentTimeMillis()
        if (isRedirect && now < redirectWindowUntil) return false
        val nav = userNav
        if (nav != null && now - nav.second < 4_000 && AdBlocker.siteOf(Uri.parse(nav.first).host) == targetSite) {
            userNav = null
            redirectWindowUntil = now + 8_000
            return false
        }
        return true
    }

    private val defaultUserAgent: String = settings.userAgentString
    @Volatile private var pageUrl: String = ""
    @Volatile private var pageTitle: String = ""
    /** The page on screen is only an error message. */
    private var failedUrl: String? = null
    private var failedAt = 0L

    fun retry() {
        failedUrl = null
        reload()
    }
    private val blocked = AtomicInteger(0)
    private var blockedPosted = 0

    // Declared before init {} on purpose: Kotlin initialises properties in order, and init uses these.
    /** Modern WebView: scripts run at document start in every frame. Older ones: top frame, injected on load. */
    private val modernInjection =
        WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
            WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
    private val snifferSource by lazy { asset("inject/sniffer.js") }
    private var adScript: ScriptHandler? = null
    private val adScriptSource by lazy { asset("inject/adblock.js") }

    var desktopMode: Boolean = false
        set(value) {
            field = value
            settings.userAgentString = if (value) DESKTOP_UA else defaultUserAgent
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = value
            reload()
        }

    init {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = true
        settings.setSupportMultipleWindows(true) // so window.open() reaches onCreateWindow, where we refuse it
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

        webViewClient = Client()
        webChromeClient = Chrome()
        installServiceWorkerHook(this)
        installScripts()
    }

    private val userAgent: String get() = if (desktopMode) DESKTOP_UA else defaultUserAgent


    private fun installScripts() {
        if (modernInjection) {
            WebViewCompat.addWebMessageListener(this, "zbSniffer", setOf("*")) { _, message, _, _, _ ->
                message.data?.let(::onScriptMessage)
            }
            WebViewCompat.addDocumentStartJavaScript(this, snifferSource, setOf("*"))
            refreshAdScript()
        } else {
            Log.w(
                TAG,
                "Old WebView (listener=${WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)}, " +
                    "docStart=${WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)}): top frame only",
            )
            addJavascriptInterface(LegacyBridge(), "zbSniffer")
        }
    }

    /** Same `zbSniffer.postMessage(...)` API the script uses, for WebViews without message listeners. */
    private inner class LegacyBridge {
        @android.webkit.JavascriptInterface
        fun postMessage(data: String) {
            post { onScriptMessage(data) }
        }
    }

    private fun injectLegacy() {
        if (modernInjection) return
        evaluateJavascript(snifferSource, null)
        if (adBlocker.activeOn(Uri.parse(pageUrl).host)) evaluateJavascript(adScriptSource, null)
    }


    /**
     * (Re)installs the cosmetic ad script with the current on/off switch and per-site allowlist baked in,
     * because document-start scripts run before we could tell them anything per page.
     */
    fun refreshAdScript() {
        if (!modernInjection) return
        adScript?.remove()
        adScript = null
        if (!adBlocker.enabled.value) return
        val allowed = adBlocker.allowedSites.value.joinToString(",") { JSONObject.quote(it) }
        val guard = "var a=[$allowed];var o=location.ancestorOrigins;" +
            "var h=(o&&o.length)?new URL(o[o.length-1]).hostname:location.hostname;" +
            "if(a.indexOf(h.split('.').slice(-2).join('.'))>=0)return;"
        adScript = WebViewCompat.addDocumentStartJavaScript(this, "(function(){$guard\n$adScriptSource\n})();", setOf("*"))
    }

    private fun asset(path: String) = context.assets.open(path).bufferedReader().use { it.readText() }

    /** Messages from the injected sniffer (main thread). */
    private fun onScriptMessage(raw: String) {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val url = obj.optString("u").takeIf { it.startsWith("http") } ?: return
        val kind = obj.optString("k")
        val frameUrl = obj.optString("f")
        if (kind == "nav") {
            userNav = url to System.currentTimeMillis()
            return
        }
        val headers = headersFor(url, frameUrl.ifBlank { pageUrl })
        if (kind == "sub") {
            listener.onSubtitleFound(url, headers)
        } else {
            val mime = obj.optString("m").ifBlank { null } ?: MediaTypes.guessVideoMime(url) ?: return
            val text = obj.optString("t").ifBlank { null }
            listener.onVideoFound(url, mime, headers, pageTitle, pageUrl, text, trusted = frameUrl.startsWith("http"))
            probeSoon()
        }
    }

    fun pauseAllMedia() {
        evaluateJavascript("document.querySelectorAll('video,audio').forEach(function(m){try{m.pause()}catch(e){}})", null)
    }

    /** What the page calls itself, in every place it might say so. [PageNames] picks. */
    private fun probeTitle() {
        val asked = pageUrl
        val js = "(function(){var q=function(s){var e=document.querySelector(s);return (e&&e.content)||''};" +
            "var h='';document.querySelectorAll('h1,h2').forEach(function(e){if(!h&&e.offsetParent){var t=(e.innerText||'').trim();if(t.length>1&&t.length<120)h=t}});" +
            "var s=navigator.mediaSession&&navigator.mediaSession.metadata,v=document.querySelector('video[poster]');" +
            "var p=q('meta[property=\"og:image\"]')||q('meta[name=\"twitter:image\"]')||(v&&v.poster)||'';try{p=p&&new URL(p,location.href).href}catch(e){p=''}" +
            "return [p,q('meta[property=\"og:site_name\"]'),q('meta[property=\"og:title\"]'),q('meta[name=\"twitter:title\"]'),(s&&s.title)||'',document.title||'',h];})()"
        evaluateJavascript(js) { raw ->
            if (asked != pageUrl) return@evaluateJavascript // it has moved on
            val found = runCatching { JSONArray(raw) }.getOrNull() ?: return@evaluateJavascript
            found.optString(0).takeIf { it.startsWith("http") }?.let { listener.onPageImage(pageUrl, it) }
            val title = PageNames.best((2 until found.length()).map(found::optString), pageUrl, found.optString(1))
            if (title.isNotEmpty() && title != pageTitle) {
                pageTitle = title
                listener.onPageChanged(pageUrl, pageTitle, canGoBack())
            }
        }
    }

    private val probe = Runnable { probeTitle() }

    /** Pages that build themselves fill in their name a moment later, often only once the video is there. */
    private fun probeSoon() {
        removeCallbacks(probe)
        probeTitle()
        postDelayed(probe, 1_500)
    }

    /** Runs on a WebView background thread. Never touch the view here except via post(). */
    internal fun inspect(request: WebResourceRequest): WebResourceResponse? {
        val uri = request.url
        val url = uri.toString()
        if (!url.startsWith("http")) return null
        val pageHost = Uri.parse(pageUrl).host
        if (adBlocker.activeOn(pageHost) && uri.host != pageHost && adBlocker.isAd(uri.host)) {
            val n = blocked.incrementAndGet()
            post { if (n != blockedPosted) { blockedPosted = n; listener.onBlockedCountChanged(n) } }
            return emptyResponse()
        }

        val lower = url.lowercase()
        val subtitleMime = MediaTypes.guessSubtitleMime(url)
        val videoHint = when {
            lower.contains(".m3u8") -> MediaTypes.HLS
            lower.contains(".mpd") -> MediaTypes.DASH
            else -> MediaTypes.guessVideoMime(url)
        }
        val accept = request.requestHeaders.entries.firstOrNull { it.key.equals("Accept", true) }?.value.orEmpty()
        if (subtitleMime != null) {
            val headers = headersFor(url, request.requestHeaders)
            post { listener.onSubtitleFound(url, headers) }
        } else if (videoHint != null || accept.startsWith("video/")) {
            val headers = headersFor(url, request.requestHeaders)
            val title = pageTitle
            val page = pageUrl
            post {
                listener.onVideoFound(url, videoHint, headers, title, page)
                probeSoon()
            }
        }
        return null
    }

    private fun headersFor(url: String, requestHeaders: Map<String, String>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for ((k, v) in requestHeaders) {
            when (k.lowercase()) {
                "referer" -> out["Referer"] = v
                "origin" -> out["Origin"] = v
            }
        }
        // Only what the browser really sent: an invented Referer (e.g. the top page instead of the
        // embedded player) gets rejected by streaming servers that would accept none at all.
        out["User-Agent"] = userAgent
        runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()?.takeIf { it.isNotBlank() }?.let { out["Cookie"] = it }
        return out
    }

    /**
     * Headers for URLs reported by the injected script, following the browser's default referrer policy
     * (strict-origin-when-cross-origin): same-origin requests send the full frame URL; cross-origin
     * requests (the usual player → CDN case) send only the frame's origin, plus an Origin header (XHR/fetch).
     */
    private fun headersFor(url: String, frameUrl: String): Map<String, String> {
        val h = HashMap<String, String>()
        if (frameUrl.startsWith("http")) {
            val frame = Uri.parse(frameUrl)
            val target = Uri.parse(url)
            val frameOrigin = "${frame.scheme}://${frame.host}${if (frame.port > 0) ":${frame.port}" else ""}"
            val sameOrigin = frame.scheme == target.scheme && frame.host == target.host && frame.port == target.port
            if (sameOrigin) {
                h["Referer"] = frameUrl.substringBefore('#')
            } else {
                h["Referer"] = "$frameOrigin/"
                h["Origin"] = frameOrigin
            }
        }
        return headersFor(url, h)
    }

    private inner class Client : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? = inspect(request)

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val target = request.url
            val scheme = target.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return true // intent://, market://, app deep links from ads
            if (!request.isForMainFrame) return false
            if (shouldBlockMainFrame(target, request.isRedirect)) {
                Log.i(TAG, "Blocked redirect to ${target.host}")
                val n = blocked.incrementAndGet()
                blockedPosted = n
                listener.onBlockedCountChanged(n)
                listener.onRedirectBlocked(target.toString())
                return true
            }
            return false
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            pageUrl = url
            pageTitle = ""
            // The error page announces itself like any other page, right before or after the error.
            if (url != failedUrl || SystemClock.elapsedRealtime() - failedAt > 1500) failedUrl = null
            blocked.set(0)
            blockedPosted = 0
            listener.onBlockedCountChanged(0)
            if (failedUrl == null) listener.onPageStarted(url)
            listener.onPageChanged(url, view.title.orEmpty(), view.canGoBack())
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
            if (!request.isForMainFrame) return
            failedUrl = request.url.toString()
            failedAt = SystemClock.elapsedRealtime()
            listener.onPageFailed(
                when (error.errorCode) {
                    ERROR_HOST_LOOKUP -> "Check the address, or whether your phone is online."
                    ERROR_TIMEOUT -> "The site took too long to answer."
                    ERROR_CONNECT, ERROR_IO -> "The site isn't answering right now."
                    ERROR_FAILED_SSL_HANDSHAKE -> "Its connection isn't safe, so Rouge didn't open it."
                    else -> "Something went wrong on the way there."
                },
            )
        }

        override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
            Log.w(TAG, "The page's process is gone, crashed=${detail.didCrash()}")
            post { listener.onCrashed() }
            return true // without this Android closes the whole app
        }

        override fun onPageCommitVisible(view: WebView, url: String) = injectLegacy()

        override fun onPageFinished(view: WebView, url: String) {
            injectLegacy()
            pageUrl = url
            if (pageTitle.isBlank()) pageTitle = view.title.orEmpty()
            listener.onPageChanged(url, pageTitle, view.canGoBack())
            if (failedUrl != null) return // never opened: not a page you visited
            listener.onPageFinished(url, pageTitle)
            probeSoon()
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            // A page that swaps its content without loading: the name it had belongs to the video before.
            val moved = !isReload && url.substringBefore('#') != pageUrl.substringBefore('#')
            pageUrl = url
            if (moved) pageTitle = ""
            if (!isReload) listener.onHistoryEntry(url)
            listener.onPageChanged(url, pageTitle.ifBlank { view.title.orEmpty() }, view.canGoBack())
            if (moved) probeSoon()
        }
    }

    private inner class Chrome : WebChromeClient() {
        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
            Log.i(TAG, "Blocked pop-up window")
            return false
        }

        override fun onReceivedTitle(view: WebView, title: String?) {
            if (pageTitle.isBlank()) pageTitle = title.orEmpty()
            listener.onPageChanged(view.url.orEmpty(), pageTitle.ifBlank { title.orEmpty() }, view.canGoBack())
        }

        override fun onProgressChanged(view: WebView, newProgress: Int) = listener.onProgress(newProgress)

        override fun onConsoleMessage(message: android.webkit.ConsoleMessage): Boolean {
            if (message.messageLevel() == android.webkit.ConsoleMessage.MessageLevel.ERROR) {
                Log.d(TAG, "console: ${message.message()} @${message.sourceId()}:${message.lineNumber()}")
            }
            return true
        }
    }

    companion object {
        /** Cookies can change after a stream was found (players set tokens late): read them again right before casting. */
        fun withFreshCookies(url: String, headers: Map<String, String>): Map<String, String> {
            val cookie = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
            return if (cookie.isNullOrBlank()) headers else headers + ("Cookie" to cookie)
        }

        private const val TAG = "ZbSniffer"
        private const val DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
        private fun emptyResponse() = WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
        private var active: WeakReference<SnifferWebView>? = null
        private var swInstalled = false

        /** Service workers fetch outside the page; route them through the active sniffer too. */
        fun setActive(view: SnifferWebView) {
            active = WeakReference(view)
        }

        private fun installServiceWorkerHook(view: SnifferWebView) {
            active = WeakReference(view)
            if (swInstalled) return
            swInstalled = true
            runCatching {
                ServiceWorkerController.getInstance().setServiceWorkerClient(object : ServiceWorkerClient() {
                    override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? =
                        active?.get()?.inspect(request)
                })
            }
        }
    }
}
