package com.vector.messenger.feature

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.vector.messenger.design.*
import com.vector.messenger.navigation.gesture.excludeModuleGestures
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.text.style.TextAlign

internal enum class OptionPage { All, Ghost, History, Safety }

internal class OptionRoute(val page: OptionPage, val show: (OptionPage) -> Unit)
internal val LocalOptionRoute = compositionLocalOf<OptionRoute?> { null }

@Composable
internal fun OptionHeading(text: String) {
    Row(Modifier.layoutId("heading").fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 11.dp, bottom = 3.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.labelLarge,
            color = DefaultDesign.colors.secondary)
        Spacer(Modifier.width(12.dp))
        DefaultRule(Modifier.weight(1f))
    }
}

@Composable
internal fun OptionBranch(name: String, hint: String, entry: ChatMenuEntry, enabled: Boolean) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(enabled = enabled,
        role = Role.Button, onClick = entry.click).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        DesignIcon(entry.icon, null, Modifier.size(DefaultDesign.iconSize), tint = SettingsIcons.tint(entry.icon))
        Text(name, Modifier.weight(1f), color = DefaultDesign.colors.text, style = MaterialTheme.typography.bodyMedium)
        Text(hint, Modifier.weight(1f), textAlign = TextAlign.End, color = DefaultDesign.colors.secondary,
            style = MaterialTheme.typography.bodySmall)
        DesignIcon(MaterialSymbols.ArrowBack, null, Modifier.size(16.dp).graphicsLayer { rotationZ = 180f },
            tint = DefaultDesign.colors.secondary)
    }
}

@Composable
internal fun EndOption(label: String, icon: ImageVector, destructive: Boolean, enabled: Boolean, action: () -> Unit) {
    val tint = when {
        !enabled -> DefaultDesign.colors.secondary
        destructive -> MaterialTheme.colorScheme.error
        else -> DefaultDesign.colors.text
    }
    Row(Modifier.fillMaxWidth().heightIn(min = DefaultDesign.minimumTarget)
        .clickable(enabled = enabled, role = Role.Button, onClick = action)
        .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(label, Modifier.weight(1f), textAlign = TextAlign.End, color = tint, style = MaterialTheme.typography.bodyMedium)
        DesignIcon(icon, null, Modifier.size(DefaultDesign.iconSize), tint = tint)
    }
}

@Composable
private fun ShortcutGrid(entries: List<ChatMenuEntry>, enabled: Boolean) {
    val style = LocalAppearance.current.composer
    Column {
        entries.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth()) {
                pair.forEach { item ->
                    key(item.label) {
                        ComposerControl(
                            icon = item.icon, description = item.label, onClick = item.click,
                            enabled = enabled && item !== pendingNotificationAction,
                            label = item.label, composerButton = true, customColor = style.buttons,
                            modifier = Modifier.weight(1f).height(48.dp)
                        )
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

internal fun closeByPull(distanceDp: Float) = distanceDp >= 70f

// Observe the residual distance in the same drag that brings the reversed list to
// its newest item. Never treat a fling or a programmatic scroll as a new pull.
private class EndScroll : NestedScrollConnection {
    var extra = 0f
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (source == NestedScrollSource.UserInput) extra = (-available.y).coerceAtLeast(0f)
        return Offset.Zero
    }
}

// Break at actual row boundaries. A short window or large font gets fixed pages
// rather than an inner scroll gesture competing with the menu drag.
internal fun menuBreaks(heights: List<Int>, headings: Set<Int>, room: Int): List<Int> {
    val pages = mutableListOf(0)
    var used = 0
    for (i in heights.indices) {
        val pair = heights[i] + (if (i in headings) heights.getOrNull(i + 1) ?: 0 else 0)
        if (used > 0 && used + pair > room) {
            pages += i
            used = 0
        }
        used += heights[i]
    }
    return pages
}

@Composable
private fun FixedOptions(
    page: OptionPage,
    header: @Composable () -> Unit, rows: @Composable () -> Unit,
) {
    val settings = LocalAppearance.current
    var selected by remember(page) { mutableIntStateOf(0) }
    val feedback = LocalHapticFeedback.current
    val step: (Int) -> Unit = {
        selected = it
        if (settings.haptics) feedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
    SubcomposeLayout(Modifier.fillMaxWidth()) { bounds ->
        val loose = bounds.copy(minHeight = 0)
        val barHeight = minOf(48.dp.roundToPx(), bounds.maxHeight / 3)
        val limit = (bounds.maxHeight - barHeight).coerceAtLeast(1)
        val items = subcompose("actions") {
            Box(Modifier.fillMaxWidth()) { header() }
            rows()
        }
        val labels = items.indices.filterTo(mutableSetOf()) { items[it].layoutId == "heading" }
        val sizes = items.map { it.measure(loose.copy(maxHeight = limit)) }
        val heights = sizes.map { it.height }
        val starts = if (heights.sum() <= bounds.maxHeight) listOf(0) else menuBreaks(heights, labels, limit)
        val current = selected.coerceIn(starts.indices)
        val first = starts[current]
        val end = starts.getOrElse(current + 1) { sizes.size }
        val controls = if (starts.size > 1) subcompose("pager") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                TextButton({ step(current - 1) }, enabled = current > 0) { Text("Previous") }
                Text("${current + 1} / ${starts.size}", color = DefaultDesign.colors.secondary)
                TextButton({ step(current + 1) }, enabled = current < starts.lastIndex) { Text("Next") }
            }
        }.single().measure(loose.copy(maxHeight = barHeight)) else null
        val height = heights.subList(first, end).sum() + (controls?.height ?: 0)
        layout(bounds.maxWidth, height.coerceIn(bounds.minHeight, bounds.maxHeight)) {
            var top = 0
            for (i in first until end) {
                sizes[i].placeRelative(0, top)
                top += sizes[i].height
            }
            controls?.placeRelative(0, top)
        }
    }
}

@Composable
internal fun GroupedOptions(
    visible: Boolean, title: String, dismiss: () -> Unit, shortcuts: List<ChatMenuEntry>,
    busy: Boolean = false, message: String? = null, fromPull: Boolean = false,
    messageProgress: MutableFloatState? = null,
    content: @Composable (OptionPage, (OptionPage) -> Unit) -> Unit,
) {
    val appear = LocalAppearance.current
    val shown = remember { MutableTransitionState(false) }
    shown.targetState = visible
    if (!shown.currentState && !shown.targetState && shown.isIdle) return
    val transition = updateTransition(shown, label = "Options")
    val progress = transition.animateFloat({
        tween(VectorMotionSpec.duration(if (targetState) 190 else 145, appear), easing = FastOutSlowInEasing)
    }, label = "Options visibility") { if (it) 1f else 0f }
    val haptic = LocalHapticFeedback.current
    val view = LocalView.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    var page by remember { mutableStateOf(OptionPage.All) }
    LaunchedEffect(visible) {
        if (visible) {
            page = OptionPage.All
            keyboard?.hide()
            if (appear.haptics && !fromPull) view.performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
        }
    }
    val show: (OptionPage) -> Unit = { next ->
        if (!busy && visible && next != page) {
            if (appear.haptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            page = next
        }
    }
    val back: () -> Unit = {
        if (!busy) {
            if (page == OptionPage.All) dismiss() else show(OptionPage.All)
        }
    }
    val interactive = visible
    val motion = VectorMotionSpec.strength(appear)
    var drag by remember { mutableFloatStateOf(0f) }
    var swipeExit by remember { mutableStateOf(false) }
    var tracking by remember { mutableStateOf(false) }
    var reset by remember { mutableIntStateOf(0) }
    val returnSpec: AnimationSpec<Float> = VectorMotionSpec.settle(appear)
    LaunchedEffect(tracking, reset, visible) {
        if (visible && !tracking && drag > 0f) {
            animate(drag, 0f, animationSpec = returnSpec) { y, _ -> drag = y.coerceAtLeast(0f) }
        }
    }
    LaunchedEffect(visible) {
        if (visible) { swipeExit = false; drag = 0f }
    }
    val latestDismiss by rememberUpdatedState(dismiss)
    val latestHaptics by rememberUpdatedState(appear.haptics)
    OptionWindow(back, progress, messageProgress) {
        Box(Modifier.fillMaxSize()
            .pointerInput(interactive, busy) {
                if (!interactive || busy) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(false, PointerEventPass.Initial)
                    var claimed = false
                    var ticked = false
                    var closing = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.singleOrNull() ?: break
                            if (change.id != down.id || change.isConsumed) break
                            val delta = change.position - down.position
                            val slop = viewConfiguration.touchSlop
                            if (!claimed) {
                                if (!change.pressed || delta.y < -slop || abs(delta.x) > maxOf(slop, delta.y)) break
                                if (delta.y <= slop) continue
                                claimed = true
                                tracking = true
                            }
                            val release = change.changedToUp() && event.type == PointerEventType.Release
                            change.consume()
                            drag = (delta.y - slop).coerceAtLeast(0f) * .78f
                            val passed = closeByPull(delta.y / density) && delta.y > abs(delta.x)
                            if (passed && !ticked) {
                                if (latestHaptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                ticked = true
                            }
                            if (!change.pressed) {
                                if (release && passed) {
                                    closing = true
                                    swipeExit = true
                                    latestDismiss()
                                }
                                break
                            }
                        }
                    } finally {
                        if (claimed) {
                            tracking = false
                            if (!closing) reset++
                        }
                    }
                }
            }.safeDrawingPadding().imePadding().excludeModuleGestures(),
            contentAlignment = Alignment.BottomCenter) {
            Box(Modifier.matchParentSize().clickable(remember { MutableInteractionSource() }, null,
                enabled = !busy && visible, onClickLabel = "Close menu", onClick = dismiss))
            Column(Modifier.graphicsLayer {
                val t = progress.value.coerceIn(0f, 1f)
                val travel = if (swipeExit) size.height + 24.dp.toPx() else 12.dp.toPx()
                translationY = (drag * t + travel * (1f - t)) * motion.coerceIn(0f, 1f)
                alpha = t
            }.pointerInput(interactive) {
                if (!interactive) awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            }.widthIn(max = 410.dp).fillMaxWidth().padding(horizontal = 13.dp, vertical = 10.dp)
                .semantics { paneTitle = title }) {
                FixedOptions(page, header = {
                    Column {
                        if (page == OptionPage.All) {
                            ShortcutGrid(shortcuts, !busy && interactive)
                        } else MenuAction("All options", MaterialSymbols.ArrowBack, enabled = !busy, action = back)
                        message?.let { Text(it, Modifier.padding(8.dp), color = DefaultDesign.colors.secondary) }
                    }
                }) {
                    CompositionLocalProvider(LocalOptionRoute provides OptionRoute(page, show)) {
                        content(page, show)
                    }
                }
            }
        }
    }
}

// Pure gesture decisions use pointer timestamps, independent of animation speed and frame rate.
internal const val OptionHoldMillis = 260L
internal fun optionDotStage(elapsed: Long) = when {
    elapsed < 0L -> 0
    elapsed < 100L -> 1
    elapsed < 200L -> 2
    else -> 3
}
internal class OptionPull {
    var since: Long? = null
        private set
    var cancelled = false
        private set
    fun move(upDp: Float, acrossDp: Float, time: Long) {
        if (cancelled) return
        if (upDp < -8f || abs(acrossDp) > maxOf(36f, upDp)) {
            cancelled = true
            since = null
        } else if (upDp < 46f) since = null
        else if (upDp >= 60f && since == null) since = time
    }
    fun ready(time: Long): Boolean = since?.let { !cancelled && time - it >= OptionHoldMillis } == true
}

@Composable
internal fun Modifier.pullForOptions(list: LazyListState, lift: MutableFloatState, enabled: Boolean, bottom: () -> Int, open: () -> Unit): Modifier {
    val settings = LocalAppearance.current
    val feedback = LocalHapticFeedback.current
    val currentOpen by rememberUpdatedState(open)
    val inset by rememberUpdatedState(bottom)
    var since by remember(list, enabled) { mutableStateOf<Long?>(null) }
    var phase by remember(list, enabled) { mutableFloatStateOf(0f) }
    var dragging by remember(list, enabled) { mutableStateOf(false) }
    val colors = DefaultDesign.colors
    val motion = VectorMotionSpec.strength(settings)
    val duration = VectorMotionSpec.duration(165, settings)
    var releaseId by remember(list, enabled) { mutableIntStateOf(0) }
    LaunchedEffect(lift, dragging, releaseId) {
        if (!dragging && lift.floatValue > 0f) {
            animate(lift.floatValue, 0f, animationSpec = tween(duration, easing = FastOutSlowInEasing)) { v, _ ->
                lift.floatValue = v
            }
        }
    }
    val tickEnabled by rememberUpdatedState(settings.haptics && settings.hapticStrength > 0)
    LaunchedEffect(since, enabled) {
        val start = since ?: return@LaunchedEffect
        var lastDot = 0
        do {
            withFrameNanos { now ->
                val elapsed = (now / 1_000_000L - start).coerceAtLeast(0L)
                phase = (elapsed / OptionHoldMillis.toFloat()).coerceIn(0f, 1f)
                val dot = optionDotStage(elapsed)
                if (dot > lastDot && since == start) {
                    lastDot = dot
                    if (tickEnabled) feedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
            }
        } while (phase < 1f)
    }
    DisposableEffect(lift, enabled) { onDispose { lift.floatValue = 0f } }
    val dots = Modifier.drawWithContent {
        drawContent()
        if (dragging) {
            val pull = lift.floatValue
            val done = phase >= 1f && since != null
            for (i in 0..2) {
                val t = ((phase * OptionHoldMillis - i * 100f) / 60f).coerceIn(0f, 1f)
                val hop = kotlin.math.sin(t * kotlin.math.PI).toFloat() * motion
                val point = Offset(center.x + (i - 1) * (6f + 8f * pull).dp.toPx(),
                    size.height - inset() - (24f + 10f * hop).dp.toPx())
                drawCircle(if (done) colors.online else colors.accent, (2.6f + hop).dp.toPx(), point,
                    alpha = (pull * 1.6f).coerceIn(0f, 1f))
            }
        }
    }
    val edge = remember(list) { EndScroll() }
    return then(dots).nestedScroll(edge).pointerInput(list, enabled, settings.haptics) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val start = awaitFirstDown(false, PointerEventPass.Initial)
            if (start.position.y >= size.height - inset() || start.position.y <= 56.dp.toPx()) return@awaitEachGesture
            var origin: Offset? = if (list.canScrollBackward) null else start.position
            edge.extra = 0f
            val gesture = OptionPull()
            var claimed = false
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val p = event.changes.singleOrNull() ?: break
                    if (p.id != start.id || p.isConsumed) break
                    if (origin == null && !list.canScrollBackward) origin = p.previousPosition + Offset(0f, edge.extra)
                    if (origin == null) {
                        if (!p.pressed) break
                        // Let LazyColumn finish this event before taking ownership of overflow.
                        edge.extra = 0f
                        awaitPointerEvent(PointerEventPass.Final)
                        if (list.canScrollBackward) continue
                        origin = p.position + Offset(0f, edge.extra)
                    }
                    if (list.canScrollBackward) break
                    val delta = origin - p.position
                    if (!claimed) {
                        val slop = viewConfiguration.touchSlop
                        if (!p.pressed || delta.y < -slop || abs(delta.x) > maxOf(slop, delta.y)) break
                        if (delta.y <= slop) continue
                        claimed = true
                    }
                    val up = delta.y / density
                    gesture.move(up, delta.x / density, p.uptimeMillis)
                    if (gesture.cancelled) { p.consume(); break }
                    if (!p.pressed) {
                        val release = p.changedToUp() && event.type == PointerEventType.Release
                        p.consume()
                        if (release && gesture.ready(p.uptimeMillis)) currentOpen()
                        break
                    }
                    p.consume()
                    dragging = true
                    lift.floatValue = (up / 60f).coerceIn(0f, 1f)
                    if (since != gesture.since) {
                        phase = 0f
                        since = gesture.since
                    }
                }
            } finally {
                if (claimed) {
                    since = null
                    phase = 0f
                    dragging = false
                    releaseId++
                }
            }
        }
    }
}
