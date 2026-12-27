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

/** A series: where you are, and every episode. */
@Composable
fun PlaylistScreen(vm: MainViewModel, id: String) {
    val playlists by vm.library.playlists.collectAsStateWithLifecycle()
    val marks by vm.library.marks.collectAsStateWithLifecycle()
    val current by vm.session.current.collectAsStateWithLifecycle()
    val p = playlists.firstOrNull { it.id == id }
    if (p == null) {
        LaunchedEffect(Unit) { vm.back() }
        return
    }
    val keys = p.items.map { it.key }
    val next = Series.nextIndex(keys, marks::get)
    val order = rememberDragOrder(p.items) { it.key ?: it.title }
    val watched = Series.watchedCount(keys, marks::get)
    val names = remember(p.items) { p.items.map { it.key ?: it.title }.zip(Series.episodeNames(p.items.map { it.title })).toMap() }

    LazyColumn(Modifier.fillMaxSize(), state = order.list, contentPadding = PaddingValues(bottom = LocalBottom.current + 24.dp)) {
        item(key = "top") {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                RoundButton(Glyph.Back, "Back", onClick = vm::back)
                RoundButton(Glyph.More, "More") { vm.show(Sheet.PlaylistMenu(id)) }
            }
        }
        item(key = "head") {
            Column(Modifier.fillMaxWidth().padding(horizontal = Margin), horizontalAlignment = Alignment.CenterHorizontally) {
                Artwork(ref = p.items.getOrNull(next)?.let(ArtRef::of), modifier = Modifier.fillMaxWidth(0.62f).aspectRatio(16 / 9f), shape = RoundedCornerShape(22.dp), icon = Glyph.Playlist)
                Text(p.name, Modifier.padding(top = 18.dp), style = Type.Title, color = Ink.Bone, textAlign = TextAlign.Center)
                Text(
                    joined(if (p.items.size == 1) "1 video" else "${p.items.size} videos", if (watched > 0) "$watched watched" else null, lengthOf(p.items.sumOf { it.durationMs }).takeIf { p.items.isNotEmpty() && p.items.all { it.durationMs > 0 } }),
                    Modifier.padding(top = 3.dp), style = Type.Small, color = Ink.Soft,
                )
                if (p.items.isEmpty()) {
                    EmptyState(Glyph.Film, "Nothing in it yet", "Add videos from this phone here, or choose “Add to playlist” on any video.") {
                        Pill("Add phone videos", icon = Glyph.Plus, main = true) { vm.show(Sheet.Pick(id)) }
                    }
                } else {
                    Row(Modifier.padding(top = 18.dp, bottom = 10.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Pill(if (Series.started(keys, marks::get)) "Resume ${names[p.items[next].key ?: p.items[next].title]}" else "Play", Modifier.weight(1f), Glyph.PlayFull, main = true) { vm.playPlaylist(id) }
                        Pill("Queue all", Modifier.weight(1f), Glyph.Queue) { vm.enqueue(vm.playlistItems(p).drop(next)) }
                    }
                }
            }
        }
        itemsIndexed(order.shown(p.items), key = { _, it -> it.key ?: it.title }) { i, item ->
            val mark = item.key?.let(marks::get)
            val playing = current?.historyKey == item.key && current != null
            val length = item.durationMs.takeIf { it > 0 } ?: mark?.durationMs ?: 0
            SwipeAway({ vm.removeFromPlaylist(id, i) }, draggedRow(order, item.key ?: item.title)) {
                VideoRow(
                    ArtRef.of(item), names[item.key ?: item.title] ?: item.title,
                    when {
                        mark?.finished == true -> joined(lengthOf(length), "Watched")
                        mark != null && mark.positionMs >= ResumePolicy.MIN_POSITION_MS -> "${lengthOf(mark.durationMs - mark.positionMs)} left"
                        else -> joined(lengthOf(length), if (item.localUri != null) "Phone" else hostOf(item.pageUrl ?: item.streamUrl))
                    },
                    over = if (playing) "On TV now" else if (i == next && Series.started(keys, marks::get)) "Next" else null,
                    progress = mark?.takeIf { !it.finished && it.durationMs > 0 }?.let { it.positionMs.toFloat() / it.durationMs } ?: 0f,
                    dim = mark?.finished == true && !playing,
                    onLong = { vm.playlistItems(p).getOrNull(i)?.let { vm.show(Sheet.Actions(listOf(it), Origin.Playlist(id, i))) } },
                    onClick = { vm.playPlaylist(id, i) },
                ) { DragHandle(order, item, p.items, "Move ${item.title}") { a, b -> vm.movePlaylistItem(id, a, b) } }
            }
        }
        if (p.items.isNotEmpty()) {
            item(key = "add") {
                Pill("Add phone videos", Modifier.fillMaxWidth().padding(horizontal = Margin, vertical = 14.dp), Glyph.Plus) { vm.show(Sheet.Pick(id)) }
            }
        }
    }
}
