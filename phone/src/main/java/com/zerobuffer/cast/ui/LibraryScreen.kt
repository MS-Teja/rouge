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
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.lazy.grid.*
import java.text.DateFormat
import java.util.Date

private val VIDEO_TYPES = arrayOf("video/*", "application/x-matroska", "application/octet-stream", "application/x-mpegURL")

/** The system's file picker, for videos the phone's library doesn't list. The files stay readable afterwards. */
@Composable
fun rememberFilePicker(vm: MainViewModel, use: (List<QueueItem>) -> Unit): () -> Unit {
    val context = LocalContext.current
    val launcher: ManagedActivityResultLauncher<Array<String>, List<Uri>> = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach { runCatching { context.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
        vm.withFiles(uris, use)
    }
    return { launcher.launch(VIDEO_TYPES) }
}

@Composable
fun LibraryScreen(vm: MainViewModel) {
    val section by vm.librarySection.collectAsStateWithLifecycle()
    var selected by remember { mutableStateOf<List<LocalVideo>>(emptyList()) }
    var selecting by remember { mutableStateOf(false) }
    val files = rememberFilePicker(vm) { if (it.isNotEmpty()) vm.show(Sheet.Actions(it)) }
    BackHandler(selecting) {
        selecting = false
        selected = emptyList()
    }
    LaunchedEffect(section) {
        selecting = false
        selected = emptyList()
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            LargeTitle("Library") {
                when (section) {
                    0 -> RoundButton(Glyph.Folder, "Pick files", onClick = files)
                    1 -> RoundButton(Glyph.Plus, "New playlist") { vm.show(Sheet.Name(emptyList())) }
                }
            }
            Segmented(listOf("Phone", "Playlists", "History"), section, Modifier.padding(horizontal = Margin).padding(bottom = 10.dp)) { vm.librarySection.value = it }
            Box(Modifier.weight(1f)) {
                when (section) {
                    0 -> PhoneVideosGrid(
                        vm, selected.takeIf { selecting }, onFiles = files, extraBottom = if (selecting) 84.dp else 0.dp,
                        onLong = { v ->
                            selecting = true
                            selected = selected + v
                        },
                        onTap = { v ->
                            if (!selecting) vm.show(Sheet.Actions(listOf(vm.localItem(v))))
                            else selected = if (v in selected) selected - v else selected + v
                        },
                    )
                    1 -> PlaylistsList(vm)
                    else -> HistoryList(vm)
                }
            }
        }
        AnimatedVisibility(selecting, Modifier.align(Alignment.BottomCenter).padding(bottom = LocalBottom.current), enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
            SelectionBar(selected.size, "Choose", onClose = {
                selecting = false
                selected = emptyList()
            }) {
                vm.show(Sheet.Actions(vm.inOrder(selected).map(vm::localItem)))
                selecting = false
                selected = emptyList()
            }
        }
    }
}

@Composable
fun SelectionBar(count: Int, action: String, onClose: () -> Unit, onDone: () -> Unit) {
    Row(
        Modifier.padding(12.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Ink.Sheet).border(1.dp, Ink.Hair, RoundedCornerShape(28.dp)).padding(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BareButton(Glyph.Close, "Cancel", onClick = onClose)
        Text(if (count == 0) "Tap videos" else if (count == 1) "1 video" else "$count videos", Modifier.weight(1f).padding(start = 6.dp), style = Type.Row, color = Ink.Bone)
        Pill(action, main = true, enabled = count > 0, onClick = onDone)
    }
}

/** Every video on the phone, by folder. [selected] null means nothing is being selected. */
@Composable
fun PhoneVideosGrid(vm: MainViewModel, selected: List<LocalVideo>?, onFiles: () -> Unit, extraBottom: androidx.compose.ui.unit.Dp = 0.dp, onLong: (LocalVideo) -> Unit = {}, onTap: (LocalVideo) -> Unit) {
    val all by vm.phoneVideos.videos.collectAsStateWithLifecycle()
    val marks by vm.library.marks.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var refused by remember { mutableStateOf(false) }
    var folder by remember { mutableStateOf<String?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refused = !vm.phoneVideos.allowed
        vm.phoneVideos.refresh()
    }
    LaunchedEffect(Unit) { vm.phoneVideos.refresh() }

    val videos = all
    if (videos == null) {
        if (vm.phoneVideos.allowed) return
        EmptyState(Glyph.Phone, "Videos on this phone", "Let Rouge see your videos to list them here. They only ever go to your own TV.") {
            Pill(if (refused) "Open phone settings" else "Show my videos", Modifier.fillMaxWidth(), main = true) {
                if (refused) context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                else ask.launch(vm.phoneVideos.permissions)
            }
            Spacer(Modifier.height(10.dp))
            Pill("Pick files instead", Modifier.fillMaxWidth(), Glyph.Folder, onClick = onFiles)
        }
        return
    }
    if (videos.isEmpty()) {
        EmptyState(Glyph.Phone, "No videos yet", "Videos you download or record show up here.") {
            Pill("Pick files", icon = Glyph.Folder, onClick = onFiles)
            if (vm.phoneVideos.onlySome) WordButton("Choose which videos I can see") { ask.launch(vm.phoneVideos.permissions) }
        }
        return
    }
    val folders = remember(videos) { videos.groupingBy { it.folder }.eachCount().entries.filter { it.key.isNotEmpty() }.sortedByDescending { it.value }.map { it.key } }
    val shown = videos.filter { folder == null || it.folder == folder }
    LazyVerticalGrid(
        GridCells.Adaptive(150.dp), Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = Margin, end = Margin, bottom = LocalBottom.current + 24.dp + extraBottom),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (folders.size > 1) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("All", folder == null) { folder = null }
                    folders.take(12).forEach { f -> Chip(f, folder == f) { folder = f } }
                }
            }
        }
        items(shown, key = { it.uri.toString() }) { v ->
            val mark = marks["local:${v.uri}"]
            val picked = selected != null && v in selected
            Column(Modifier.press(onLong = { onLong(v) }) { onTap(v) }) {
                Artwork(
                    ref = ArtRef.of(v), modifier = Modifier.fillMaxWidth().aspectRatio(16 / 9f).then(if (picked) Modifier.border(3.dp, Ink.Red, RoundedCornerShape(16.dp)) else Modifier),
                    shape = RoundedCornerShape(16.dp), progress = mark?.takeIf { !it.finished }?.let { it.positionMs.toFloat() / it.durationMs } ?: 0f,
                ) {
                    if (selected != null) {
                        val at = selected.indexOf(v)
                        Box(
                            Modifier.align(Alignment.TopEnd).padding(8.dp).size(26.dp).clip(CircleShape).background(if (picked) Ink.Red else Color(0x99000000)).border(1.5.dp, Ink.Bone, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) { if (at >= 0) Icon(Glyph.Check, null, Modifier.size(16.dp), tint = Ink.Bone) }
                    }
                }
                Text(v.name.substringBeforeLast('.'), Modifier.padding(top = 8.dp), style = Type.Row, color = Ink.Bone, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(if (mark?.finished == true) joined(lengthOf(v.durationMs), "Watched") else lengthOf(v.durationMs), style = Type.Small, color = Ink.Soft)
            }
        }
        if (vm.phoneVideos.onlySome) {
            item(span = { GridItemSpan(maxLineSpan) }) { WordButton("Choose which videos I can see") { ask.launch(vm.phoneVideos.permissions) } }
        }
    }
}

@Composable
fun Chip(text: String, on: Boolean, onClick: () -> Unit) {
    Box(Modifier.heightIn(min = 48.dp).press(onClick = onClick), contentAlignment = Alignment.Center) {
        Text(
            text, Modifier.clip(CircleShape).background(if (on) Ink.Bone else Ink.Card).padding(horizontal = 16.dp, vertical = 8.dp),
            style = Type.Row, color = if (on) Ink.Black else Ink.Bone, maxLines = 1,
        )
    }
}

@Composable
private fun PlaylistsList(vm: MainViewModel) {
    val playlists by vm.library.playlists.collectAsStateWithLifecycle()
    val marks by vm.library.marks.collectAsStateWithLifecycle()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = LocalBottom.current + 24.dp)) {
        if (playlists.isEmpty()) {
            item {
                EmptyState(Glyph.Playlist, "No playlists yet", "Keep the episodes of a series together. Rouge remembers which one you reached, and the TV can play them on its own.") {
                    Pill("New playlist", icon = Glyph.Plus, main = true) { vm.show(Sheet.Name(emptyList())) }
                }
            }
        }
        items(playlists, key = { it.id }) { p ->
            val at = Series.nextIndex(p.items.map { it.key }, marks::get)
            VideoRow(
                p.items.getOrNull(at)?.let(ArtRef::of), p.name, episodeLine(p, marks), Modifier.animateItem(), icon = Glyph.Playlist,
                onLong = { vm.show(Sheet.PlaylistMenu(p.id)) }, onClick = { vm.open(Page.Playlist(p.id)) },
            ) { BareButton(Glyph.More, "More about ${p.name}", tint = Ink.Soft) { vm.show(Sheet.PlaylistMenu(p.id)) } }
        }
    }
}

@Composable
private fun HistoryList(vm: MainViewModel) {
    val history by vm.library.watch.collectAsStateWithLifecycle()
    var clearing by remember { mutableStateOf(false) }
    val dates = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = LocalBottom.current + 24.dp)) {
        if (history.isEmpty()) item { EmptyState(Glyph.History, "Nothing watched yet", "Videos you play on the TV show up here, so you can carry on where you stopped.") }
        items(history, key = { it.key }) { e ->
            val finished = ResumePolicy.isFinished(e.positionMs, e.durationMs)
            val entry = vm.historyItem(e)
            SwipeAway({ vm.removeFromHistory(e.key) }, Modifier.animateItem()) {
                VideoRow(
                    ArtRef.of(e), e.title,
                    joined(
                        if (e.isLive) "Live" else if (finished) "Watched" else if (MainViewModel.isUnfinished(e)) "${lengthOf(e.durationMs - e.positionMs)} left" else lengthOf(e.durationMs),
                        dates.format(Date(e.updatedAt)),
                    ),
                    progress = if (finished) 0f else e.progress,
                    onLong = { entry?.let { vm.show(Sheet.Actions(listOf(it), Origin.History(e.key))) } },
                    onClick = { entry?.let(vm::play) },
                ) { BareButton(Glyph.More, "More about ${e.title}", tint = Ink.Soft) { entry?.let { vm.show(Sheet.Actions(listOf(it), Origin.History(e.key))) } } }
            }
        }
        if (history.isNotEmpty()) {
            item {
                Box(Modifier.fillMaxWidth().padding(top = 12.dp), contentAlignment = Alignment.Center) {
                    WordButton(if (clearing) "Tap again to clear everything" else "Clear history") {
                        if (clearing) vm.clearWatched()
                        clearing = !clearing
                    }
                }
            }
        }
    }
}
