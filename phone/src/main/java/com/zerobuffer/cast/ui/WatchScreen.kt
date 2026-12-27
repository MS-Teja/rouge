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

/** The first thing you see: carry on with what you were watching. */
@Composable
fun WatchScreen(vm: MainViewModel) {
    val history by vm.library.watch.collectAsStateWithLifecycle()
    val playlists by vm.library.playlists.collectAsStateWithLifecycle()
    val marks by vm.library.marks.collectAsStateWithLifecycle()
    val current by vm.session.current.collectAsStateWithLifecycle()
    val target by vm.router.target.collectAsStateWithLifecycle()
    val playing = current?.historyKey.takeIf { target != CastTarget.NONE }
    // Of a series only the episode you were on last.
    val unfinished = remember(history, playing) {
        Shows.front(history, { it.pageUrl?.let(Shows::keyOf) ?: it.key }, MainViewModel::isUnfinished) { ResumePolicy.isFinished(it.positionMs, it.durationMs) }
            .filter { it.key != playing }
    }
    val list = rememberLazyListState()
    ScrollToTop(vm, AppTab.WATCH, list)

    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = LocalBottom.current + 24.dp)) {
        item(key = "title") {
            LargeTitle("Watch") {
                TvButton(vm)
                RoundButton(Glyph.Sliders, "Settings") { vm.open(Page.Settings) }
            }
        }
        item(key = "tv") { NoTv(vm) }
        unfinished.firstOrNull()?.let { first -> item(key = "hero") { Hero(vm, first) } }
        if (unfinished.size > 1) {
            item(key = "again") {
                Section("Pick up again", action = "History") { vm.openLibrary(2) }
                LazyRow(contentPadding = PaddingValues(horizontal = Margin), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(unfinished.drop(1).take(12), key = { it.key }) { e ->
                        val (name, episode) = Shows.split(e.title)
                        Card(
                            ArtRef.of(e), name, joined(episode, "${lengthOf(e.durationMs - e.positionMs)} left"), e.progress,
                            onLong = { vm.historyItem(e)?.let { vm.show(Sheet.Actions(listOf(it), Origin.History(e.key))) } },
                        ) { vm.historyItem(e)?.let(vm::play) }
                    }
                }
            }
        }
        if (unfinished.isEmpty() && playing == null) {
            item(key = "start") {
                EmptyState(Glyph.Play, "What are we watching?", "Find a video on a website or pick one from your phone. It plays on the TV, and you can carry on from here next time.") {
                    Pill("Browse the web", Modifier.fillMaxWidth(), Glyph.Browse, main = true) { vm.setTab(AppTab.BROWSE) }
                    Spacer(Modifier.height(10.dp))
                    Pill("Videos on this phone", Modifier.fillMaxWidth(), Glyph.Phone) { vm.openLibrary(0) }
                }
            }
        }
        item(key = "playlists") {
            Section("Playlists", action = if (playlists.isEmpty()) null else "See all") { vm.openLibrary(1) }
            LazyRow(contentPadding = PaddingValues(horizontal = Margin), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                items(playlists, key = { it.id }) { p ->
                    val at = Series.nextIndex(p.items.map { it.key }, marks::get)
                    Card(p.items.getOrNull(at)?.let(ArtRef::of), p.name, episodeLine(p, marks), icon = Glyph.Playlist, onLong = { vm.show(Sheet.PlaylistMenu(p.id)) }) { vm.open(Page.Playlist(p.id)) }
                }
                item(key = "new") {
                    Column(Modifier.width(168.dp).press { vm.show(Sheet.Name(emptyList())) }) {
                        Box(Modifier.fillMaxWidth().aspectRatio(16 / 9f).clip(RoundedCornerShape(16.dp)).background(Ink.Card), contentAlignment = Alignment.Center) {
                            Icon(Glyph.Plus, null, Modifier.size(28.dp), tint = Ink.Soft)
                        }
                        Text("New playlist", Modifier.padding(top = 8.dp), style = Type.Row, color = Ink.Bone)
                        Text("For a series or a movie night", style = Type.Small, color = Ink.Soft, maxLines = 2)
                    }
                }
            }
        }
    }
}

/** "Next: 4 of 10", or how many there are. */
fun episodeLine(p: SavedPlaylist, marks: Map<String, WatchMark>): String {
    val keys = p.items.map { it.key }
    return when {
        p.items.isEmpty() -> "Empty"
        Series.started(keys, marks::get) -> "Next: ${Series.nextIndex(keys, marks::get) + 1} of ${p.items.size}"
        p.items.size == 1 -> "1 video"
        else -> "${p.items.size} videos"
    }
}

@Composable
private fun Hero(vm: MainViewModel, e: WatchEntry) {
    Box(
        Modifier.padding(horizontal = Margin, vertical = 4.dp).fillMaxWidth()
            .press(shrink = 0.98f, onLong = { vm.historyItem(e)?.let { vm.show(Sheet.Actions(listOf(it), Origin.History(e.key))) } }) { vm.historyItem(e)?.let(vm::play) },
    ) {
        Artwork(ref = ArtRef.of(e), modifier = Modifier.fillMaxWidth().aspectRatio(16 / 9.6f), shape = RoundedCornerShape(26.dp), progress = e.progress) {
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.3f to Color.Transparent, 1f to Color(0xE6000000))))
            Row(Modifier.align(Alignment.BottomStart).padding(start = 20.dp, end = 16.dp, bottom = 20.dp), verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Continue", style = Type.Small, color = Ink.Bone)
                    val (name, episode) = Shows.split(e.title)
                    Text(name, style = Type.Title, color = Ink.Bone, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(joined(episode, "${lengthOf(e.durationMs - e.positionMs)} left"), Modifier.padding(top = 2.dp), style = Type.Small, color = Ink.Bone)
                }
                Box(Modifier.size(52.dp).clip(CircleShape).background(Ink.Bone), contentAlignment = Alignment.Center) {
                    Icon(Glyph.PlayFull, null, Modifier.size(26.dp), tint = Ink.Black)
                }
            }
        }
    }
}

@Composable
private fun Card(art: ArtRef?, title: String, detail: String, progress: Float = 0f, icon: androidx.compose.ui.graphics.vector.ImageVector = Glyph.Film, onLong: () -> Unit, onClick: () -> Unit) {
    Column(Modifier.width(168.dp).press(onLong = onLong, onClick = onClick)) {
        Artwork(ref = art, modifier = Modifier.fillMaxWidth().aspectRatio(16 / 9f), shape = RoundedCornerShape(16.dp), progress = progress, icon = icon)
        Text(title, Modifier.padding(top = 8.dp), style = Type.Row, color = Ink.Bone, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(detail, style = Type.Small, color = Ink.Soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The TV with a light: green when it's there. */
@Composable
fun TvButton(vm: MainViewModel) {
    val online by vm.companion.connected.collectAsStateWithLifecycle()
    val cast by vm.chromecast.sessionActive.collectAsStateWithLifecycle()
    val tv by vm.discovery.selected.collectAsStateWithLifecycle()
    val name = tv?.name ?: "TV"
    RoundButton(Glyph.Tv, if (online || cast) "$name is connected" else "Choose your TV", dot = if (online || cast) Ink.Green else Ink.Amber) { vm.show(Sheet.Tvs) }
}

/** Only when the TV has been missing for a moment, so it doesn't flash at every start. */
@Composable
private fun NoTv(vm: MainViewModel) {
    val online by vm.companion.connected.collectAsStateWithLifecycle()
    val cast by vm.chromecast.sessionActive.collectAsStateWithLifecycle()
    val tv by vm.discovery.selected.collectAsStateWithLifecycle()
    var missing by remember { mutableStateOf(false) }
    LaunchedEffect(online || cast) {
        missing = false
        if (!online && !cast) {
            kotlinx.coroutines.delay(4_000)
            missing = true
        }
    }
    AnimatedVisibility(missing, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        Row(
            Modifier.padding(start = Margin, end = Margin, bottom = 14.dp).fillMaxWidth().press(shrink = 0.98f) { vm.show(Sheet.Tvs) }.clip(RoundedCornerShape(20.dp)).background(Ink.Card)
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Glyph.Tv, null, Modifier.size(24.dp), tint = Ink.Amber)
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(if (tv == null) "Looking for your TV" else "${tv!!.name} isn't answering", style = Type.Row, color = Ink.Bone)
                Text("Turn it on, on the same Wi-Fi as this phone", style = Type.Small, color = Ink.Soft)
            }
            Icon(Glyph.Forward, null, Modifier.size(18.dp), tint = Ink.Faint)
        }
    }
}
