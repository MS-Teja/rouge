package com.zerobuffer.cast.ui

import android.net.Uri
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zerobuffer.cast.browser.AdBlocker
import com.zerobuffer.cast.data.*
import com.zerobuffer.cast.data.VisitedPage
import com.zerobuffer.cast.playback.QueueItem
import com.zerobuffer.cast.protocol.*
import com.zerobuffer.cast.protocol.PageNames
import com.zerobuffer.cast.tv.CastTarget
import com.zerobuffer.cast.util.formatTime
import kotlinx.coroutines.launch

private enum class BrowserSheet { MENU, TABS, HISTORY }

@Composable
fun BrowserScreen(vm: MainViewModel, tabs: BrowserTabsState) {
    val tab = tabs.current
    val page = tab.page
    val videos by vm.videos.collectAsStateWithLifecycle()
    val bookmarks by vm.library.bookmarks.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val pageFocus = remember { FocusRequester() }
    // Only clearing the focus can hand it straight back to the address field.
    val leaveField: () -> Unit = {
        if (runCatching { pageFocus.requestFocus() }.isFailure) focus.clearFocus()
        keyboard?.hide()
    }
    var editing by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf(TextFieldValue()) }
    var sheet by remember { mutableStateOf<BrowserSheet?>(null) }
    // The tap that opened the field also put its cursor somewhere, in the short name. Typing should replace the whole address.
    LaunchedEffect(editing) {
        if (!editing) return@LaunchedEffect
        kotlinx.coroutines.delay(80)
        val url = if (tab.isStartPage) "" else page.url
        input = TextFieldValue(url, TextRange(0, url.length))
    }
    var finding by remember { mutableStateOf(false) }

    // Back: previous page, then the tab this one was opened from, then the start of the app.
    // Never silently "close" the page you're on.
    BackHandler {
        when {
            editing -> leaveField()
            tab.goBack() -> Unit
            tab.parentId != null && tabs.tabs.any { it.id == tab.parentId } -> tabs.close(tab.id)
            else -> vm.setTab(AppTab.WATCH)
        }
    }

    Column(Modifier.fillMaxSize().padding(bottom = LocalBottom.current).then(if (LocalBottom.current == 0.dp) Modifier.imePadding() else Modifier)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!tab.isStartPage && !editing) BareButton(Glyph.Back, "Back", enabled = tab.canGoBack) { tab.goBack() } else Spacer(Modifier.width(10.dp))
            Row(Modifier.weight(1f).height(48.dp).clip(CircleShape).background(Ink.Card).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicTextField(
                    if (editing) input else TextFieldValue(if (tab.isStartPage) "" else hostOf(page.url)), { input = it },
                    Modifier.weight(1f).onFocusChanged {
                        if (it.isFocused && !editing) {
                            val url = if (tab.isStartPage) "" else page.url
                            input = TextFieldValue(url, TextRange(0, url.length))
                        }
                        editing = it.isFocused
                    },
                    textStyle = Type.Row.copy(color = Ink.Bone), singleLine = true, cursorBrush = SolidColor(Ink.Red),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions {
                        vm.loadInBrowser(input.text)
                        leaveField()
                    },
                ) { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if ((editing && input.text.isEmpty()) || (!editing && tab.isStartPage)) Text("Search or type a website", style = Type.Row, color = Ink.Faint, maxLines = 1)
                        inner()
                    }
                }
                when {
                    editing -> BareButton(Glyph.Close, "Clear", size = 18.dp, tint = Ink.Soft) { if (input.text.isEmpty()) leaveField() else input = TextFieldValue() }
                    !tab.isStartPage -> Shield(vm, page.url)
                }
            }
            if (!editing) {
                Box(Modifier.size(48.dp).press(shrink = 0.86f) { sheet = BrowserSheet.TABS }.semantics { contentDescription = "Tabs, ${tabs.tabs.size} open" }, contentAlignment = Alignment.Center) {
                    Box(Modifier.size(25.dp).border(1.8.dp, Ink.Bone, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) { Text("${tabs.tabs.size}", style = Type.Small, color = Ink.Bone) }
                }
                BareButton(Glyph.More, "More") { sheet = BrowserSheet.MENU }
            } else {
                Spacer(Modifier.width(10.dp))
            }
        }
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            if (!tab.isStartPage && page.progress in 0..99) Box(Modifier.fillMaxHeight().fillMaxWidth(page.progress.coerceAtLeast(6) / 100f).background(Ink.Red))
        }
        if (finding && !tab.isStartPage) FindBar(tab) { finding = false }

        // Clipped: a WebView without a page yet paints its background over everything around it.
        Box(Modifier.fillMaxWidth().weight(1f).clipToBounds().focusRequester(pageFocus).focusable()) {
            if (tab.isStartPage) {
                StartPage(vm, bookmarks) { sheet = BrowserSheet.HISTORY }
            } else {
                val webView = tab.ensureWebView()
                // key(): a different tab means a different WebView instance.
                key(tab.id, tab.generation) {
                    AndroidView(modifier = Modifier.fillMaxSize().clipToBounds(), factory = {
                        (webView.parent as? ViewGroup)?.removeView(webView)
                        webView
                    })
                }
                tab.failure?.let { why ->
                    // Over the page, which would show Android's own white error text.
                    Box(Modifier.fillMaxSize().background(Ink.Black).pointerInput(Unit) { detectTapGestures { } }, contentAlignment = Alignment.Center) {
                        EmptyState(Glyph.Browse, "This page didn't open", why) {
                            Pill(if (tab.retrying) "Trying…" else "Try again", icon = Glyph.Refresh, main = true, enabled = !tab.retrying) { tab.retry() }
                        }
                    }
                }
            }
            androidx.compose.animation.AnimatedVisibility(
                videos.isNotEmpty() && !tab.isStartPage && !editing, Modifier.align(Alignment.BottomCenter),
                enter = slideInVertically(spring(dampingRatio = 0.75f, stiffness = 380f)) { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut(),
            ) { videos.firstOrNull()?.let { FoundBar(vm, it, videos.size) } }
        }
    }

    val done = { sheet = null }
    when (sheet) {
        BrowserSheet.MENU -> MenuSheet(vm, tab, bookmarks.any { it.url == page.url }, onNewTab = { tabs.newTab() }, onFind = { finding = true }, onHistory = { sheet = BrowserSheet.HISTORY }, onDismiss = done)
        BrowserSheet.TABS -> TabsSheet(tabs, done)
        BrowserSheet.HISTORY -> PagesSheet(vm, done)
        null -> Unit
    }
}

/** The page has a video: play it, or put it in the queue with one tap. */
@Composable
private fun FoundBar(vm: MainViewModel, best: DetectedStream, count: Int) {
    val haptic = LocalHapticFeedback.current
    Row(
        Modifier.padding(10.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Ink.Sheet).border(1.dp, Ink.Hair, RoundedCornerShape(28.dp)).padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).press(label = "Show all videos on this page", shrink = 0.98f) { vm.show(Sheet.Found) }.padding(vertical = 4.dp)) {
            Text(best.pageTitle.ifBlank { "Video" }, style = Type.Row, color = Ink.Bone, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(joined(best.summary(), if (count > 1) "$count videos" else null), style = Type.Small, color = Ink.Soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(10.dp))
        Row(
            Modifier.height(48.dp).press {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                vm.enqueue(listOf(vm.webItem(best)))
            }.semantics { contentDescription = "Add to queue" }.clip(CircleShape).background(Ink.Raised).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Glyph.Plus, null, Modifier.size(20.dp), tint = Ink.Bone)
            Text("Queue", Modifier.padding(start = 6.dp), style = Type.Button, color = Ink.Bone)
        }
        Spacer(Modifier.width(8.dp))
        Row(Modifier.height(48.dp).press { vm.play(vm.webItem(best)) }.clip(CircleShape).background(Ink.Bone).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Glyph.PlayFull, null, Modifier.size(20.dp), tint = Ink.Black)
            Text("Play", Modifier.padding(start = 6.dp), style = Type.Button, color = Ink.Black)
        }
    }
}

/** Ads are blocked here, or not: one tap changes it for this site. */
@Composable
private fun Shield(vm: MainViewModel, url: String) {
    val count by vm.blockedCount.collectAsStateWithLifecycle()
    val allowed by vm.adBlocker.allowedSites.collectAsStateWithLifecycle()
    val enabled by vm.adBlocker.enabled.collectAsStateWithLifecycle()
    val site = AdBlocker.siteOf(Uri.parse(url).host)
    val on = enabled && site !in allowed
    Row(
        Modifier.height(48.dp).widthIn(min = 48.dp).press(enabled = enabled && site.isNotEmpty(), shrink = 0.9f) { vm.setAdBlockOnSite(site, blockAds = !on) }
            .semantics { contentDescription = if (on) "Ads are blocked, $count so far. Tap to allow them on this site" else "Ads are allowed here. Tap to block them" }.padding(end = 14.dp, start = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End,
    ) {
        if (on && count > 0) Text(if (count > 99) "99+" else "$count", Modifier.padding(end = 4.dp), style = Type.Small, color = Ink.Soft)
        Icon(if (on) Glyph.ShieldOn else Glyph.Shield, null, Modifier.size(22.dp), tint = if (on) Ink.RedText else Ink.Faint)
    }
}

@Composable
private fun MenuSheet(vm: MainViewModel, tab: BrowserTab, bookmarked: Boolean, onNewTab: () -> Unit, onFind: () -> Unit, onHistory: () -> Unit, onDismiss: () -> Unit) {
    fun act(what: () -> Unit) {
        onDismiss()
        what()
    }
    SheetFrame(onDismiss) {
        if (!tab.isStartPage) {
            ActionRow(if (bookmarked) "Remove from favourites" else "Add to favourites", if (bookmarked) Glyph.StarFull else Glyph.Star) { act { vm.library.toggleBookmark(tab.page.url, tab.displayTitle) } }
            ActionRow("Reload", Glyph.Reload) { act { tab.webView?.reload() } }
            if (tab.webView?.canGoForward() == true) ActionRow("Forward", Glyph.Forward) { act { tab.webView?.goForward() } }
            ActionRow("Find on page", Glyph.Search) { act(onFind) }
            ActionRow("Desktop site", Glyph.Desktop, chosen = tab.desktopMode) { act { tab.toggleDesktop() } }
        }
        ActionRow("New tab", Glyph.Plus) { act(onNewTab) }
        ActionRow("Pages you visited", Glyph.History, onClick = onHistory)
    }
}

@Composable
private fun FindBar(tab: BrowserTab, onClose: () -> Unit) {
    var query by remember { mutableStateOf(TextFieldValue()) }
    var matches by remember { mutableIntStateOf(0) }
    var active by remember { mutableIntStateOf(0) }
    val webView = tab.webView ?: return
    LaunchedEffect(webView) {
        webView.setFindListener { ordinal, count, _ ->
            active = if (count == 0) 0 else ordinal + 1
            matches = count
        }
    }
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 2.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Field(query, {
            query = it
            webView.findAllAsync(it.text)
        }, "Find on page", Modifier.weight(1f), fill = Ink.Card)
        if (query.text.isNotEmpty()) Text("$active/$matches", Modifier.padding(start = 10.dp), style = Type.Small, color = Ink.Soft)
        BareButton(Glyph.Up, "Previous", size = 20.dp) { webView.findNext(false) }
        BareButton(Glyph.Down, "Next", size = 20.dp) { webView.findNext(true) }
        BareButton(Glyph.Close, "Close", size = 20.dp) {
            webView.clearMatches()
            onClose()
        }
    }
}

/** A new tab: your sites, then the pages you were on. */
@Composable
private fun StartPage(vm: MainViewModel, bookmarks: List<Bookmark>, onHistory: () -> Unit) {
    val history by vm.library.history.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf(false) }
    LazyVerticalGrid(GridCells.Adaptive(76.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(start = Margin, end = Margin, top = 8.dp, bottom = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Browse", Modifier.weight(1f), style = Type.Large, color = Ink.Bone)
                if (bookmarks.isNotEmpty()) WordButton(if (editing) "Done" else "Edit") { editing = !editing }
            }
        }
        items(bookmarks, key = { "b" + it.url }) { b ->
            Column(
                Modifier.animateItem().press(onLong = { editing = true }) { if (editing) vm.library.removeBookmark(b.url) else vm.loadInBrowser(b.url) }.semantics { if (editing) contentDescription = "Remove ${b.title}" },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box {
                    Box(Modifier.size(64.dp).clip(CircleShape).background(Ink.Card).border(1.dp, Ink.Hair, CircleShape), contentAlignment = Alignment.Center) {
                        Text(hostOf(b.url).firstOrNull()?.uppercase() ?: "?", style = Type.Title, color = Ink.Bone)
                    }
                    if (editing) Box(Modifier.align(Alignment.TopEnd).size(24.dp).clip(CircleShape).background(Ink.Red), contentAlignment = Alignment.Center) { Icon(Glyph.Minus, null, Modifier.size(16.dp), tint = Ink.Bone) }
                }
                Text(b.title, Modifier.padding(top = 7.dp), style = Type.Small, color = Ink.Bone, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text(
                "Open a website and start its video. Rouge finds it, and you can play it on the TV or add it to the queue. From another browser, use Share and choose Rouge.",
                Modifier.padding(top = 10.dp), style = Type.Body, color = Ink.Soft,
            )
        }
        if (history.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Pages you visited", Modifier.weight(1f), style = Type.Section, color = Ink.Bone)
                    WordButton("All", onClick = onHistory)
                }
            }
            items(history.take(8), key = { "h" + it.url }, span = { GridItemSpan(maxLineSpan) }) { v ->
                Column(Modifier.fillMaxWidth().press(shrink = 0.98f) { vm.loadInBrowser(v.url) }.padding(vertical = 2.dp)) {
                    Text(v.title, style = Type.Row, color = Ink.Bone, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(placeOf(v), style = Type.Small, color = Ink.Soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** The site, and the rest of the address when the title alone doesn't tell its pages apart. */
private fun placeOf(page: VisitedPage): String =
    if (PageNames.isSiteName(page.title, page.url)) page.url.substringAfter("://").removePrefix("www.").trimEnd('/') else hostOf(page.url)

@Composable
private fun TabsSheet(tabs: BrowserTabsState, onDismiss: () -> Unit) {
    SheetFrame(onDismiss, "Tabs") {
        tabs.tabs.forEach { t ->
            Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).press(shrink = 0.98f) {
                tabs.select(t.id)
                onDismiss()
            }.padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(if (t.id == tabs.currentId) Ink.Red else Color.Transparent))
                Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                    Text(t.displayTitle, style = Type.Row, color = Ink.Bone, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!t.isStartPage) Text(hostOf(t.page.url), style = Type.Small, color = Ink.Soft, maxLines = 1)
                }
                BareButton(Glyph.Close, "Close ${t.displayTitle}", size = 18.dp, tint = Ink.Soft) { tabs.close(t.id) }
            }
        }
        Pill("New tab", Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), Glyph.Plus) {
            tabs.newTab()
            onDismiss()
        }
    }
}

@Composable
private fun PagesSheet(vm: MainViewModel, onDismiss: () -> Unit) {
    val history by vm.library.history.collectAsStateWithLifecycle()
    var clearing by remember { mutableStateOf(false) }
    SheetFrame(onDismiss) {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Pages you visited", Modifier.weight(1f), style = Type.Section)
            if (history.isNotEmpty()) WordButton(if (clearing) "Tap again to clear all" else "Clear") {
                if (clearing) {
                    onDismiss()
                    vm.clearPages()
                }
                clearing = !clearing
            }
        }
        if (history.isEmpty()) Hint("Nothing yet.")
        LazyColumn {
            items(history, key = { it.url }) { v ->
                Row(Modifier.animateItem().fillMaxWidth().padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        ActionRow(v.title, detail = placeOf(v)) {
                            onDismiss()
                            vm.loadInBrowser(v.url)
                        }
                    }
                    BareButton(Glyph.Close, "Remove ${v.title}", size = 18.dp, tint = Ink.Soft) { vm.library.removeVisit(v.url) }
                }
            }
        }
    }
}
