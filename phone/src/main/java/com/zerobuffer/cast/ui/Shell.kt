package com.zerobuffer.cast.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zerobuffer.cast.data.*
import com.zerobuffer.cast.playback.QueueItem
import com.zerobuffer.cast.protocol.*
import com.zerobuffer.cast.tv.CastTarget
import com.zerobuffer.cast.util.formatTime
import kotlinx.coroutines.launch
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.Dp

/** How much of the bottom the tabs and the mini player cover. */
val LocalBottom = compositionLocalOf { 0.dp }

private val TabHeight = 60.dp
private val MiniHeight = 73.dp

/** The whole app: four tabs, pages that slide over them, the remote over everything. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Shell(vm: MainViewModel) {
    val context = LocalContext.current
    val tab by vm.tab.collectAsStateWithLifecycle()
    val pages by vm.pages.collectAsStateWithLifecycle()
    val target by vm.router.target.collectAsStateWithLifecycle()
    val starting by vm.castProgress.collectAsStateWithLifecycle()
    val nowPlaying by vm.nowPlaying.collectAsStateWithLifecycle()
    val load by vm.browserLoad.collectAsStateWithLifecycle()

    // Browser tabs live here so pages survive switching between the tabs of the app.
    val tabs = remember { BrowserTabsState(context, vm) }
    LaunchedEffect(load) {
        val l = load ?: return@LaunchedEffect
        if (tabs.handledLoad == l.nonce) return@LaunchedEffect
        tabs.handledLoad = l.nonce
        val cur = tabs.current
        if (l.newTab && !cur.isStartPage) tabs.newTab(l.url, fromCurrent = true) else cur.load(l.url)
    }
    LaunchedEffect(Unit) { vm.pausePage.collect { tabs.current.webView?.pauseAllMedia() } }

    // Re-arm the cosmetic ad script when the switch or the per-site list changes, and apply it now.
    val adAllowed by vm.adBlocker.allowedSites.collectAsStateWithLifecycle()
    val adEnabled by vm.adBlocker.enabled.collectAsStateWithLifecycle()
    var adConfig by remember { mutableStateOf<Pair<Set<String>, Boolean>?>(null) }
    LaunchedEffect(adAllowed, adEnabled) {
        val config = adAllowed to adEnabled
        if (adConfig != null && adConfig != config) {
            tabs.tabs.forEach { t -> t.webView?.refreshAdScript() }
            tabs.current.webView?.reload()
        }
        adConfig = config
    }

    var notice by remember { mutableStateOf<Notice?>(null) }
    LaunchedEffect(Unit) { vm.notices.collect { notice = it } }
    LaunchedEffect(Unit) {
        vm.blockedRedirects.collect { (tabId, url) ->
            notice = Notice("Stopped a jump to ${hostOf(url)}", "Open it") { tabs.tabs.firstOrNull { it.id == tabId }?.webView?.openAnyway(url) }
        }
    }
    LaunchedEffect(notice) {
        val n = notice ?: return@LaunchedEffect
        kotlinx.coroutines.delay(if (n.action != null || n.text.length > 50) 5_500 else 2_800)
        notice = null
    }

    val playing = target != CastTarget.NONE || starting != null
    // Between two videos the TV has nothing on for an instant. That is no reason to put the remote away.
    var on by remember { mutableStateOf(playing) }
    LaunchedEffect(playing) {
        if (!playing) kotlinx.coroutines.delay(1_200)
        on = playing
    }
    val typing = WindowInsets.isImeVisible
    val inset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bottom by animateDpAsState(if (typing) 0.dp else inset + TabHeight + if (on) MiniHeight else 0.dp, spring(stiffness = 500f), label = "bottom")

    BackHandler(tab != AppTab.WATCH && tab != AppTab.BROWSE) { vm.setTab(AppTab.WATCH) }

    CompositionLocalProvider(LocalBottom provides bottom) {
        Box(Modifier.fillMaxSize().background(Ink.Black)) {
            val saved = rememberSaveableStateHolder()
            AnimatedContent(tab, Modifier.fillMaxSize().statusBarsPadding(), transitionSpec = { fadeIn(tween(180, 40)) togetherWith fadeOut(tween(90)) }, label = "tab") { t ->
                saved.SaveableStateProvider(t) {
                    when (t) {
                        AppTab.WATCH -> WatchScreen(vm)
                        AppTab.BROWSE -> BrowserScreen(vm, tabs)
                        AppTab.LIBRARY -> LibraryScreen(vm)
                        AppTab.QUEUE -> QueueScreen(vm)
                    }
                }
            }
            BackHandler(pages.isNotEmpty(), vm::back)
            AnimatedContent(
                pages, Modifier.fillMaxSize(), label = "page",
                transitionSpec = {
                    val move = spring<androidx.compose.ui.unit.IntOffset>(dampingRatio = 0.95f, stiffness = 420f)
                    if (targetState.size > initialState.size) slideInHorizontally(move) { it } togetherWith slideOutHorizontally(move) { -it / 4 }
                    else (slideInHorizontally(move) { -it / 4 } togetherWith slideOutHorizontally(move) { it }).apply { targetContentZIndex = -1f }
                },
            ) { stack ->
                val page = stack.lastOrNull()
                if (page != null) {
                    Box(Modifier.fillMaxSize().background(Ink.Black).pointerInput(Unit) { detectTapGestures { } }.statusBarsPadding()) {
                        when (page) {
                            Page.Settings -> SettingsScreen(vm)
                            is Page.Playlist -> PlaylistScreen(vm, page.id)
                        }
                    }
                }
            }

            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                AnimatedContent(notice, transitionSpec = { (slideInVertically { it / 2 } + fadeIn()) togetherWith fadeOut(tween(120)) }, label = "notice") { n ->
                    if (n != null && !nowPlaying) NoticeBar(n) { notice = null } else Spacer(Modifier.fillMaxWidth())
                }
                AnimatedVisibility(on && !typing, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
                    MiniPlayer(vm, Modifier.padding(bottom = 8.dp))
                }
                if (!typing) TabBar(vm, tab, inset)
            }

            BackHandler(nowPlaying) { vm.setNowPlaying(false) }
            LaunchedEffect(on) { if (!on) vm.setNowPlaying(false) }
            AnimatedVisibility(
                nowPlaying && on, enter = slideInVertically(spring(dampingRatio = 0.9f, stiffness = 380f)) { it },
                exit = slideOutVertically(spring(dampingRatio = 1f, stiffness = 420f)) { it },
            ) {
                NowPlaying(vm)
                Column(Modifier.fillMaxSize().navigationBarsPadding(), verticalArrangement = Arrangement.Bottom) {
                    AnimatedContent(notice, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "notice") { n -> if (n != null) NoticeBar(n) { notice = null } }
                }
            }
        }
        Sheets(vm)
    }
}

@Composable
private fun NoticeBar(n: Notice, onDone: () -> Unit) {
    Row(
        Modifier.padding(horizontal = 10.dp).padding(bottom = 8.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Ink.Bone).heightIn(min = 52.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }.padding(start = 18.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(n.text, Modifier.weight(1f).padding(vertical = 10.dp), style = Type.Body, color = Ink.Black, maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (n.action != null) {
            WordButton(n.action, color = Color(0xFFB50D09)) {
                onDone()
                n.run()
            }
        } else {
            Spacer(Modifier.width(12.dp))
        }
    }
}

@Composable
private fun TabBar(vm: MainViewModel, tab: AppTab, inset: Dp) {
    val waiting by vm.session.queue.collectAsStateWithLifecycle()
    val found by vm.videos.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxWidth().background(Ink.Black.copy(alpha = 0.97f))) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.Hair))
        Row(Modifier.fillMaxWidth().height(TabHeight - 1.dp)) {
            TabItem(Glyph.Play, "Watch", tab == AppTab.WATCH) { vm.setTab(AppTab.WATCH) }
            TabItem(Glyph.Browse, "Browse", tab == AppTab.BROWSE, dot = found.isNotEmpty() && tab != AppTab.BROWSE) { vm.setTab(AppTab.BROWSE) }
            TabItem(Glyph.Library, "Library", tab == AppTab.LIBRARY) { vm.setTab(AppTab.LIBRARY) }
            TabItem(Glyph.Queue, "Queue", tab == AppTab.QUEUE, count = waiting.size) { vm.setTab(AppTab.QUEUE) }
        }
        Spacer(Modifier.height(inset))
    }
}

@Composable
private fun RowScope.TabItem(icon: ImageVector, label: String, on: Boolean, count: Int = 0, dot: Boolean = false, onClick: () -> Unit) {
    val ink by animateColorAsState(if (on) Ink.RedText else Ink.Soft, tween(160), label = "tab")
    val bump = remember { Animatable(1f) }
    LaunchedEffect(count) {
        if (count > 0) {
            bump.snapTo(1.35f)
            bump.animateTo(1f, spring(dampingRatio = 0.45f, stiffness = 400f))
        }
    }
    Column(
        Modifier.weight(1f).fillMaxHeight().press(role = Role.Tab, shrink = 0.92f, onClick = onClick).semantics { selected = on },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Box {
            Icon(icon, null, Modifier.padding(horizontal = 12.dp).size(26.dp), tint = ink)
            if (count > 0) {
                Box(
                    Modifier.align(Alignment.TopEnd).offset(y = (-4).dp).graphicsLayer { scaleX = bump.value; scaleY = bump.value }.widthIn(min = 18.dp).height(18.dp).clip(CircleShape).background(Ink.Red).padding(horizontal = 5.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(if (count > 99) "99+" else "$count", style = Type.Tab, color = Ink.Bone) }
            } else if (dot) {
                Box(Modifier.align(Alignment.TopEnd).padding(end = 8.dp).size(8.dp).clip(CircleShape).background(Ink.Red))
            }
        }
        Text(label, Modifier.padding(top = 3.dp), style = Type.Tab, color = ink)
    }
}
