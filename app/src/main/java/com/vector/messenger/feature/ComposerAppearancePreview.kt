package com.vector.messenger.feature

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.vector.messenger.design.*
import com.vector.messenger.navigation.gesture.excludeModuleGestures

private fun ComposerPart.target() = when (this) {
    ComposerPart.Attachment -> AppearanceTarget.Attachment
    ComposerPart.Emoji -> AppearanceTarget.Emoji
    ComposerPart.Action -> AppearanceTarget.Action
    ComposerPart.Keyboard -> AppearanceTarget.Keyboard
    ComposerPart.Text -> AppearanceTarget.Composer
}

/** Production composer geometry with a stationary pointer owner across slot movements. */
@Composable internal fun ComposerAppearancePreview(
    appearance: AppearanceSettings,
    selected: AppearanceTarget?,
    draft: String,
    showSend: Boolean,
    onOrderChange: (List<ComposerPart>) -> Unit,
    onSelect: (AppearanceTarget) -> Unit,
) {
    val stored = appearance.composer
    val haptic = LocalHapticFeedback.current
    val currentHaptics by rememberUpdatedState(appearance.haptics)
    val currentStored by rememberUpdatedState(stored)
    val currentSave by rememberUpdatedState(onOrderChange)
    var rearranged by remember(stored.style) { mutableStateOf<List<ComposerPart>?>(null) }
    val order = rearranged ?: stored.order
    val currentOrder by rememberUpdatedState(order)
    var dragged by remember(stored.style) { mutableStateOf<ComposerPart?>(null) }
    var center by remember { mutableFloatStateOf(0f) }
    val geometry = remember { mutableStateOf<Map<ComposerPart, Rect>>(emptyMap()) }
    fun saveOrder(next: List<ComposerPart>) {
        if (next == currentStored.order) return
        currentSave(next)
    }

    val radius by animateDpAsState((stored.radius ?: 24).dp, VectorMotionSpec.transition(appearance), label = "Composer preview corners")
    val opacity = stored.opacity?.div(100f) ?: if (stored.style == ComposerStyle.Message) 1f else .88f
    val surface = stored.background?.let { Color(it) } ?: DefaultDesign.colors.base
    val fill by animateColorAsState(if (stored.background == null) Color.Transparent else surface.copy(alpha = opacity),
        VectorMotionSpec.transition(appearance), label = "Composer preview fill")
    val ink by animateColorAsState(accentForSurface(stored.text?.let { Color(it) } ?: DefaultDesign.colors.text, surface),
        VectorMotionSpec.transition(appearance), label = "Composer preview text")
    val shape = if (stored.radius != null) RoundedCornerShape(radius) else DefaultDesign.controlShape
    val highlight by animateColorAsState(if (selected == AppearanceTarget.Composer) DefaultDesign.colors.accent else Color.Transparent,
        VectorMotionSpec.feedback(appearance), label = "Composer input selection")
    @Composable fun Modifier.slot(part: ComposerPart): Modifier {
        val nominal = geometry.value[part]?.left ?: 0f
        val width = geometry.value[part]?.width ?: 0f
        val active = dragged == part
        val slotPosition = animateFloatAsState(nominal, VectorMotionSpec.transition(appearance), label = "Composer preview slot")
        return this.zIndex(if (active) 1f else 0f).graphicsLayer {
            translationX = (if (active) center - width / 2 else slotPosition.value) - nominal
            scaleX = if (active) VectorMotionSpec.pressScale(.97f, appearance) else 1f
            scaleY = scaleX
        }.semantics {
            if (active) stateDescription = "Rearranging"
            if (part in order) {
                customActions = listOf(-1 to "Move left", 1 to "Move right").mapNotNull { (delta, label) ->
                    val index = order.indexOf(part)
                    val destination = index + delta
                    if (destination !in order.indices) null else CustomAccessibilityAction(label) {
                        saveOrder(order.toMutableList().apply { removeAt(index); add(destination, part) })
                        true
                    }
                }
            }
        }
    }

    val lineHeight = with(LocalDensity.current) { composerTextStyle().lineHeight.toPx().toInt().coerceAtLeast(24) }
    val message = stored.style == ComposerStyle.Message
    Column(Modifier.fillMaxWidth().excludeModuleGestures().testTag("appearance_composer_preview")) {
        CompositionLocalProvider(LocalAppearance provides appearance.copy(composer = stored.withOrder(order))) {
            ComposerFrame(with(LocalDensity.current) { 52.dp.roundToPx() }, lineHeight, { if (message) 1f else 0f },
                modifier = Modifier.fillMaxWidth().pointerInput(stored.style) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        val part = geometry.value.entries.firstOrNull { (part, rect) ->
                            part in currentOrder && rect.width > 0 && rect.contains(down.position)
                        }?.key ?: return@awaitEachGesture
                        val cancelled = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Final)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed || event.changes.count { it.pressed } > 1 ||
                                    (change.position - down.position).getDistance() > viewConfiguration.touchSlop ||
                                    (change.isConsumed && change.position != change.previousPosition)) break
                            }
                            true
                        }
                        if (cancelled != null) return@awaitEachGesture
                        val slot = geometry.value[part] ?: return@awaitEachGesture
                        val fingerOffset = down.position.x - slot.center.x
                        var last = down.position.x
                        var next = currentOrder
                        dragged = part
                        center = slot.center.x
                        if (currentHaptics) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        try {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (event.changes.any { it.id != down.id && it.pressed }) break
                                change.consume()
                                val delta = change.position.x - last
                                last = change.position.x
                                val rects = geometry.value
                                val width = rects[part]?.width ?: slot.width
                                center = (last - fingerOffset).coerceIn(width / 2, (size.width - width / 2).coerceAtLeast(width / 2))
                                val candidate = reorderComposerPart(next, part, center, delta,
                                    rects.mapValues { it.value.center.x }, rects.mapValues { it.value.width })
                                if (candidate != next) {
                                    next = candidate
                                    rearranged = next
                                    if (currentHaptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                if (!change.pressed) { saveOrder(next); break }
                            }
                        } finally {
                            rearranged = null
                            dragged = null
                        }
                    }
                },
                draftWidth = if (message) with(LocalDensity.current) { 194.dp.roundToPx() } else null,
                messageEditorVisible = true, onGeometry = { geometry.value = it },
                frameFill = fill, frameRadius = radius) {
                val inputShape = if (message && stored.radius == null) DefaultDesign.messageShape(MessageGroupPosition.SINGLE, true)
                    else RoundedCornerShape(radius)
                Box(Modifier.slot(ComposerPart.Text).clip(inputShape)
                    .then(if (message) Modifier.background(fill) else Modifier)
                    .border(1.dp, highlight, inputShape)
                    .clickable(onClickLabel = "Customize composer background") { onSelect(AppearanceTarget.Composer) }
                    .semantics { contentDescription = "Customize composer background" }
                    .padding(horizontal = 10.dp), contentAlignment = Alignment.CenterStart) {
                    val text = draft.ifBlank { "Write a message…" }
                    val placeholder = stored.placeholder?.let { Color(it) } ?: DefaultDesign.colors.secondary
                    Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = composerTextStyle(), color = accentForSurface(if (draft.isBlank()) placeholder else ink, surface))
                }
                val buttonSpecs = listOf(
                    Triple(ComposerPart.Attachment, VectorIcons.Plus, stored.attachmentColor ?: stored.buttons),
                    Triple(ComposerPart.Emoji, VectorIcons.Emoji, stored.emojiColor ?: stored.buttons),
                    Triple(ComposerPart.Action, if (showSend) VectorIcons.Send else VectorIcons.Microphone,
                        if (showSend) stored.send else stored.primary),
                    Triple(ComposerPart.Keyboard, VectorIcons.Keyboard, stored.keyboardColor ?: stored.buttons),
                )
                buttonSpecs.forEach { (part, icon, color) ->
                    val visible = part != ComposerPart.Keyboard || message
                    val target = part.target()
                    val chosen = target == selected
                    Box(Modifier.slot(part).then(if (visible) Modifier.testTag("appearance_composer_${part.name}") else Modifier.clearAndSetSemantics {})) {
                        ComposerControl(icon, "Customize ${target.label.lowercase()}", { onSelect(target) },
                            enabled = visible, emphasized = part == ComposerPart.Action && showSend,
                            customColor = color, shape = shape, composerButton = true,
                            inset = { if (message && part != ComposerPart.Action) 0.dp else 3.dp })
                        if (chosen) Box(Modifier.matchParentSize().padding(horizontal = 2.dp, vertical = 2.dp)
                            .border(1.dp, DefaultDesign.colors.accent, shape))
                    }
                }
            }
        }
        Text("Hold and drag to rearrange", color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(vertical = 4.dp))
    }
}
