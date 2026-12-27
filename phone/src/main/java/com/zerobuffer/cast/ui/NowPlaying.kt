package com.zerobuffer.cast.ui

import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import kotlin.math.abs

/** What's on the TV, in one line above the tabs. Tap or pull it up for everything else. */
@Composable
fun MiniPlayer(vm: MainViewModel, modifier: Modifier = Modifier) {
    val status by vm.router.status.collectAsStateWithLifecycle()
    val current by vm.session.current.collectAsStateWithLifecycle()
    val queue by vm.session.queue.collectAsStateWithLifecycle()
    val countdown by vm.session.countdown.collectAsStateWithLifecycle()
    val starting by vm.castProgress.collectAsStateWithLifecycle()
    val marks by vm.library.marks.collectAsStateWithLifecycle()
    val left = status.durationMs - status.positionMs
    val line = when {
        starting != null -> starting!!
        countdown != null -> "Next video in $countdown"
        status.state == PlaybackState.ERROR -> status.error ?: "It didn't play"
        status.isLive -> "Live"
        status.state == PlaybackState.BUFFERING -> "Loading…"
        status.state == PlaybackState.ENDED -> "Finished"
        status.durationMs > 0 -> joined(if (status.state == PlaybackState.PAUSED) "Paused" else null, "${lengthOf(left)} left")
        else -> "On TV"
    }
    Box(
        modifier.padding(horizontal = 10.dp).fillMaxWidth()
            .pointerInput(Unit) { detectVerticalDragGestures { _, dy -> if (dy < -12) vm.setNowPlaying(true) } }
            .press(label = "Open the remote", shrink = 0.985f) { vm.setNowPlaying(true) }
            .clip(RoundedCornerShape(20.dp)).background(Ink.Sheet).border(1.dp, Ink.Hair, RoundedCornerShape(20.dp)),
    ) {
        Row(Modifier.padding(start = 8.dp, end = 4.dp, top = 8.dp, bottom = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            Artwork(ref = current?.let { ArtRef.of(it, marks[it.historyKey]?.updatedAt ?: 0) }, modifier = Modifier.size(84.dp, 48.dp), shape = RoundedCornerShape(13.dp))
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                val (name, episode) = Shows.split(status.title.ifBlank { current?.title ?: "Your TV" })
                Text(name, style = Type.Row, color = Ink.Bone, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(joined(episode, line), style = Type.Small, color = if (status.state == PlaybackState.ERROR) Ink.RedText else Ink.Soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (starting != null || status.state == PlaybackState.BUFFERING) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { Busy() }
            else BareButton(if (status.state == PlaybackState.PLAYING) Glyph.PauseFull else Glyph.PlayFull, if (status.state == PlaybackState.PLAYING) "Pause" else "Play", size = 26.dp) { vm.router.control(ControlAction.TOGGLE) }
            if (queue.isNotEmpty()) BareButton(Glyph.NextFull, "Next video", size = 26.dp) { vm.session.playNext() }
        }
        if (status.durationMs > 0 && !status.isLive) {
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(2.5.dp).background(Color(0x22FFFFFF))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth((status.positionMs.toFloat() / status.durationMs).coerceIn(0f, 1f)).background(Ink.Red))
            }
        }
    }
}

/** The remote, over the whole screen. Pull it down to put it away. */
@Composable
fun NowPlaying(vm: MainViewModel) {
    val status by vm.router.status.collectAsStateWithLifecycle()
    val target by vm.router.target.collectAsStateWithLifecycle()
    val tv by vm.discovery.selected.collectAsStateWithLifecycle()
    val castName by vm.chromecast.deviceName.collectAsStateWithLifecycle()
    val current by vm.session.current.collectAsStateWithLifecycle()
    val queue by vm.session.queue.collectAsStateWithLifecycle()
    val countdown by vm.session.countdown.collectAsStateWithLifecycle()
    val starting by vm.castProgress.collectAsStateWithLifecycle()
    val marks by vm.library.marks.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val pulled = rememberPull()
    val open by vm.nowPlaying.collectAsStateWithLifecycle()
    LaunchedEffect(open) { if (open && pulled.value != 0f) pulled.settle(0f, spring(dampingRatio = 1f, stiffness = 420f)) } // opened again while it was closing
    val control: (ControlAction, Long) -> Unit = { a, v -> vm.router.control(a, v) }
    val pull = Modifier.draggable(
        rememberDraggableState { d -> pulled.moveTo((pulled.value + d).coerceAtLeast(0f)) }, Orientation.Vertical,
        onDragStopped = { v ->
            if (pulled.value > 260f || v > 1800f) vm.setNowPlaying(false)
            else pulled.settle(0f, spring(dampingRatio = 0.8f, stiffness = 420f))
        },
    )
    val where = if (target == CastTarget.CHROMECAST) castName ?: "Chromecast" else tv?.name ?: "TV"

    Box(
        Modifier.fillMaxSize().graphicsLayer { translationY = pulled.value }.clip(RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp)).background(Ink.Black)
            .pointerInput(Unit) { detectTapGestures { } },
        contentAlignment = Alignment.TopCenter,
    ) {
        Ribs(Modifier.fillMaxWidth().fillMaxHeight(0.72f).graphicsLayer { alpha = 0.96f })
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color(0x22000000), 0.34f to Color(0x66000000), 0.62f to Color(0xF2000000), 0.72f to Color.Black)))
        Column(
            Modifier.widthIn(max = 520.dp).fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.fillMaxWidth().then(pull), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(80.dp, 40.dp).press(label = "Close") { vm.setNowPlaying(false) }.semantics { contentDescription = "Close the remote" }, contentAlignment = Alignment.Center) {
                    Box(Modifier.size(40.dp, 5.dp).clip(CircleShape).background(Color(0x80FFFFFF)))
                }
                Artwork(
                    ref = current?.let { ArtRef.of(it, marks[it.historyKey]?.updatedAt ?: 0) }, shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.padding(top = 12.dp).fillMaxWidth().aspectRatio(16 / 9f).graphicsLayer {
                        val s = if (status.state == PlaybackState.PAUSED) 0.95f else 1f
                        scaleX = s
                        scaleY = s
                    },
                )
            }
            Row(Modifier.fillMaxWidth().padding(top = 26.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    val (name, episode) = Shows.split(status.title.ifBlank { current?.title ?: "Your TV" })
                    Text(name, style = Type.Title, color = Ink.Bone, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        starting ?: joined(episode, where, if (status.isLive) "Live" else null, status.videoInfo?.substringBefore(" · "), if (status.speed != 1f) "${trim(status.speed)}×" else null),
                        Modifier.padding(top = 3.dp), style = Type.Body, color = Ink.Bone.copy(alpha = 0.75f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                current?.let { c -> RoundButton(Glyph.More, "More") { vm.show(Sheet.Actions(listOf(c))) } }
            }
            status.error?.let { Text(it, Modifier.fillMaxWidth().padding(top = 10.dp), style = Type.Body, color = Ink.RedText) }

            Spacer(Modifier.height(18.dp))
            if (status.isLive) {
                val behind = ((status.durationMs - status.positionMs) / 1000).coerceAtLeast(0)
                Pill(if (behind > 15 && status.durationMs > 0) "Go live, ${formatTime(behind * 1000)} behind" else "You're live", Modifier.fillMaxWidth()) { control(ControlAction.GO_LIVE, 0) }
            } else {
                Scrubber(status) { control(ControlAction.SEEK, it) }
            }

            Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 22.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                Skip(Glyph.Back10, "Back 10 seconds") { control(ControlAction.SEEK_BY, -10_000) }
                Box(
                    Modifier.size(80.dp).press(shrink = 0.92f) { control(ControlAction.TOGGLE, 0) }.clip(CircleShape).background(Ink.Bone)
                        .semantics { contentDescription = if (status.state == PlaybackState.PLAYING) "Pause" else "Play" },
                    contentAlignment = Alignment.Center,
                ) {
                    if (status.state == PlaybackState.BUFFERING || starting != null) Busy(size = 32.dp, color = Ink.Black)
                    else AnimatedContent(status.state == PlaybackState.PLAYING, transitionSpec = { (scaleIn(initialScale = 0.7f) + fadeIn()) togetherWith (scaleOut(targetScale = 0.7f) + fadeOut()) }, label = "play") {
                        Icon(if (it) Glyph.PauseFull else Glyph.PlayFull, null, Modifier.size(38.dp), tint = Ink.Black)
                    }
                }
                Skip(Glyph.Forward10, "Forward 10 seconds") { control(ControlAction.SEEK_BY, 10_000) }
            }
            Volume(vm, status)
            Row(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Round(Glyph.Subtitles, "Subtitles", on = status.subtitlesOn) { vm.show(Sheet.Subtitles) }
                Round(Glyph.Audio, "Sound, picture") { vm.show(Sheet.Audio) }
                Round(Glyph.Speed, "Speed", on = status.speed != 1f, enabled = !status.isLive) { vm.show(Sheet.Speed) }
                Round(Glyph.StopFull, "Stop") {
                    control(ControlAction.STOP, 0)
                    vm.setNowPlaying(false)
                }
            }
            Spacer(Modifier.height(24.dp))
            val next = queue.firstOrNull()
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Ink.Sheet)) {
                if (next == null) {
                    ActionRow("Add what plays next", Glyph.Plus) { vm.show(Sheet.AddToQueue) }
                } else {
                    Row(
                        Modifier.fillMaxWidth().press(shrink = 0.98f) {
                            vm.setNowPlaying(false)
                            vm.setTab(AppTab.QUEUE)
                        }.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Artwork(ref = ArtRef.of(next), modifier = Modifier.size(96.dp, 54.dp), shape = RoundedCornerShape(14.dp))
                        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                            Text(countdown?.let { "Up next in $it" } ?: if (queue.size > 1) "Up next, then ${queue.size - 1} more" else "Up next", style = Type.Small, color = if (countdown != null) Ink.RedText else Ink.Soft)
                            Text(Shows.split(next.title).let { (name, episode) -> joined(name, episode) }, style = Type.Row, color = Ink.Bone, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (countdown != null) BareButton(Glyph.Close, "Don't play it") { vm.session.cancelCountdown() }
                        BareButton(Glyph.NextFull, "Play it now", size = 26.dp) { vm.session.playNext() }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

fun trim(speed: Float): String = if (speed % 1f == 0f) speed.toInt().toString() else speed.toString()

@Composable
private fun Skip(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Box(Modifier.size(72.dp).press(shrink = 0.86f, onClick = onClick).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(44.dp), tint = Ink.Bone)
        Text("10", Modifier.padding(top = 5.dp), style = Type.Tab, color = Ink.Bone)
    }
}

@Composable
private fun Round(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, on: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    Column(Modifier.width(82.dp).press(enabled = enabled, shrink = 0.92f, onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(56.dp).clip(CircleShape).background(if (on) Ink.Bone else Ink.Card).border(1.dp, Ink.Hair, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(24.dp), tint = if (on) Ink.Black else if (enabled) Ink.Bone else Ink.Faint)
        }
        Text(label, Modifier.padding(top = 7.dp), style = Type.Small, color = Ink.Soft, maxLines = 1)
    }
}

/** The line of time. It grows under the finger, and only jumps when you let go. */
@Composable
private fun Scrubber(status: PlayerStatus, onSeek: (Long) -> Unit) {
    val duration = status.durationMs
    var held by remember { mutableStateOf<Float?>(null) }
    /** Where we sent the TV, until it says it's there. */
    var asked by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(asked) {
        if (asked != null) {
            kotlinx.coroutines.delay(2_500)
            asked = null
        }
    }
    asked?.let { if (abs(status.positionMs - it) < 3_000) asked = null }
    val at = held ?: if (duration > 0) ((asked ?: status.positionMs).toFloat() / duration).coerceIn(0f, 1f) else 0f
    val thick by animateDpAsState(if (held != null) 14.dp else 7.dp, spring(stiffness = 700f), label = "line")
    val haptic = LocalHapticFeedback.current
    fun done() {
        held?.let {
            val ms = (it * duration).toLong()
            asked = ms
            onSeek(ms)
        }
        held = null
    }
    Column(Modifier.fillMaxWidth()) {
        Box(
            Modifier.fillMaxWidth().height(40.dp)
                .semantics {
                    contentDescription = "Position"
                    stateDescription = "${formatTime((at * duration).toLong())} of ${formatTime(duration)}"
                    progressBarRangeInfo = ProgressBarRangeInfo(at, 0f..1f)
                    setProgress { onSeek((it * duration).toLong()); true }
                }
                .pointerInput(duration) {
                    if (duration <= 0) return@pointerInput
                    detectTapGestures { p ->
                        held = (p.x / size.width).coerceIn(0f, 1f)
                        done()
                    }
                }
                .pointerInput(duration) {
                    if (duration <= 0) return@pointerInput
                    var from = 0f
                    detectHorizontalDragGestures(
                        onDragStart = {
                            from = ((asked ?: status.positionMs).toFloat() / duration).coerceIn(0f, 1f)
                            held = from
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        },
                        onDragEnd = ::done, onDragCancel = { held = null },
                    ) { change, dx ->
                        change.consume()
                        held = ((held ?: from) + dx / size.width).coerceIn(0f, 1f)
                    }
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(Modifier.fillMaxWidth().height(thick).clip(CircleShape).background(Color(0x40FFFFFF))) {
                if (duration > 0) Box(Modifier.fillMaxHeight().fillMaxWidth((status.bufferedPositionMs.toFloat() / duration).coerceIn(0f, 1f)).background(Color(0x33FFFFFF)))
                Box(Modifier.fillMaxHeight().fillMaxWidth(at).background(if (held != null) Ink.Red else Ink.Bone))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            val ms = (at * duration).toLong()
            Text(formatTime(ms), style = Type.Small, color = if (held != null) Ink.Bone else Ink.Soft)
            Text(if (duration > 0) "-" + formatTime(duration - ms) else "", style = Type.Small, color = if (held != null) Ink.Bone else Ink.Soft)
        }
    }
}

@Composable
private fun Volume(vm: MainViewModel, status: PlayerStatus) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (vm.canSetVolume() && status.volumePercent >= 0) {
            var held by remember { mutableStateOf<Float?>(null) }
            var asked by remember { mutableStateOf<Float?>(null) }
            LaunchedEffect(status.volumePercent) { asked = null }
            val at = held ?: asked ?: (status.volumePercent / 100f)
            Icon(Glyph.Volume, null, Modifier.size(22.dp), tint = Ink.Soft)
            Box(
                Modifier.weight(1f).padding(start = 14.dp).height(40.dp)
                    .semantics {
                        contentDescription = "TV volume"
                        progressBarRangeInfo = ProgressBarRangeInfo(at, 0f..1f)
                        setProgress { vm.setVolume((it * 100).toInt()); true }
                    }
                    .pointerInput(Unit) {
                        var sent = -1
                        detectHorizontalDragGestures(
                            onDragStart = { held = asked ?: (vm.router.status.value.volumePercent / 100f) },
                            onDragEnd = {
                                asked = held
                                held = null
                            },
                            onDragCancel = { held = null },
                        ) { change, dx ->
                            change.consume()
                            held = ((held ?: 0f) + dx / size.width).coerceIn(0f, 1f)
                            val now = (held!! * 25).toInt() * 4
                            if (now != sent) {
                                sent = now
                                vm.setVolume(now)
                            }
                        }
                    },
                contentAlignment = Alignment.CenterStart,
            ) {
                Box(Modifier.fillMaxWidth().height(if (held != null) 12.dp else 6.dp).clip(CircleShape).background(Color(0x33FFFFFF))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(at.coerceIn(0f, 1f)).background(Ink.Bone.copy(alpha = 0.85f)))
                }
            }
        } else {
            Spacer(Modifier.weight(1f))
            BareButton(Glyph.Minus, "Volume down") { vm.router.control(ControlAction.VOLUME_DOWN) }
            Icon(Glyph.Volume, null, Modifier.padding(horizontal = 18.dp).size(24.dp), tint = Ink.Soft)
            BareButton(Glyph.Plus, "Volume up") { vm.router.control(ControlAction.VOLUME_UP) }
            Spacer(Modifier.weight(1f))
        }
    }
}
