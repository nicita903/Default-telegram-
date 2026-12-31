package com.vector.messenger.feature

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.unit.IntOffset

internal enum class OptionPage { Quick, All, Ghost, History, Safety }
internal val OptionPage.showsShortcuts: Boolean
    get() = this == OptionPage.Quick || this == OptionPage.All

internal fun OptionPage.backPage(): OptionPage? = when (this) {
    OptionPage.Quick -> null
    OptionPage.All -> OptionPage.Quick
    else -> OptionPage.All
}

internal class OptionRoute(val page: OptionPage, val show: (OptionPage) -> Unit)
internal val LocalOptionRoute = compositionLocalOf<OptionRoute?> { null }

@Composable
internal fun OptionHeading(text: String) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 17.dp, bottom = 4.dp),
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
        Text(hint, Modifier.weight(1f, fill = false), color = DefaultDesign.colors.secondary,
            style = MaterialTheme.typography.bodySmall)
        DesignIcon(MaterialSymbols.ArrowBack, null, Modifier.size(16.dp).graphicsLayer { rotationZ = 180f },
            tint = DefaultDesign.colors.secondary)
    }
}

@Composable
private fun ShortcutGrid(entries: List<ChatMenuEntry>, enabled: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        entries.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { item -> key(item.label) {
                    val source = remember { MutableInteractionSource() }
                    val pressed by source.collectIsPressedAsState()
                    Row(Modifier.weight(1f).heightIn(min = 53.dp)
                        .defaultButtonSurface(pressed, enabled = enabled)
                        .clickable(source, null, enabled = enabled, role = Role.Button, onClick = item.click)
                        .padding(horizontal = 9.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally)) {
                        DesignIcon(item.icon, null, Modifier.size(22.dp), tint = DefaultDesign.colors.text)
                        Text(item.label, color = DefaultDesign.colors.text, style = MaterialTheme.typography.labelLarge)
                    }
                } }
            }
        }
    }
}

// Travel is measured in pixels, velocity in pixels per second. A reversal disarms
// the threshold before release. A short intentional flick can skip the long pull.
internal fun optionCommit(travel: Float, velocity: Float, threshold: Float, armed: Boolean): Boolean {
    if (travel <= 0f || velocity < -threshold * 12f) return false
    return travel >= threshold * (if (armed) .72f else 1f) ||
        (travel >= threshold * .30f && velocity >= threshold * 10f)
}

private class MenuTravel {
    val settled = Animatable(0f)
    var drag by mutableStateOf<Float?>(null)
    var height = 0
    var job: Job? = null
    val fraction get() = (drag ?: settled.value).coerceIn(0f, 1f)

    fun finish(scope: CoroutineScope, goal: Float, velocity: Float, duration: Int) {
        val from = fraction
        job?.cancel()
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            settled.snapTo(from)
            drag = null
            if (duration == 0) settled.snapTo(goal)
            else {
                val speed = 320f / duration.coerceAtLeast(1)
                settled.animateTo(goal, spring(dampingRatio = .95f, stiffness = 320f * speed * speed),
                    initialVelocity = velocity.coerceIn(-3.5f, 3.5f))
            }
        }
    }
}

@Composable
internal fun GroupedOptions(
    visible: Boolean, title: String, dismiss: () -> Unit, shortcuts: List<ChatMenuEntry>,
    busy: Boolean = false, message: String? = null,
    content: @Composable ColumnScope.(OptionPage, (OptionPage) -> Unit) -> Unit,
) {
    val appear = LocalAppearance.current
    val shown = remember { MutableTransitionState(false) }
    shown.targetState = visible
    if (!shown.currentState && !shown.targetState) return
    val transition = updateTransition(shown, label = "Options")
    val reveal by transition.animateFloat({
        tween(VectorMotionSpec.duration(if (targetState) 235 else 165, appear), easing = LinearOutSlowInEasing)
    }, label = "Menu blur") { if (it) 1f else 0f }
    val haptic = LocalHapticFeedback.current
    val view = LocalView.current
    LaunchedEffect(visible) {
        if (visible && appear.haptics) view.performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
    }
    val scope = rememberCoroutineScope()
    val travel = remember { MenuTravel() }
    var page by remember { mutableStateOf(OptionPage.Quick) }
    val root = page.showsShortcuts
    val scroll = rememberScrollState()
    val duration = VectorMotionSpec.duration(320, appear)
    val strength = VectorMotionSpec.strength(appear)
    val tick: () -> Unit = {
        if (appear.haptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
    val navigate: (OptionPage, Float, Boolean) -> Unit = { next, velocity, feedback ->
        if (!busy && visible) {
            if (feedback && next != page) tick()
            travel.finish(scope, if (next == OptionPage.Quick) 0f else 1f, velocity, duration)
            page = next
        }
    }
    val show: (OptionPage) -> Unit = { navigate(it, 0f, true) }
    val back: () -> Unit = { if (!busy) page.backPage()?.let(show) ?: dismiss() }
    val currentNavigate by rememberUpdatedState(navigate)
    val currentDismiss by rememberUpdatedState(dismiss)
    val currentTick by rememberUpdatedState(tick)
    var downPull by remember { mutableFloatStateOf(0f) }
    val downOffset by animateFloatAsState(downPull, if (downPull == 0f) VectorMotionSpec.settle(appear) else snap(),
        label = "Return gesture")
    LaunchedEffect(page) { scroll.scrollTo(0) }
    DefaultFloatingOverlay(back, transitionProgress = reveal) {
        // Keep input coordinates fixed even as the bottom-aligned menu grows under the finger.
        Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding().excludeModuleGestures()
            .pointerInput(page, busy, visible, duration) {
                if (busy || !visible) return@pointerInput
                val threshold = 56.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(false, PointerEventPass.Initial)
                    val canReturn = scroll.value == 0 && !scroll.isScrollInProgress
                    val tracker = VelocityTracker()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    var claimed = false
                    var expanding = false
                    var folding = false
                    var origin = 0f
                    var armed = false
                    var ticked = false
                    var released = false
                    val span = travel.height.coerceAtLeast(1).toFloat()
                    try {
                        while (true) {
                            val p = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                            if (p.id != down.id || p.isConsumed) break
                            tracker.addPosition(p.uptimeMillis, p.position)
                            val d = p.position - down.position
                            val slop = viewConfiguration.touchSlop
                            if (!claimed) {
                                if (abs(d.x) > slop && abs(d.x) > abs(d.y)) break
                                if (abs(d.y) <= slop) {
                                    if (!p.pressed) break
                                    continue
                                }
                                expanding = d.y < 0f
                                if ((expanding && page != OptionPage.Quick) || (!expanding && !canReturn)) break
                                folding = expanding || page == OptionPage.All
                                claimed = true
                                if (folding) {
                                    origin = travel.fraction
                                    travel.job?.cancel()
                                    travel.drag = origin
                                }
                            }
                            p.consume()
                            val direction = if (expanding) -1f else 1f
                            val distance = (d.y * direction - slop).coerceAtLeast(0f)
                            if (folding) travel.drag = (origin - direction * distance / span).coerceIn(0f, 1f)
                            else downPull = distance.coerceAtMost(2f * threshold) * .42f
                            armed = optionCommit(distance, 0f, threshold, armed)
                            if (armed && !ticked) { currentTick(); ticked = true }
                            if (!p.pressed) {
                                val speed = tracker.calculateVelocity().y
                                val commit = optionCommit(distance, direction * speed, threshold, armed)
                                released = true
                                if (commit && !ticked) currentTick()
                                val next = when {
                                    !commit -> page
                                    expanding -> OptionPage.All
                                    else -> page.backPage()
                                }
                                if (next == null) currentDismiss()
                                else currentNavigate(next, if (folding && commit) -speed / span else 0f, false)
                                break
                            }
                        }
                    } finally {
                        downPull = 0f
                        if (claimed && folding && !released) {
                            travel.finish(scope, if (page == OptionPage.Quick) 0f else 1f, 0f, duration)
                        }
                    }
                }
            }, contentAlignment = Alignment.BottomCenter) {
            Box(Modifier.matchParentSize().clickable(remember { MutableInteractionSource() }, null,
                enabled = !busy, onClickLabel = "Close menu", onClick = dismiss))
            Column(Modifier.widthIn(max = 410.dp).fillMaxWidth().padding(horizontal = 13.dp, vertical = 10.dp)
                .graphicsLayer {
                    alpha = reveal
                    translationY = ((1f - reveal) * 46.dp.toPx() + downOffset) * strength
                    scaleX = 1f - .036f * (1f - reveal) * strength
                    scaleY = scaleX
                    transformOrigin = TransformOrigin(.5f, 1f)
                }.semantics {
                    paneTitle = title
                    if (page == OptionPage.Quick) expand { show(OptionPage.All); true }
                    else collapse { back(); true }
                }) {
                if (root) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = !busy, role = Role.Button) {
                        show(if (page == OptionPage.Quick) OptionPage.All else OptionPage.Quick)
                    }, horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically) {
                        DesignIcon(MaterialSymbols.ArrowBack, null, Modifier.size(16.dp).graphicsLayer {
                            rotationZ = 90f - 180f * travel.fraction
                        }, tint = DefaultDesign.colors.secondary)
                        Text(if (page == OptionPage.Quick) "All options" else "Quick actions",
                            color = DefaultDesign.colors.text, style = MaterialTheme.typography.labelLarge)
                    }
                    ShortcutGrid(shortcuts, !busy)
                } else {
                    MenuAction("All options", MaterialSymbols.ArrowBack, enabled = !busy, action = back)
                }
                message?.let { Text(it, Modifier.padding(12.dp), color = DefaultDesign.colors.secondary) }
                val body = if (root) OptionPage.All else page
                // Measure once at natural height. Only the visible portion contributes to the
                // column's height, keeping the shortcuts and rows on exactly the same timeline.
                Box(Modifier.weight(1f, fill = false).fillMaxWidth().clipToBounds()
                    .then(if (page == OptionPage.Quick) Modifier.clearAndSetSemantics {} else Modifier)
                    .layout { measurable, constraints ->
                        val child = measurable.measure(constraints)
                        val f = if (root) travel.fraction else 1f
                        if (root) travel.height = child.height
                        layout(child.width, (child.height * f).roundToInt().coerceIn(0, child.height)) {
                            child.placeRelative(0, 0)
                        }
                    }.verticalScroll(scroll)) {
                    key(body) {
                        val entrance = remember { Animatable(if (root && page == OptionPage.Quick) 1f else 0f) }
                        LaunchedEffect(Unit) { entrance.animateTo(1f, tween(VectorMotionSpec.duration(175, appear))) }
                        CompositionLocalProvider(LocalOptionRoute provides OptionRoute(body, show)) {
                            Column(Modifier.fillMaxWidth().graphicsLayer {
                                val f = if (root) travel.fraction else 1f
                                alpha = entrance.value * (f * 4f).coerceIn(0f, 1f)
                                translationY = (1f - entrance.value) * 12.dp.toPx() * strength
                            }) { content(body, show) }
                        }
                    }
                }
            }
        }
    }
}

// The timeline is reversed. Index zero is the newest row, and the composer covers its lower padding.
@Composable
internal fun Modifier.pullForOptions(list: LazyListState, enabled: Boolean, bottom: () -> Int, open: () -> Unit): Modifier {
    val settings = LocalAppearance.current
    val feedback = LocalHapticFeedback.current
    val currentOpen by rememberUpdatedState(open)
    val inset by rememberUpdatedState(bottom)
    var progress by remember(list, enabled) { mutableFloatStateOf(0f) }
    var holding by remember(list, enabled) { mutableStateOf(false) }
    val hold by animateFloatAsState(if (holding) 1f else 0f,
        if (holding) tween(410, easing = LinearEasing) else snap(), label = "Hold indicator")
    val blur by animateFloatAsState(progress, if (progress > 0f) snap() else
        tween(VectorMotionSpec.duration(180, settings)), label = "Pull blur")
    if (blur > 0f) RegisterFloatingBackdrop(blur)
    if (progress > 0f) {
        val gap = with(androidx.compose.ui.platform.LocalDensity.current) { 12.dp.roundToPx() }
        Popup(alignment = Alignment.BottomCenter, offset = IntOffset(0, -inset() - gap),
            properties = PopupProperties(focusable = false, dismissOnBackPress = false,
                dismissOnClickOutside = false)) {
            val colors = DefaultDesign.colors
            Row(Modifier.graphicsLayer {
                alpha = (progress * 4f).coerceIn(0f, 1f)
                translationY = (1f - alpha) * gap
            }.defaultButtonSurface(false).padding(horizontal = 14.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.size(18.dp)) {
                    val stroke = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx())
                    drawCircle(colors.secondary.copy(alpha = .35f), style = stroke)
                    drawArc(colors.accent, -90f, 360f * (if (holding) .45f + .55f * hold else progress),
                        useCenter = false, style = stroke)
                }
                Text(if (holding) "Hold for options" else "Pull up for options",
                    color = colors.text, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
    return pointerInput(list, enabled, settings.haptics) {
        if (!enabled) return@pointerInput
        val threshold = 52.dp.toPx()
        awaitEachGesture {
            val start = awaitFirstDown(false, PointerEventPass.Initial)
            if (list.canScrollBackward || list.isScrollInProgress || start.position.y >= size.height - inset()) return@awaitEachGesture
            try {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                    if (change.id != start.id || !change.pressed || change.isConsumed || list.canScrollBackward) break
                    val d = start.position - change.position
                    if (d.y < -viewConfiguration.touchSlop || abs(d.x) > maxOf(viewConfiguration.touchSlop, d.y * .75f)) break
                    if (d.y <= viewConfiguration.touchSlop) { progress = 0f; continue }
                    change.consume()
                    progress = (d.y / threshold).coerceIn(0f, 1f) * .48f
                    if (d.y < threshold) continue
                    if (settings.haptics) feedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    holding = true
                    val cancelled = withTimeoutOrNull(410L) {
                        while (true) {
                            val held = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                            val delta = start.position - held.position
                            if (!held.pressed || held.id != start.id || held.isConsumed ||
                                delta.y < threshold * .8f || abs(delta.x) > delta.y * .75f || list.canScrollBackward) break
                            held.consume()
                        }
                        true
                    }
                    if (cancelled == null && !list.canScrollBackward) {
                        currentOpen()
                    }
                    break
                }
            } finally { holding = false; progress = 0f }
        }
    }
}
