package com.zerobuffer.cast.ui

import com.zerobuffer.cast.protocol.Shows
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.Stable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.zerobuffer.cast.data.ArtRef
import com.zerobuffer.cast.graph
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Content starts and ends this far from the edges. */
val Margin = 20.dp

/** Pressing shrinks a control a little and lets it spring back. There are no ripples. */
@Composable
fun Modifier.press(label: String? = null, role: Role = Role.Button, enabled: Boolean = true, onLong: (() -> Unit)? = null, shrink: Float = 0.96f, onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) shrink else 1f, spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMediumLow), label = "press")
    val haptic = LocalHapticFeedback.current
    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .combinedClickable(
            source, null, enabled = enabled, role = role, onClickLabel = label,
            onLongClick = onLong?.let { act ->
                {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    act()
                }
            },
            onClick = onClick,
        )
}

@Composable
fun RoundButton(icon: ImageVector, label: String, modifier: Modifier = Modifier, size: Dp = 44.dp, dot: Color? = null, tint: Color = Ink.Bone, fill: Color = Ink.Card, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier.size(size.coerceAtLeast(48.dp)).press(enabled = enabled, shrink = 0.9f, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(size).clip(CircleShape).background(fill).border(1.dp, Ink.Hair, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(size * 0.5f), tint = if (enabled) tint else Ink.Faint)
        }
        if (dot != null) Box(Modifier.align(Alignment.TopEnd).padding(3.dp).size(12.dp).clip(CircleShape).background(Ink.Black).padding(2.dp).clip(CircleShape).background(dot))
    }
}

/** An icon without a circle, still 48 across for the thumb. */
@Composable
fun BareButton(icon: ImageVector, label: String, modifier: Modifier = Modifier, size: Dp = 24.dp, tint: Color = Ink.Bone, enabled: Boolean = true, onClick: () -> Unit) {
    Box(modifier.size(48.dp).press(enabled = enabled, shrink = 0.86f, onClick = onClick).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(size), tint = if (enabled) tint else Ink.Faint.copy(alpha = 0.5f))
    }
}

@Composable
fun Pill(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, main: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val ink = if (main) Ink.Black else Ink.Bone
    Row(
        modifier.heightIn(min = 48.dp).press(enabled = enabled, onClick = onClick).clip(CircleShape).background(if (main) Ink.Bone else Ink.Raised)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }.padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(20.dp), tint = ink)
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = Type.Button, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A plain word to tap, for lesser things. */
@Composable
fun WordButton(text: String, modifier: Modifier = Modifier, color: Color = Ink.RedText, onClick: () -> Unit) {
    Box(modifier.heightIn(min = 48.dp).press(onClick = onClick).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
        Text(text, style = Type.Row, color = color)
    }
}

@Composable
fun LargeTitle(text: String, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(start = Margin, end = Margin - 2.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f).semantics { heading() }, style = Type.Large, color = Ink.Bone)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), content = actions)
    }
}

@Composable
fun Section(text: String, detail: String? = null, action: String? = null, onAction: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = Margin, end = 8.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f).semantics { heading() }, style = Type.Section, color = Ink.Bone)
        if (detail != null) Text(detail, Modifier.padding(end = 12.dp), style = Type.Small, color = Ink.Soft)
        if (action != null) WordButton(action, onClick = onAction)
    }
}

/** A video's picture. Until there is one: the red ribbed glass, in the dark. */
@Composable
fun Artwork(ref: ArtRef?, modifier: Modifier = Modifier, shape: Shape = RoundedCornerShape(12.dp), progress: Float = 0f, icon: ImageVector = Glyph.Film, content: @Composable BoxScope.() -> Unit = {}) {
    val loader = LocalContext.current.graph.art
    var picture by remember(ref?.id) { mutableStateOf(ref?.let(loader::peek)) }
    LaunchedEffect(ref) { if (ref != null && !ref.isEmpty) loader.load(ref)?.let { picture = it } }
    Box(modifier.clip(shape).background(Ink.Card)) {
        Crossfade(picture, animationSpec = tween(220), label = "art") { bitmap ->
            if (bitmap != null) {
                Image(remember(bitmap) { bitmap.asImageBitmap() }, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Ribs(Modifier.fillMaxSize().graphicsLayer { alpha = 0.42f })
                    Icon(icon, null, Modifier.size(24.dp), tint = Ink.Bone.copy(alpha = 0.7f))
                }
            }
        }
        content()
        if (progress > 0f) {
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color(0x55FFFFFF))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(progress.coerceIn(0.02f, 1f)).background(Ink.Red))
            }
        }
    }
}

/** The ribbed glass of the TV's wallpaper, drawn. */
@Composable
fun Ribs(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val rib = 20.dp.toPx()
        drawRect(
            Brush.linearGradient(
                0f to Color(0xFF3D0403), 0.42f to Color(0xFFA40E0A), 0.66f to Color(0xFFC9120D), 1f to Color(0xFF4A0504),
                start = Offset.Zero, end = Offset(rib, 0f), tileMode = TileMode.Repeated,
            ),
        )
        drawRect(Brush.verticalGradient(0f to Color(0x33000000), 0.25f to Color(0x55000000), 1f to Color(0xE6000000)))
    }
}

/** One video in a list. */
@Composable
fun VideoRow(
    art: ArtRef?,
    title: String,
    detail: String,
    modifier: Modifier = Modifier,
    over: String? = null,
    progress: Float = 0f,
    icon: ImageVector = Glyph.Film,
    dim: Boolean = false,
    onLong: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier.fillMaxWidth().then(if (onClick != null) Modifier.press(onLong = onLong, shrink = 0.98f, onClick = onClick) else Modifier)
            .padding(start = Margin, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val (name, episode) = remember(title) { Shows.split(title) }
        val line = joined(episode, detail)
        Artwork(ref = art, modifier = Modifier.size(108.dp, 61.dp).graphicsLayer { alpha = if (dim) 0.5f else 1f }, progress = progress, icon = icon)
        Column(Modifier.weight(1f).padding(start = 14.dp, end = 8.dp)) {
            if (over != null) Text(over, style = Type.Small, color = Ink.RedText, maxLines = 1)
            Text(name, style = Type.Row, color = if (dim) Ink.Soft else Ink.Bone, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (line.isNotEmpty()) Text(line, Modifier.padding(top = 1.dp), style = Type.Small, color = Ink.Soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing()
    }
}

@Composable
fun Segmented(options: List<String>, selected: Int, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
    BoxWithConstraints(modifier.fillMaxWidth().height(44.dp).clip(CircleShape).background(Ink.Card).padding(3.dp)) {
        val part = maxWidth / options.size
        val x by animateDpAsState(part * selected, spring(dampingRatio = 0.82f, stiffness = 480f), label = "segment")
        Box(Modifier.offset { IntOffset(x.roundToPx(), 0) }.width(part).fillMaxHeight().clip(CircleShape).background(Ink.Raised).border(1.dp, Ink.Hair, CircleShape))
        Row(Modifier.fillMaxSize()) {
            options.forEachIndexed { i, text ->
                Box(
                    Modifier.weight(1f).fillMaxHeight().press(role = Role.Tab, onClick = { onSelect(i) }).semantics { this.selected = i == selected },
                    contentAlignment = Alignment.Center,
                ) { Text(text, style = Type.Row, color = if (i == selected) Ink.Bone else Ink.Soft, maxLines = 1) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SheetFrame(onDismiss: () -> Unit, title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Ink.Sheet,
        contentColor = Ink.Bone,
        scrimColor = Color(0xA6000000),
        shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
        dragHandle = { Box(Modifier.padding(top = 10.dp, bottom = 8.dp).size(38.dp, 5.dp).clip(CircleShape).background(Color(0x40FFFFFF))) },
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp)) {
            if (title != null) Text(title, Modifier.padding(horizontal = 24.dp, vertical = 10.dp).semantics { heading() }, style = Type.Section)
            content()
        }
    }
}

/** One thing to do, or to choose, in a sheet. */
@Composable
fun ActionRow(text: String, icon: ImageVector? = null, detail: String? = null, chosen: Boolean = false, danger: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val ink = if (!enabled) Ink.Faint else if (danger) Ink.RedText else Ink.Bone
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).press(enabled = enabled, shrink = 0.985f, onClick = onClick).semantics { if (chosen) selected = true }
            .padding(horizontal = 24.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(24.dp), tint = ink)
            Spacer(Modifier.width(18.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(text, style = Type.Row, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(detail, style = Type.Small, color = Ink.Soft)
        }
        if (chosen) Icon(Glyph.Check, null, Modifier.size(22.dp), tint = Ink.RedText)
    }
}

/** Rows that belong together, on one card. */
@Composable
fun Group(title: String? = null, note: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Margin, vertical = 10.dp)) {
        if (title != null) Text(title, Modifier.padding(start = 16.dp, bottom = 8.dp).semantics { heading() }, style = Type.Small, color = Ink.Soft)
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Ink.Card), content = content)
        if (note != null) Text(note, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = Type.Small, color = Ink.Soft)
    }
}

@Composable
fun Hairline(inset: Dp = 16.dp) {
    Box(Modifier.padding(start = inset).fillMaxWidth().height(1.dp).background(Ink.Hair))
}

@Composable
fun GroupRow(text: String, detail: String? = null, value: String? = null, color: Color = Ink.Bone, onClick: (() -> Unit)? = null, trailing: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 54.dp).then(if (onClick != null) Modifier.press(shrink = 0.985f, onClick = onClick) else Modifier).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(text, style = Type.Row, color = color)
            if (detail != null) Text(detail, style = Type.Small, color = Ink.Soft)
        }
        if (value != null) Text(value, Modifier.padding(start = 12.dp), style = Type.Row, color = Ink.Soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
        trailing()
    }
}

/** A switch in the app's own red. */
@Composable
fun Toggle(on: Boolean, label: String, onChange: (Boolean) -> Unit) {
    val x by animateDpAsState(if (on) 22.dp else 2.dp, spring(dampingRatio = 0.75f, stiffness = 700f), label = "toggle")
    val haptic = LocalHapticFeedback.current
    Box(
        Modifier.size(52.dp, 48.dp).press(role = Role.Switch) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onChange(!on)
        }.semantics {
            contentDescription = label
            selected = on
        },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(50.dp, 30.dp).clip(CircleShape).background(if (on) Ink.Red else Color(0xFF3A3031))) {
            Box(Modifier.offset { IntOffset(x.roundToPx(), 2.dp.roundToPx()) }.size(26.dp).clip(CircleShape).background(Ink.Bone))
        }
    }
}

@Composable
fun EmptyState(icon: ImageVector, title: String, text: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit = {}) {
    Column(modifier.fillMaxWidth().padding(horizontal = 36.dp, vertical = 36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, Modifier.size(44.dp), tint = Ink.Faint)
        Text(title, Modifier.padding(top = 16.dp), style = Type.Section, color = Ink.Bone, textAlign = TextAlign.Center)
        Text(text, Modifier.padding(top = 6.dp, bottom = 20.dp), style = Type.Body, color = Ink.Soft, textAlign = TextAlign.Center)
        content()
    }
}

@Composable
fun Busy(modifier: Modifier = Modifier, size: Dp = 22.dp, color: Color = Ink.Bone) {
    CircularProgressIndicator(modifier.size(size), color = color, strokeWidth = 2.dp, trackColor = Color.Transparent)
}

/**
 * How far something is dragged, and the spring that takes over when the finger lifts. The finger moves it at once
 * and not through a coroutine: a late movement would otherwise cut the spring off and leave it hanging halfway.
 */
@Stable
class Pull(private val scope: CoroutineScope) {
    var value by mutableFloatStateOf(0f)
        private set
    private var settling: Job? = null

    fun moveTo(to: Float) {
        settling?.cancel()
        value = to
    }

    fun settle(to: Float, spec: AnimationSpec<Float>, then: suspend () -> Unit = {}) {
        settling?.cancel()
        settling = scope.launch {
            animate(value, to, animationSpec = spec) { v, _ -> value = v }
            then()
        }
    }
}

@Composable
fun rememberPull(): Pull {
    val scope = rememberCoroutineScope()
    return remember { Pull(scope) }
}

/** Slide a row to the left to remove it. */
@Composable
fun SwipeAway(onRemove: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val x = rememberPull()
    val remove by rememberUpdatedState(onRemove) // rows above may have gone since: the place in the list must be today's
    val flick = with(LocalDensity.current) { 520.dp.toPx() }
    var width by remember { mutableStateOf(1) }
    val haptic = LocalHapticFeedback.current
    var armed by remember { mutableStateOf(false) }
    Box(modifier.fillMaxWidth()) {
        Box(Modifier.matchParentSize().graphicsLayer { alpha = if (x.value < -1f) 1f else 0f }.background(if (armed) Ink.Red else Ink.Raised).padding(end = 28.dp), contentAlignment = Alignment.CenterEnd) {
            Icon(Glyph.Trash, null, Modifier.size(24.dp), tint = Ink.Bone)
        }
        Box(
            Modifier.offset { IntOffset(x.value.roundToInt(), 0) }.fillMaxWidth().background(Ink.Black)
                .graphicsLayer { width = size.width.roundToInt().coerceAtLeast(1) }
                .draggable(
                    rememberDraggableState { d ->
                        x.moveTo((x.value + d).coerceAtMost(0f))
                        val now = x.value < -width * 0.34f
                        if (now != armed) {
                            armed = now
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    },
                    Orientation.Horizontal,
                    onDragStopped = { velocity ->
                        // Far enough, or a flick; moving back to the right at the end means "never mind".
                        if ((armed && velocity < flick) || (velocity < -flick && x.value < -width * 0.06f)) {
                            armed = true
                            x.settle(-width.toFloat(), tween(180)) {
                                remove()
                                // Still here, so it was not removed after all: bring it back.
                                delay(900)
                                armed = false
                                x.settle(0f, tween(180))
                            }
                        } else {
                            x.settle(0f, spring(dampingRatio = 0.8f, stiffness = 500f))
                        }
                    },
                ),
        ) { content() }
    }
}

/** What a page would be called: "archive.org". */
fun hostOf(url: String?): String = url.orEmpty().substringAfter("://").substringBefore('/').substringBefore('?').removePrefix("www.").removePrefix("m.")

/** "48 min", "1 h 52 min". */
fun lengthOf(ms: Long): String {
    val min = ((ms + 30_000) / 60_000).toInt()
    return when {
        ms <= 0 -> ""
        min < 1 -> "${ms / 1000} s"
        min < 60 -> "$min min"
        min % 60 == 0 -> "${min / 60} h"
        else -> "${min / 60} h ${min % 60} min"
    }
}

fun joined(vararg parts: String?): String = parts.filterNot { it.isNullOrBlank() }.joinToString(" · ")
