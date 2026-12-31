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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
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
    busy: Boolean = false, message: String? = null,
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
            if (appear.haptics) view.performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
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

// Only travel beyond the newest message counts. Time spent holding has no effect.
internal const val KeyboardPullDp = 60f
internal class KeyboardPull {
    var cancelled = false
        private set
    var stage = 0
        private set
    private var highest = 0

    fun move(upDp: Float, acrossDp: Float): Boolean {
        if (cancelled || upDp < -8f || abs(acrossDp) > maxOf(36f, upDp)) {
            cancelled = true
            stage = 0
            return false
        }
        stage = when {
            upDp >= KeyboardPullDp -> 3
            upDp >= 40f -> 2
            upDp >= 20f -> 1
            else -> 0
        }
        if (stage <= highest) return false
        highest = stage
        return true
    }

    fun shouldOpen(released: Boolean) = released && !cancelled && stage == 3
}

// Only count rows actually scrolled by a user. IME resizing, incoming messages
// and automatic jumps to a search result must never dismiss the keyboard.
internal class KeyboardHistory {
    private var rows = 0
    private var hidden = false
    fun advance(delta: Int): Boolean {
        rows = (rows + delta).coerceAtLeast(0)
        if (hidden || rows < 3) return false
        hidden = true
        return true
    }
}

@Composable
internal fun Modifier.hideKeyboardInHistory(list: LazyListState, chat: Long, hide: () -> Unit): Modifier {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val ime = WindowInsets.ime
    val bars = WindowInsets.navigationBars
    val showing by remember(ime, bars, density) {
        derivedStateOf { ime.getBottom(density) > bars.getBottom(density) }
    }
    val dismiss by rememberUpdatedState(hide)
    if (!showing) return this
    val connection = remember(list, chat) {
        object : NestedScrollConnection {
            private val history = KeyboardHistory()
            private var before = 0
            private var fling = false
            private var touched = false
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                before = list.firstVisibleItemIndex
                if (source == NestedScrollSource.UserInput && available.y != 0f) touched = true
                return Offset.Zero
            }
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if ((source == NestedScrollSource.UserInput || fling) && consumed.y != 0f &&
                    history.advance(list.firstVisibleItemIndex - before)) dismiss()
                return Offset.Zero
            }
            override suspend fun onPreFling(available: Velocity): Velocity {
                fling = touched
                touched = false
                return Velocity.Zero
            }
            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                fling = false
                return Velocity.Zero
            }
        }
    }
    return nestedScroll(connection)
}

internal fun remainingLift(initial: Float, growth: Float, travel: Float): Float =
    if (travel <= 0f) 0f else (initial - growth.coerceAtLeast(0f) / travel).coerceIn(0f, initial)

@Composable
internal fun Modifier.pullForKeyboard(list: LazyListState, lift: MutableFloatState, enabled: Boolean, bottom: () -> Int, open: () -> Unit): Modifier {
    val settings = LocalAppearance.current
    val feedback = LocalHapticFeedback.current
    val currentOpen by rememberUpdatedState(open)
    val inset by rememberUpdatedState(bottom)
    var dragging by remember(list, enabled) { mutableStateOf(false) }
    val colors = DefaultDesign.colors
    val motion = VectorMotionSpec.strength(settings)
    val duration = VectorMotionSpec.duration(165, settings)
    var releaseId by remember(list, enabled) { mutableIntStateOf(0) }
    var handoff by remember(lift) { mutableIntStateOf(-1) }
    val travel = with(androidx.compose.ui.platform.LocalDensity.current) { 64.dp.toPx() * motion }
    LaunchedEffect(lift, dragging, releaseId) {
        if (!dragging && lift.floatValue > 0f) {
            if (handoff >= 0) {
                // The growing dock replaces the upward drag pixel for pixel.
                // Fall back to a normal reset if a hardware keyboard suppresses the IME.
                val initial = lift.floatValue
                val baseline = handoff
                withTimeoutOrNull(850L) {
                    snapshotFlow { inset() }.first { height ->
                        lift.floatValue = minOf(lift.floatValue, remainingLift(initial, (height - baseline).toFloat(), travel))
                        lift.floatValue <= 0f
                    }
                }
                handoff = -1
            }
            if (lift.floatValue <= 0f) return@LaunchedEffect
            animate(lift.floatValue, 0f, animationSpec = tween(duration, easing = FastOutSlowInEasing)) { v, _ ->
                lift.floatValue = v
            }
        }
    }
    val tickEnabled by rememberUpdatedState(settings.haptics && settings.hapticStrength > 0)
    DisposableEffect(lift) { onDispose { lift.floatValue = 0f } }
    val keyboardCue = Modifier.drawWithContent {
        drawContent()
        if (dragging) {
            val pull = lift.floatValue
            val opacity = (pull * 3f).coerceIn(0f, 1f)
            val left = center.x - 18.dp.toPx()
            val top = size.height - inset() - (28f + 17f * pull * motion).dp.toPx()
            val accent = colors.accent
            val outline = if (pull >= 1f) accent else colors.secondary
            drawRoundRect(colors.panel, Offset(left, top), Size(36.dp.toPx(), 24.dp.toPx()),
                CornerRadius(6.dp.toPx()), alpha = opacity * .94f)
            drawRoundRect(outline, Offset(left, top), Size(36.dp.toPx(), 24.dp.toPx()),
                CornerRadius(6.dp.toPx()), alpha = opacity, style = Stroke(1.5.dp.toPx()))
            for (row in 0..2) {
                val progress = (pull * 3f - row).coerceIn(0f, 1f)
                val ink = androidx.compose.ui.graphics.lerp(colors.secondary, accent, progress)
                val count = when (row) { 0 -> 6; 1 -> 5; else -> 1 }
                val width = if (row == 2) 16f else 3f
                for (key in 0 until count) {
                    val x = center.x + ((key - (count - 1) / 2f) * 5f - width / 2f).dp.toPx()
                    val y = top + (5 + row * 6).dp.toPx()
                    drawRoundRect(ink, Offset(x, y), Size(width.dp.toPx(), 3.dp.toPx()),
                        CornerRadius(1.dp.toPx()), alpha = opacity * (.35f + .65f * progress))
                }
            }
        }
    }
    val edge = remember(list) { EndScroll() }
    return then(keyboardCue).nestedScroll(edge).pointerInput(list, enabled, settings.haptics) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val start = awaitFirstDown(false, PointerEventPass.Initial)
            if (start.position.y >= size.height - inset() || start.position.y <= 56.dp.toPx()) return@awaitEachGesture
            var origin: Offset? = if (list.canScrollBackward) null else start.position
            edge.extra = 0f
            val gesture = KeyboardPull()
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
                        if ((!p.pressed && delta.y <= slop) || delta.y < -slop || abs(delta.x) > maxOf(slop, delta.y)) break
                        if (delta.y <= slop) continue
                        claimed = true
                        handoff = -1
                    }
                    val up = delta.y / density
                    val crossed = gesture.move(up, delta.x / density)
                    if (crossed && tickEnabled && (p.pressed || p.changedToUp())) {
                        feedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    if (gesture.cancelled) { p.consume(); break }
                    if (!p.pressed) {
                        val release = p.changedToUp() && event.type == PointerEventType.Release
                        p.consume()
                        if (gesture.shouldOpen(release)) {
                            handoff = inset()
                            currentOpen()
                        }
                        break
                    }
                    p.consume()
                    dragging = true
                    lift.floatValue = (up / KeyboardPullDp).coerceIn(0f, 1f)
                }
            } finally {
                if (claimed) {
                    dragging = false
                    releaseId++
                }
            }
        }
    }
}
