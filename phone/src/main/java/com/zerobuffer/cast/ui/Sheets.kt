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
import android.content.Intent
import android.view.ViewGroup
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.viewinterop.AndroidView
import androidx.mediarouter.app.MediaRouteButton
import com.google.android.gms.cast.framework.CastButtonFactory

/** Whichever sheet is open. */
@Composable
fun Sheets(vm: MainViewModel) {
    val sheet by vm.sheet.collectAsStateWithLifecycle()
    when (val s = sheet) {
        null -> Unit
        is Sheet.Actions -> ActionsSheet(vm, s)
        is Sheet.ToPlaylist -> ToPlaylistSheet(vm, s.items)
        is Sheet.Name -> NameSheet(vm, s)
        is Sheet.Pick -> PickSheet(vm, s.playlistId)
        is Sheet.PlaylistMenu -> PlaylistMenuSheet(vm, s.id)
        is Sheet.Rename -> RenameSheet(vm, s)
        Sheet.AddToQueue -> AddToQueueSheet(vm)
        Sheet.QueueMenu -> QueueMenuSheet(vm)
        Sheet.Tvs -> TvSheet(vm)
        Sheet.Found -> FoundSheet(vm)
        Sheet.Subtitles -> SubtitlesSheet(vm)
        Sheet.FindSubtitles -> SubtitleSearchSheet(vm)
        Sheet.Audio -> AudioSheet(vm)
        Sheet.Speed -> SpeedSheet(vm)
    }
}

/** What can be done with a video. The same list everywhere. */
@Composable
private fun ActionsSheet(vm: MainViewModel, s: Sheet.Actions) {
    val items = s.items
    val first = items.firstOrNull() ?: return vm.closeSheet()
    val one = items.size == 1
    val resume = if (one && !first.item.isLive) vm.session.resumePointFor(first.historyKey) else null
    val playing = one && vm.session.current.collectAsStateWithLifecycle().value?.id == first.id
    fun act(what: () -> Unit) {
        vm.closeSheet()
        what()
    }
    SheetFrame(vm::closeSheet) {
        VideoRow(ArtRef.of(first), if (one) first.title else "${items.size} videos", if (one) joined(lengthOf(first.durationMs), if (first.localUri != null) "Phone" else hostOf(first.pageUrl)) else "${first.title} and ${items.size - 1} more")
        Spacer(Modifier.height(6.dp))
        if (!playing) {
            ActionRow(if (resume != null) "Resume from ${formatTime(resume)}" else if (one) "Play now" else "Play them all", Glyph.Play) { act { if (one) vm.play(first) else vm.playAll(items) } }
            if (resume != null) ActionRow("Play from the start", Glyph.Reload) { act { vm.play(first, fromStart = true) } }
            if (s.origin != Origin.Queue) {
                ActionRow("Play next", Glyph.PlayNext) { act { vm.enqueue(items, next = true) } }
                ActionRow("Add to queue", Glyph.Queue) { act { vm.enqueue(items) } }
            } else {
                ActionRow("Play next", Glyph.PlayNext) { act { vm.session.move(first.id, 0) } }
            }
        }
        val lasting = items.filter { it.historyKey != null && vm.isLasting(it) }
        if (lasting.isNotEmpty()) ActionRow("Add to playlist", Glyph.Playlist) { vm.show(Sheet.ToPlaylist(lasting)) }
        else if (first.localUri != null) ActionRow("Add to playlist", Glyph.Playlist, detail = "Shared for now only. Pick it in Library to keep it.", enabled = false) {}
        if (one && !first.item.isLive) ActionRow("Find subtitles", Glyph.Subtitles) { vm.openSubtitleSearch(first) }
        if (one && first.pageUrl != null) ActionRow("Rename", Glyph.Pencil) { vm.show(Sheet.Rename(first.title, first.pageUrl)) }
        if (one && first.pageUrl != null) ActionRow("Open its page", Glyph.Browse) { act { vm.loadInBrowser(first.pageUrl, newTab = true) } }
        when (val o = s.origin) {
            Origin.Queue -> ActionRow("Remove from queue", Glyph.Trash, danger = true) { act { vm.removeQueued(first) } }
            is Origin.Playlist -> ActionRow("Remove from playlist", Glyph.Trash, danger = true) { act { vm.removeFromPlaylist(o.id, o.index) } }
            is Origin.History -> ActionRow("Remove from history", Glyph.Trash, danger = true) { act { vm.removeFromHistory(o.key) } }
            else -> Unit
        }
    }
}

@Composable
private fun ToPlaylistSheet(vm: MainViewModel, items: List<QueueItem>) {
    val playlists by vm.library.playlists.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { if (vm.library.playlists.value.isEmpty()) vm.show(Sheet.Name(items)) }
    SheetFrame(vm::closeSheet, "Add to playlist") {
        LazyColumn(Modifier.heightIn(max = 460.dp)) {
            item { ActionRow("New playlist", Glyph.Plus) { vm.show(Sheet.Name(items)) } }
            items(playlists, key = { it.id }) { p ->
                VideoRow(p.items.firstOrNull()?.let(ArtRef::of), p.name, if (p.items.size == 1) "1 video" else "${p.items.size} videos", icon = Glyph.Playlist, onClick = {
                    vm.closeSheet()
                    vm.addToPlaylist(p.id, items)
                })
            }
        }
    }
}

@Composable
private fun NameSheet(vm: MainViewModel, s: Sheet.Name) {
    val old = s.rename?.let { vm.library.playlist(it)?.name }
    val start = old ?: Series.suggestName(s.items.map { it.title })
    var name by remember { mutableStateOf(TextFieldValue(start, TextRange(0, start.length))) }
    val focus = remember { FocusRequester() }
    fun done() {
        if (name.text.isBlank()) return
        vm.closeSheet()
        if (s.rename != null) {
            vm.renamePlaylist(s.rename, name.text)
        } else {
            val id = vm.createPlaylist(name.text, s.items)
            if (s.items.isEmpty()) vm.open(Page.Playlist(id))
        }
    }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(180) // the sheet is still sliding in
        runCatching { focus.requestFocus() }
    }
    SheetFrame(vm::closeSheet, if (s.rename != null) "Rename playlist" else "New playlist") {
        Column(Modifier.imePadding().padding(horizontal = 24.dp)) {
            Field(name, { name = it }, "Name of the series", Modifier.focusRequester(focus), KeyboardOptions(KeyboardCapitalization.Words, imeAction = ImeAction.Done), onGo = ::done)
            if (s.items.isNotEmpty()) Text(if (s.items.size == 1) "Starts with “${s.items.first().title}”" else "Starts with ${s.items.size} videos, in order", Modifier.padding(top = 10.dp), style = Type.Small, color = Ink.Soft)
            Pill(if (s.rename != null) "Save" else "Create", Modifier.fillMaxWidth().padding(vertical = 16.dp), main = true, enabled = name.text.isNotBlank(), onClick = ::done)
        }
    }
}

/** For sites that only ever say their own name. */
@Composable
private fun RenameSheet(vm: MainViewModel, s: Sheet.Rename) {
    val start = Shows.split(s.title).first
    var name by remember { mutableStateOf(TextFieldValue(start, TextRange(0, start.length))) }
    val focus = remember { FocusRequester() }
    fun done() {
        if (name.text.isBlank()) return
        vm.closeSheet()
        vm.rename(s.pageUrl, name.text)
    }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(180) // the sheet is still sliding in
        runCatching { focus.requestFocus() }
    }
    val series = Shows.of(s.pageUrl) != null
    SheetFrame(vm::closeSheet, if (series) "Name of the series" else "Rename") {
        Column(Modifier.imePadding().padding(horizontal = 24.dp)) {
            Field(name, { name = it }, "Name", Modifier.focusRequester(focus), KeyboardOptions(KeyboardCapitalization.Words, imeAction = ImeAction.Done), onGo = ::done)
            if (series) Text("Every episode gets this name, also the ones you haven't opened yet.", Modifier.padding(top = 10.dp), style = Type.Small, color = Ink.Soft)
            Pill("Save", Modifier.fillMaxWidth().padding(vertical = 16.dp), main = true, enabled = name.text.isNotBlank(), onClick = ::done)
        }
    }
}

/** A line to type in. */
@Composable
fun Field(
    value: TextFieldValue, onChange: (TextFieldValue) -> Unit, hint: String, modifier: Modifier = Modifier, keyboard: KeyboardOptions = KeyboardOptions.Default,
    show: VisualTransformation = VisualTransformation.None, fill: Color = Ink.Raised, onGo: () -> Unit = {},
) {
    BasicTextField(
        value, onChange, modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(fill).padding(horizontal = 18.dp, vertical = 15.dp), textStyle = Type.Row.copy(color = Ink.Bone),
        singleLine = true, cursorBrush = SolidColor(Ink.Red), keyboardOptions = keyboard, keyboardActions = KeyboardActions { onGo() }, visualTransformation = show,
    ) { inner ->
        Box(contentAlignment = Alignment.CenterStart) {
            if (value.text.isEmpty()) Text(hint, style = Type.Row, color = Ink.Faint, maxLines = 1)
            inner()
        }
    }
}

/** Choose videos on this phone for the queue or a playlist. */
@Composable
private fun PickSheet(vm: MainViewModel, playlistId: String?) {
    var selected by remember { mutableStateOf<List<LocalVideo>>(emptyList()) }
    fun use(items: List<QueueItem>) {
        vm.closeSheet()
        if (items.isEmpty()) return
        if (playlistId != null) vm.addToPlaylist(playlistId, items) else vm.enqueue(items)
    }
    val files = rememberFilePicker(vm, ::use)
    SheetFrame(vm::closeSheet) {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 14.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(playlistId?.let { vm.library.playlist(it)?.name }?.let { "Add to “$it”" } ?: "Add to queue", Modifier.weight(1f), style = Type.Section, maxLines = 1, overflow = TextOverflow.Ellipsis)
            WordButton("Files", onClick = files)
        }
        Box(Modifier.fillMaxHeight(0.86f)) {
            CompositionLocalProvider(LocalBottom provides 0.dp) {
                PhoneVideosGrid(vm, selected, onFiles = files, extraBottom = 84.dp) { v -> selected = if (v in selected) selected - v else selected + v }
            }
            Box(Modifier.align(Alignment.BottomCenter)) {
                SelectionBar(selected.size, "Add", onClose = vm::closeSheet) { use(vm.inOrder(selected).map(vm::localItem)) }
            }
        }
    }
}

@Composable
private fun AddToQueueSheet(vm: MainViewModel) {
    SheetFrame(vm::closeSheet, "Add videos") {
        ActionRow("From this phone", Glyph.Phone) { vm.show(Sheet.Pick()) }
        ActionRow("From a website", Glyph.Browse, detail = "Open the video, then tap Queue") {
            vm.closeSheet()
            vm.setNowPlaying(false)
            vm.setTab(AppTab.BROWSE)
        }
        ActionRow("From a playlist", Glyph.Playlist) {
            vm.closeSheet()
            vm.setNowPlaying(false)
            vm.openLibrary(1)
        }
        ActionRow("From your history", Glyph.History) {
            vm.closeSheet()
            vm.setNowPlaying(false)
            vm.openLibrary(2)
        }
    }
}

@Composable
private fun QueueMenuSheet(vm: MainViewModel) {
    val queue by vm.session.queue.collectAsStateWithLifecycle()
    SheetFrame(vm::closeSheet, "Queue") {
        ActionRow("Save as playlist", Glyph.Playlist) {
            val lasting = queue.filter { it.historyKey != null && vm.isLasting(it) }
            vm.show(Sheet.Name(lasting))
        }
        ActionRow("Clear the queue", Glyph.Trash, danger = true) {
            vm.closeSheet()
            vm.clearQueue()
        }
    }
}

@Composable
private fun PlaylistMenuSheet(vm: MainViewModel, id: String) {
    val p = vm.library.playlist(id) ?: return vm.closeSheet()
    fun act(what: () -> Unit) {
        vm.closeSheet()
        what()
    }
    SheetFrame(vm::closeSheet, p.name) {
        if (p.items.isNotEmpty()) {
            ActionRow("Play", Glyph.Play) { act { vm.playPlaylist(id) } }
            ActionRow("Add all to queue", Glyph.Queue) { act { vm.enqueue(vm.playlistItems(p)) } }
        }
        ActionRow("Add phone videos", Glyph.Plus) { vm.show(Sheet.Pick(id)) }
        ActionRow("Rename", Glyph.Pencil) { vm.show(Sheet.Name(emptyList(), rename = id)) }
        if (p.items.size > 1) ActionRow("Sort by episode", Glyph.Sort) { act { vm.sortPlaylist(id) } }
        if (p.items.isNotEmpty()) ActionRow("Start the series over", Glyph.Reload) { act { vm.forgetProgress(id) } }
        ActionRow("Delete playlist", Glyph.Trash, danger = true) { act { vm.deletePlaylist(id) } }
    }
}

/** Every video on the page, with its qualities and subtitles. */
@Composable
private fun FoundSheet(vm: MainViewModel) {
    val videos by vm.videos.collectAsStateWithLifecycle()
    val subs by vm.webSubtitles.collectAsStateWithLifecycle()
    val sub by vm.webSubtitle.collectAsStateWithLifecycle()
    if (videos.isEmpty()) return vm.closeSheet()
    var open by remember { mutableStateOf(videos.first().url) }
    fun act(what: () -> Unit) {
        vm.closeSheet()
        what()
    }
    SheetFrame(vm::closeSheet, if (videos.size == 1) "On this page" else "${videos.size} videos on this page") {
        LazyColumn(Modifier.heightIn(max = 560.dp)) {
            items(videos, key = { it.url }) { v ->
                val entry = vm.webItem(v)
                VideoRow(ArtRef.of(entry), v.pageTitle, v.summary(), dim = v.looksLikeAd, onClick = { open = v.url }) {
                    if (open != v.url) Icon(Glyph.Down, null, Modifier.padding(end = 14.dp).size(18.dp), tint = Ink.Faint)
                }
                AnimatedVisibility(open == v.url) {
                    Column {
                        Row(Modifier.fillMaxWidth().padding(horizontal = Margin, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Pill("Play", Modifier.weight(1f), Glyph.PlayFull, main = true) { act { vm.play(entry) } }
                            Pill("Queue", Modifier.weight(1f), Glyph.Plus) { act { vm.enqueue(listOf(entry)) } }
                        }
                        ActionRow("More", Glyph.More) { vm.show(Sheet.Actions(listOf(entry))) }
                        val sizes = v.info?.variants.orEmpty().filter { it.url.isNotBlank() }.distinctBy { it.label }
                        if (sizes.size > 1) {
                            Text("Play in one quality only", Modifier.padding(start = 24.dp, top = 6.dp), style = Type.Small, color = Ink.Soft)
                            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = Margin), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                sizes.forEach { q -> Chip(q.label, false) { act { vm.play(vm.webItem(v, q)) } } }
                            }
                        }
                    }
                }
            }
            if (subs.isNotEmpty()) {
                item {
                    Text("Subtitles from this page", Modifier.padding(start = 24.dp, top = 14.dp), style = Type.Small, color = Ink.Soft)
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = Margin), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Chip("None", sub == null) { vm.pickWebSubtitle(null) }
                        subs.forEach { s -> Chip(s.label, sub?.url == s.url) { vm.pickWebSubtitle(s) } }
                    }
                }
            }
        }
    }
}

/** "Live · 1080p", "1:52:03 · 1080p". */
fun DetectedStream.summary(): String = joined(
    if (info?.isLive == true) "Live" else info?.durationSec?.let { lengthOf((it * 1000).toLong()) },
    info?.maxHeight?.let { "${it}p" },
    if (looksLikeAd) "Probably an ad" else null,
).ifEmpty { hostOf(pageUrl) }

@Composable
private fun TvSheet(vm: MainViewModel) {
    val devices by vm.discovery.devices.collectAsStateWithLifecycle()
    val selected by vm.discovery.selected.collectAsStateWithLifecycle()
    val online by vm.companion.connected.collectAsStateWithLifecycle()
    val searching by vm.discovery.searching.collectAsStateWithLifecycle()
    val version by vm.companion.tvProtocolVersion.collectAsStateWithLifecycle()
    var ip by remember { mutableStateOf(TextFieldValue()) }
    val list = (listOfNotNull(selected) + devices).distinctBy { it.host }
    LaunchedEffect(Unit) { if (!online) vm.discovery.rescan() }
    SheetFrame(vm::closeSheet, "Your TV") {
        Column(Modifier.imePadding().verticalScroll(rememberScrollState())) {
            list.forEach { tv ->
                val mine = tv.host == selected?.host
                ActionRow(tv.name, Glyph.Tv, detail = if (mine && online) "Connected" else if (mine) "Not answering" else tv.host, chosen = mine && online) {
                    vm.discovery.select(tv)
                    vm.companion.reconnectNow()
                }
            }
            if (online && (version ?: Protocol.VERSION) < Protocol.VERSION) Hint("The TV has an older version. Install Rouge there for playlists and pictures.")
            if (list.isEmpty() || !online) Hint("Turn the TV on and put it on the same Wi-Fi as this phone, or on this phone's hotspot. Rouge has to be installed there.")
            ActionRow(if (searching) "Searching…" else "Search again", Glyph.Search, enabled = !searching) {
                vm.discovery.rescan()
                vm.companion.reconnectNow()
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Chromecast", style = Type.Row, color = Ink.Bone)
                    Text("For a TV without Rouge", style = Type.Small, color = Ink.Soft)
                }
                CastButton()
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                val go = {
                    if (ip.text.isNotBlank()) {
                        vm.discovery.addManual(ip.text.trim())
                        ip = TextFieldValue()
                    }
                }
                Field(ip, { ip = it }, "Address shown on the TV", Modifier.weight(1f), KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go), onGo = go)
                Pill("Use", enabled = ip.text.isNotBlank(), onClick = go)
            }
        }
    }
}

@Composable
fun Hint(text: String) = Text(text, Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = Type.Body, color = Ink.Soft)

/** Google's own button: it lists the Chromecasts around. Hidden when Google Play services are missing. */
@Composable
private fun CastButton() {
    AndroidView(modifier = Modifier.size(48.dp), factory = { ctx ->
        MediaRouteButton(ctx).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            runCatching { CastButtonFactory.setUpMediaRouteButton(ctx.applicationContext, this) }.onFailure { visibility = android.view.View.GONE }
        }
    })
}

@Composable
private fun SubtitlesSheet(vm: MainViewModel) {
    val status by vm.router.status.collectAsStateWithLifecycle()
    val target by vm.router.target.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        vm.closeSheet()
        vm.setLocalSubtitle(uri)
    }
    val control: (ControlAction, Long) -> Unit = { a, v -> vm.router.control(a, v) }
    SheetFrame(vm::closeSheet, "Subtitles") {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            ActionRow("Off", chosen = !status.subtitlesOn) { control(ControlAction.SELECT_TRACK, -1) }
            status.tracks.filter { it.type == TrackType.TEXT }.forEach { t -> ActionRow(t.label, chosen = status.subtitlesOn && t.selected) { control(ControlAction.SELECT_TRACK, t.id) } }
            Hairline(24.dp)
            ActionRow("Find subtitles online", Glyph.Search) { vm.openSubtitleSearch() }
            ActionRow("Use a file", Glyph.Folder) { file.launch(arrayOf("*/*")) }
            if (status.hasSubtitles) {
                Hairline(24.dp)
                Stepper("Size", "${status.subtitleSizePercent}%", { control(ControlAction.SUBTITLE_SIZE, (status.subtitleSizePercent - 10L).coerceAtLeast(50)) }) { control(ControlAction.SUBTITLE_SIZE, (status.subtitleSizePercent + 10L).coerceAtMost(200)) }
                if (target == CastTarget.COMPANION) {
                    Stepper(
                        "Timing", if (status.subtitleDelayMs == 0L) "In step" else "%.2f s %s".format(abs(status.subtitleDelayMs) / 1000f, if (status.subtitleDelayMs > 0) "later" else "earlier"),
                        { control(ControlAction.SUBTITLE_DELAY, status.subtitleDelayMs - 250) },
                    ) { control(ControlAction.SUBTITLE_DELAY, status.subtitleDelayMs + 250) }
                }
            }
        }
    }
}

private fun abs(v: Long) = if (v < 0) -v else v

@Composable
private fun Stepper(label: String, value: String, onLess: () -> Unit, onMore: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 14.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = Type.Row, color = Ink.Bone)
            Text(value, style = Type.Small, color = Ink.Soft)
        }
        RoundButton(Glyph.Minus, "$label less", fill = Ink.Raised, onClick = onLess)
        Spacer(Modifier.width(8.dp))
        RoundButton(Glyph.Plus, "$label more", fill = Ink.Raised, onClick = onMore)
    }
}

@Composable
private fun AudioSheet(vm: MainViewModel) {
    val status by vm.router.status.collectAsStateWithLifecycle()
    val target by vm.router.target.collectAsStateWithLifecycle()
    val audio = status.tracks.filter { it.type == TrackType.AUDIO }
    val video = status.tracks.filter { it.type == TrackType.VIDEO }.sortedByDescending { it.label.removeSuffix("p").toIntOrNull() ?: 0 }
    SheetFrame(vm::closeSheet, "Sound and picture") {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (audio.isNotEmpty()) Text("Sound", Modifier.padding(horizontal = 24.dp, vertical = 6.dp), style = Type.Small, color = Ink.Soft)
            audio.forEach { t -> ActionRow(t.label, chosen = t.selected) { vm.router.control(ControlAction.SELECT_TRACK, t.id) } }
            if (video.size > 1 && target == CastTarget.COMPANION) {
                val fixed = video.count { it.selected } == 1
                Text("Picture", Modifier.padding(horizontal = 24.dp).padding(top = 14.dp, bottom = 6.dp), style = Type.Small, color = Ink.Soft)
                ActionRow("Automatic", chosen = !fixed) { vm.router.control(ControlAction.SELECT_TRACK, -2) }
                video.forEach { t -> ActionRow(t.label, chosen = fixed && t.selected) { vm.router.control(ControlAction.SELECT_TRACK, t.id) } }
            } else {
                status.videoInfo?.let { Hint("Picture: $it") }
            }
        }
    }
}

@Composable
private fun SpeedSheet(vm: MainViewModel) {
    val status by vm.router.status.collectAsStateWithLifecycle()
    SheetFrame(vm::closeSheet, "Speed") {
        listOf(0.75f, 1f, 1.25f, 1.5f, 2f).forEach { s ->
            ActionRow(if (s == 1f) "Normal" else "${trim(s)}×", chosen = kotlin.math.abs(status.speed - s) < 0.01f) {
                vm.router.control(ControlAction.SPEED, (s * 100).toLong())
                vm.closeSheet()
            }
        }
    }
}

/** Online subtitle search (OpenSubtitles): exact file match first, then by title. */
@Composable
private fun SubtitleSearchSheet(vm: MainViewModel) {
    val state by vm.subtitleSearch.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val s = state ?: return
    var query by remember { mutableStateOf(TextFieldValue(s.query, TextRange(s.query.length))) }
    SheetFrame(vm::closeSheet, "Find subtitles") {
        if (settings.openSubtitlesApiKey.isBlank()) {
            Hint("Subtitles come from OpenSubtitles.com. It needs a free key once, which you add in Settings.")
            Pill("Open Settings", Modifier.fillMaxWidth().padding(24.dp), main = true) {
                vm.closeSheet()
                vm.setNowPlaying(false)
                vm.open(Page.Settings)
            }
            return@SheetFrame
        }
        Column(Modifier.imePadding()) {
            Row(Modifier.padding(horizontal = 24.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Field(query, { query = it; vm.setSubtitleQuery(it.text) }, "Movie, or show and S01E05", Modifier.weight(1f), KeyboardOptions(imeAction = ImeAction.Search), onGo = vm::searchSubtitles)
                if (s.loading) Busy(Modifier.padding(10.dp)) else RoundButton(Glyph.Search, "Search", fill = Ink.Raised, onClick = vm::searchSubtitles)
            }
            s.error?.let { Hint(it) }
            if (s.usedFileMatch) Hint("The ones made for exactly this file come first.")
            LazyColumn(Modifier.heightIn(max = 440.dp)) {
                items(s.results, key = { it.fileId }) { r ->
                    ActionRow(r.release.ifBlank { r.fileName }, detail = joined(r.language.uppercase(), "%,d downloads".format(r.downloads), if (r.hashMatch) "Exact match" else null), enabled = !s.loading) { vm.pickSubtitle(r) }
                }
            }
        }
    }
}
