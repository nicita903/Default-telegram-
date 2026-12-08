package com.vector.messenger.feature

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.*
import com.vector.messenger.design.*
import com.vector.messenger.navigation.gesture.excludeModuleGestures
import kotlin.math.roundToInt

/** One stationary gesture owner, measured semantic slots, isolated text and transient ordering. */
@Composable internal fun ComposerAppearancePreview(viewModel: PreferencesViewModel) {
    val appearance = LocalAppearance.current
    val stored = appearance.composer
    var order by remember(stored.style, stored.order) { mutableStateOf(stored.order) }
    var dragged by remember { mutableStateOf<ComposerPart?>(null) }
    var dragCenter by remember { mutableFloatStateOf(0f) }
    var geometry by remember { mutableStateOf<Map<ComposerPart, Rect>>(emptyMap()) }
    var draft by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var editing by remember { mutableStateOf(false) }
    var focusRequest by remember { mutableIntStateOf(0) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val density = LocalDensity.current
    val ime = WindowInsets.ime.getBottom(density) > WindowInsets.navigationBars.getBottom(density)
    var previousIme by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val currentOrder by rememberUpdatedState(order)
    val currentGeometry by rememberUpdatedState(geometry)
    val currentStored by rememberUpdatedState(stored)
    val currentHaptics by rememberUpdatedState(appearance.haptics)
    val currentDragged by rememberUpdatedState(dragged)
    fun type() { editing = true; focusRequest++ }
    fun suspendTyping() { focusRequest = 0; editing = false; focusManager.clearFocus(force = true); keyboard?.hide() }
    LaunchedEffect(focusRequest) {
        if (focusRequest > 0) { withFrameNanos { }; if (currentDragged == null) { focus.requestFocus(); keyboard?.show() } }
    }
    LaunchedEffect(ime) {
        if (previousIme && !ime) { editing = false; focusManager.clearFocus(force = true) }
        previousIme = ime
    }
    @Composable fun Modifier.part(part: ComposerPart): Modifier {
        val rect = geometry[part]; val active = dragged == part; val nominal = rect?.left ?: 0f
        val x by animateFloatAsState(if (active) dragCenter - (rect?.width ?: 0f) / 2 else nominal,
            if (active || appearance.reducedMotion) snap() else tween(180), label = "Preview slot ${part.name}")
        return this.zIndex(if (active) 1f else 0f).graphicsLayer {
            translationX = x - nominal; scaleX = if (active) 1.02f else 1f; scaleY = scaleX
        }.semantics {
            if (part != ComposerPart.Text || stored.style == ComposerStyle.Adaptive) {
                contentDescription = "${part.name} · hold and drag to rearrange"
                customActions = listOf(-1 to "Move left", 1 to "Move right").map { (delta, label) -> CustomAccessibilityAction(label) {
                    val next = currentStored.order.toMutableList(); val i = next.indexOf(part); val j = i + delta
                    if (i >= 0 && j in next.indices) {
                        next.removeAt(i); next.add(j, part)
                        viewModel.appearance { it.copy(composer = it.composer.withOrder(next)) }; viewModel.personalization.flush()
                    }; true
                } }
            }
        }
    }
    Column(Modifier.fillMaxWidth().excludeModuleGestures().padding(vertical = 8.dp)) {
        CompositionLocalProvider(LocalAppearance provides appearance.copy(composer = stored.withOrder(order))) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val message = stored.style == ComposerStyle.Message
                val editorVisible = !message || draft.text.isNotEmpty() || ime || editing
                val style = composerTextStyle(); val measurer = rememberTextMeasurer(cacheSize = 4)
                val compact = measurer.measure(AnnotatedString(draft.text), style, constraints = Constraints(maxWidth = with(density) { (maxWidth - 148.dp).roundToPx().coerceAtLeast(1) }), maxLines = 3)
                val expanded = measurer.measure(AnnotatedString(draft.text), style, constraints = Constraints(maxWidth = with(density) {
                    (if (message) minOf(maxWidth - 16.dp, MessageBubbleMetrics.maxWidth) - MessageBubbleMetrics.horizontalPadding * 2 else maxWidth - 24.dp).roundToPx().coerceAtLeast(1)
                }), maxLines = 6)
                val p = if (message || compact.lineCount >= 3 || maxWidth < 260.dp) 1f else 0f
                val hidden by animateFloatAsState(if (ime) 1f else 0f, tween(VectorMotionSpec.duration(200, appearance)), label = "Sample keyboard")
                val shape = stored.radius?.let { androidx.compose.foundation.shape.RoundedCornerShape(it.dp) } ?: DefaultDesign.messageShape(MessageGroupPosition.SINGLE, true)
                ComposerFrame(maxOf(with(density) { 52.dp.roundToPx() }, compact.getLineBottom(minOf(compact.lineCount, 2) - 1).roundToInt() + with(density) { 24.dp.roundToPx() }),
                    expanded.size.height, { p }, Modifier.fillMaxWidth().pointerInput(Unit) {
                        // This handler survives reorders, text edits, IME changes and child movement.
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            val part = currentGeometry.entries.firstOrNull { (part, rect) -> part in currentOrder && rect.width > 0 && rect.contains(down.position) }?.key
                            val text = currentGeometry[ComposerPart.Text]?.contains(down.position) == true
                            // Own preview-text down; a short tap explicitly focuses after release.
                            // Android selection cannot win the same stationary hold used to reorder.
                            if (text) down.consume()
                            var last = down.position; var released = false
                            val held = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                                var waiting = true
                                while (waiting) {
                                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                                    if (change == null) waiting = false else {
                                        last = change.position; released = !change.pressed
                                        waiting = change.pressed && (last - down.position).getDistance() <= viewConfiguration.touchSlop
                                    }
                                }; false
                            }
                            if (held != null) { if (text && released && (last - down.position).getDistance() <= viewConfiguration.touchSlop) type() }
                            else if (part != null) {
                                suspendTyping(); dragged = part
                                val rect = currentGeometry[part] ?: Rect.Zero
                                val fingerOffset = down.position.x - rect.center.x
                                dragCenter = down.position.x - fingerOffset
                                var done = false
                                try {
                                    while (true) {
                                        val changes = awaitPointerEvent(PointerEventPass.Initial).changes
                                        val change = changes.firstOrNull { it.id == down.id } ?: break
                                        changes.forEach { it.consume() }
                                        val delta = change.position.x - last.x; last = change.position
                                        val activeRect = currentGeometry[part] ?: rect
                                        dragCenter = (last.x - fingerOffset).coerceIn(activeRect.width / 2, (size.width - activeRect.width / 2).coerceAtLeast(activeRect.width / 2))
                                        val next = reorderComposerPart(currentOrder, part, dragCenter, delta,
                                            currentGeometry.filterValues { it.width >= 44.dp.toPx() }.mapValues { it.value.center.x }, currentGeometry.mapValues { it.value.width })
                                        if (next != currentOrder) {
                                            order = next
                                            if (currentHaptics) haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                                        }
                                        if (!change.pressed) {
                                            viewModel.appearance { it.copy(composer = it.composer.withOrder(next)) }
                                            viewModel.personalization.flush(); done = true; break
                                        }
                                    }
                                } finally { if (!done) order = currentStored.order; dragged = null }
                            }
                        }
                    }, draftWidth = if (draft.text.isEmpty()) with(density) { 48.dp.roundToPx() } else expanded.size.width + with(density) { (MessageBubbleMetrics.horizontalPadding * 2).roundToPx() },
                    messageEditorVisible = editorVisible, keyboardHidden = hidden, onGeometry = { geometry = it }) {
                    BasicTextField(draft, { draft = reconcileEmojiEdit(draft, it) }, Modifier.part(ComposerPart.Text)
                        .focusProperties { canFocus = editorVisible && dragged == null }.focusRequester(focus)
                        .then(if (message) Modifier.clip(shape).background(if (draft.text.isEmpty()) Color.Transparent else composerInputBackground().copy(alpha = stored.opacity?.div(100f) ?: (appearance.bubbleOpacity?.div(100f) ?: 1f)))
                            .padding(horizontal = if (draft.text.isEmpty()) 0.dp else MessageBubbleMetrics.horizontalPadding) else Modifier),
                        readOnly = dragged != null, textStyle = style, cursorBrush = SolidColor(DefaultDesign.colors.accent), maxLines = 6,
                        decorationBox = { editor -> Box(Modifier.padding(vertical = if (message) MessageBubbleMetrics.verticalPadding else 12.dp)) {
                            if (draft.text.isEmpty() && !message) Text("Write a message…", color = DefaultDesign.colors.secondary, style = style, maxLines = 1)
                            editor()
                        } })
                    Box(Modifier.part(ComposerPart.Attachment)) { ComposerControl(VectorIcons.Plus, "Preview attachment", {}, true, customColor = stored.buttons, inset = { 3.dp * (1 - p) }) }
                    Box(Modifier.part(ComposerPart.Emoji)) { ComposerControl(VectorIcons.Emoji, "Preview emoji", { draft = insertEmoji(draft, "🙂") }, true, customColor = stored.buttons, inset = { 3.dp * (1 - p) }) }
                    Box(Modifier.part(ComposerPart.Action)) { ComposerControl(if (draft.text.isBlank()) VectorIcons.Microphone else VectorIcons.Send,
                        "Preview action · never sends or records", { draft = TextFieldValue() }, true, emphasized = draft.text.isNotBlank(), customColor = if (draft.text.isBlank()) stored.primary else stored.send) }
                    Box(Modifier.part(ComposerPart.Keyboard).graphicsLayer { alpha = 1f - hidden; scaleX = 1f - .08f * hidden; scaleY = scaleX }
                        .then(if (!message || ime) Modifier.clearAndSetSemantics {} else Modifier)) {
                        ComposerControl(VectorIcons.Keyboard, "Preview keyboard", ::type, message && !ime && dragged == null, customColor = stored.buttons, inset = { 0.dp })
                    }
                }
            }
        }
        Text("Hold and drag to rearrange · tap text or Keyboard to type", color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 8.dp))
    }
}
