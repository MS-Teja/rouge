package com.zerobuffer.cast.ui

import androidx.compose.foundation.gestures.detectVerticalDragGestures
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

/** Lets the rows of a list be dragged by their handle. The new order counts once the finger lifts. */
@Stable
class DragOrder<T : Any>(val list: LazyListState, private val keyOf: (T) -> Any, private val haptic: HapticFeedback) {
    var dragged by mutableStateOf<Any?>(null)
        private set
    var offset by mutableFloatStateOf(0f)
        private set
    private var held by mutableStateOf<List<T>?>(null)
    private var from = -1
    /** Where the row was laid out when it last changed places; until that moves, the layout is behind. */
    private var staleAt: Int? = null

    fun shown(source: List<T>): List<T> = held ?: source

    fun start(item: T, source: List<T>) {
        held = source
        from = source.indexOf(item)
        dragged = keyOf(item)
        offset = 0f
        staleAt = null
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    private fun row() = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == dragged }

    fun drag(by: Float) {
        offset += by
        val items = held ?: return
        val me = row() ?: return
        if (staleAt == me.offset) return
        staleAt = null
        val top = me.offset + offset
        val middle = (top + me.size / 2).toInt()
        val over = list.layoutInfo.visibleItemsInfo.firstOrNull { r ->
            r.key != dragged && middle in r.offset..(r.offset + r.size) && items.any { keyOf(it) == r.key }
        } ?: return
        held = Series.moved(items, items.indexOfFirst { keyOf(it) == dragged }, items.indexOfFirst { keyOf(it) == over.key })
        staleAt = me.offset
        offset = top - if (over.offset > me.offset) over.offset + over.size - me.size else over.offset
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    /** Returns the move that was made, or null when the row is back where it was. */
    fun stop(): Pair<Int, Int>? {
        val to = held?.indexOfFirst { keyOf(it) == dragged } ?: -1
        dragged = null
        offset = 0f
        if (from < 0 || to < 0 || from == to) {
            held = null
            return null
        }
        return from to to
    }

    /** The list itself has the new order now. */
    fun settle() {
        if (dragged == null) held = null
    }

    /** Near the edge the list moves along. */
    suspend fun followEdges() {
        while (dragged != null) {
            withFrameNanos { }
            val me = row() ?: continue
            val top = me.offset + offset
            val end = list.layoutInfo.viewportEndOffset - list.layoutInfo.afterContentPadding
            val step = when {
                top < 60 -> -14f
                top + me.size > end - 20 -> 14f
                else -> 0f
            }
            if (step != 0f) {
                offset += list.scrollBy(step)
                staleAt = null
                drag(0f)
            }
        }
    }
}

@Composable
fun <T : Any> rememberDragOrder(source: List<T>, keyOf: (T) -> Any): DragOrder<T> {
    val list = rememberLazyListState()
    val haptic = LocalHapticFeedback.current
    val order = remember { DragOrder(list, keyOf, haptic) }
    LaunchedEffect(source) { order.settle() }
    LaunchedEffect(order.dragged) { order.followEdges() }
    return order
}

/** The two short lines at the end of a row that say "drag me". */
@Composable
fun <T : Any> DragHandle(order: DragOrder<T>, item: T, source: List<T>, label: String, onMove: (Int, Int) -> Unit) {
    val current by rememberUpdatedState(source)
    val move by rememberUpdatedState(onMove)
    Box(
        Modifier.size(48.dp, 61.dp).semantics { contentDescription = label }.pointerInput(item) {
            // Up and down only, so a slide to the left that starts here still removes the row.
            detectVerticalDragGestures(
                onDragStart = { order.start(item, current) },
                onDragEnd = { order.stop()?.let { (a, b) -> move(a, b) } },
                onDragCancel = { order.stop()?.let { (a, b) -> move(a, b) } },
            ) { change, by ->
                change.consume()
                order.drag(by)
            }
        },
        contentAlignment = Alignment.Center,
    ) { Icon(Glyph.Drag, null, Modifier.size(24.dp), tint = Ink.Faint) }
}

/** Lifts the dragged row; the others glide out of its way. */
@Composable
fun <T : Any> LazyItemScope.draggedRow(order: DragOrder<T>, key: Any): Modifier {
    val lifted = order.dragged == key
    val scale by animateFloatAsState(if (lifted) 1.03f else 1f, spring(stiffness = 600f), label = "lift")
    return if (lifted) {
        Modifier.zIndex(1f).graphicsLayer {
            translationY = order.offset
            scaleX = scale
            scaleY = scale
            shadowElevation = 24f
        }
    } else {
        Modifier.animateItem(fadeInSpec = tween(160), fadeOutSpec = tween(120), placementSpec = spring(dampingRatio = 0.85f, stiffness = 500f))
    }
}

/** What plays after this one. */
@Composable
fun QueueScreen(vm: MainViewModel) {
    val queue by vm.session.queue.collectAsStateWithLifecycle()
    val current by vm.session.current.collectAsStateWithLifecycle()
    val status by vm.router.status.collectAsStateWithLifecycle()
    val target by vm.router.target.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val playlists by vm.library.playlists.collectAsStateWithLifecycle()
    val marks by vm.library.marks.collectAsStateWithLifecycle()
    val order = rememberDragOrder(queue) { it.id }
    val rows = order.shown(queue)
    ScrollToTop(vm, AppTab.QUEUE, order.list)

    LazyColumn(Modifier.fillMaxSize(), state = order.list, contentPadding = PaddingValues(bottom = LocalBottom.current + 24.dp)) {
        item(key = "title") {
            LargeTitle("Queue") {
                RoundButton(Glyph.Plus, "Add videos") { vm.show(Sheet.AddToQueue) }
                if (queue.isNotEmpty()) RoundButton(Glyph.More, "More") { vm.show(Sheet.QueueMenu) }
            }
        }
        val now = current.takeIf { target != CastTarget.NONE }
        if (now != null) {
            item(key = "now") {
                VideoRow(
                    ArtRef.of(now, marks[now.historyKey]?.updatedAt ?: 0), now.title,
                    if (status.durationMs > 0 && !status.isLive) "${lengthOf(status.durationMs - status.positionMs)} left" else "",
                    over = if (status.state == PlaybackState.PAUSED) "Paused on TV" else "On TV now",
                    progress = if (status.durationMs > 0) status.positionMs.toFloat() / status.durationMs else 0f,
                    onClick = { vm.setNowPlaying(true) },
                ) { Bars(status.state == PlaybackState.PLAYING, Modifier.padding(end = 14.dp)) }
            }
        }
        if (queue.isEmpty()) {
            item(key = "empty") {
                EmptyState(Glyph.Queue, if (now == null) "Your queue is empty" else "Nothing after this", "Add videos from a website, your phone or a playlist. They play one after another.") {
                    Pill("Add videos", icon = Glyph.Plus, main = true) { vm.show(Sheet.AddToQueue) }
                }
            }
        } else {
            item(key = "next") {
                val length = queue.sumOf { it.durationMs }
                Section("Up next", detail = joined(if (queue.size == 1) "1 video" else "${queue.size} videos", lengthOf(length).takeIf { queue.all { it.durationMs > 0 } }))
            }
            if (now == null) {
                item(key = "play") {
                    Pill("Play on TV", Modifier.fillMaxWidth().padding(horizontal = Margin, vertical = 8.dp), icon = Glyph.PlayFull, main = true, onClick = vm::startQueue)
                }
            }
            items(rows, key = { it.id }) { entry ->
                val list = playlists.firstOrNull { it.id == entry.playlistId }
                SwipeAway({ vm.removeQueued(entry) }, draggedRow(order, entry.id)) {
                    VideoRow(
                        ArtRef.of(entry), entry.title,
                        joined(lengthOf(entry.durationMs), list?.name ?: if (entry.localUri != null) "Phone" else hostOf(entry.pageUrl)),
                        progress = marks[entry.historyKey]?.takeIf { !it.finished && it.durationMs > 0 }?.let { it.positionMs.toFloat() / it.durationMs } ?: 0f,
                        onLong = { vm.show(Sheet.Actions(listOf(entry), Origin.Queue)) },
                        onClick = { vm.playQueued(entry) },
                    ) { DragHandle(order, entry, queue, "Move ${entry.title}") { _, to -> vm.session.move(entry.id, to) } }
                }
            }
            item(key = "auto") {
                Group(note = "Slide a video to the left to remove it. Hold it for more.") {
                    GroupRow("Play one after another", "The next video starts 10 seconds after one ends") {
                        Toggle(settings.autoPlayNext, "Play one after another") { on -> vm.updateSettings { it.copy(autoPlayNext = on) } }
                    }
                }
            }
        }
    }
}

/** Three bars that move while something plays. */
@Composable
fun Bars(moving: Boolean, modifier: Modifier = Modifier) {
    val beat = if (moving) {
        val t = rememberInfiniteTransition(label = "bars")
        listOf(420, 560, 490).map { ms -> t.animateFloat(0.3f, 1f, infiniteRepeatable(tween(ms, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "bar") }
    } else {
        remember { listOf(0.4f, 0.4f, 0.4f).map { mutableFloatStateOf(it) } }
    }
    Canvas(modifier.size(20.dp)) {
        val w = size.width / 7
        beat.forEachIndexed { i, b ->
            val h = size.height * b.value
            drawRoundRect(Ink.Red, androidx.compose.ui.geometry.Offset(w * (0.5f + i * 2.2f), (size.height - h) / 2), androidx.compose.ui.geometry.Size(w * 1.3f, h), androidx.compose.ui.geometry.CornerRadius(w))
        }
    }
}

@Composable
fun ScrollToTop(vm: MainViewModel, tab: AppTab, state: LazyListState) {
    LaunchedEffect(tab) { vm.toTop.collect { if (it == tab) state.animateScrollToItem(0) } }
}
