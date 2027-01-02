package com.vector.messenger.feature

import androidx.compose.foundation.background
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.unit.*
import androidx.compose.foundation.shape.RoundedCornerShape
import com.vector.messenger.design.*
import kotlin.math.roundToInt
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size

// Use the same rounded slot sizes for line wrapping and actual placement.
internal fun Density.composerSideSlot(buttonSize: Int) = (if (buttonSize == 2) 52.dp else 48.dp).roundToPx()

internal fun Density.composerEditorWidth(width: Int, buttonSize: Int) =
    (width - 2 * 4.dp.roundToPx() - 2 * composerSideSlot(buttonSize) - 48.dp.roundToPx()).coerceAtLeast(1)

/** Shared measure/placement path for real input and the isolated appearance editor. */
@Composable internal fun ComposerFrame(compactHeight: Int, expandedTextHeight: Int, progress: () -> Float,
    modifier: Modifier = Modifier, draftWidth: Int? = null, messageEditorVisible: Boolean = true,
    handPull: Float? = null, keyboardFold: Float = 0f, onGeometry: ((Map<ComposerPart, Rect>) -> Unit)? = null,
    frameFill: Color? = null, frameRadius: Dp? = null, mirrored: Boolean = false,
    swipe: KeyboardSwipe? = null, attachmentProgress: Float = 0f, fifth: (@Composable () -> Unit)? = null,
    roll: (@Composable (ComposerPart, ComposerPart, () -> Float) -> Unit)? = null,
    content: @Composable () -> Unit) {
    val a = LocalAppearance.current
    val c = remember(a.composer) { a.composer.normalized() }
    val strength = VectorMotionSpec.strength(a)
    val released = swipe?.released
    LaunchedEffect(swipe, released) {
        if (swipe != null && released != null) {
            kotlinx.coroutines.delay(VectorMotionSpec.duration(64, a).toLong())
            if (swipe.released == released) swipe.released = null
        }
    }
    val activeKey = swipe?.pulling ?: released
    // One animation per physical action, independent of saved order or hidden slots.
    val liftSpec = if (activeKey == null) VectorMotionSpec.settle(a)
        else androidx.compose.animation.core.tween<Float>(VectorMotionSpec.duration(58, a))
    val lift = when {
        activeKey == null || strength <= 0f -> 0f
        released != null -> 1f
        else -> composerLift(swipe?.amount ?: 0f)
    }
    val other = if (activeKey == null || strength <= 0f) 0f else -.18f
    val addLift = animateFloatAsState(if (activeKey == ComposerPart.Attachment) lift else other, liftSpec, label = "Add lift")
    val keyLift = animateFloatAsState(if (activeKey == ComposerPart.Keyboard) lift else other, liftSpec, label = "Keyboard lift")
    val emojiLift = animateFloatAsState(if (activeKey == ComposerPart.Emoji) lift else other, liftSpec, label = "Emoji lift")
    val actionLift = animateFloatAsState(if (activeKey == ComposerPart.Action) lift else other, liftSpec, label = "Action lift")
    val endpoint = if (mirrored) 1f else 0f
    val hand = animateFloatAsState(
        if (strength > 0f) handPull ?: endpoint else endpoint,
        if (handPull != null && strength > 0f) VectorMotionSpec.feedback(a)
        else androidx.compose.animation.core.tween(VectorMotionSpec.duration(370, a),
            easing = androidx.compose.animation.core.LinearEasing),
        label = "Composer hand switch")
    val surface = c.background?.let { Color(it) } ?: DefaultDesign.colors.panel
    val fill = frameFill ?: surface.copy(alpha = c.opacity?.div(100f) ?: if (!DefaultDesign.colors.isWhite && a.canvasBackground == AppBackground.Amoled) 1f else .88f)
    val draftReveal = animateFloatAsState(if (messageEditorVisible) 1f else 0f,
        ChatMotion.geometry(a), label = "Draft appearance")
    val textHeight = animateFloatAsState(expandedTextHeight.toFloat(), ChatMotion.geometry(a), label = "Draft line height")
    val compactSize = animateFloatAsState(compactHeight.toFloat(), ChatMotion.geometry(a), label = "Compact input height")
    val inMotion by remember(hand) { derivedStateOf { hand.value > 0f && hand.value < 1f } }
    val rolling = fifth == null && inMotion && roll != null && strength > 0f
    val rollOrder = if (c.style == ComposerStyle.Message) {
        if (keyboardFold >= 1f) c.messageOrder.filterNot { it == ComposerPart.Keyboard } else c.messageOrder
    } else c.order.filterNot { it == ComposerPart.Text }
    Layout(content = {
        content()
        fifth?.invoke()
        if (rolling && roll != null) {
            val first = rollOrder.indexOf(ComposerPart.Action) < rollOrder.size / 2
            rollOrder.forEachIndexed { index, part ->
                roll(part, rollOrder[rollOrder.lastIndex - index]) {
                    rollPhase(hand.value, index, rollOrder.size, first)
                }
            }
        }
    }, modifier = modifier.then(if (c.style == ComposerStyle.Message || fifth != null) Modifier.clipToBounds() else
        Modifier.drawWithCache { onDrawBehind {
            val expanded=if(size.width<260.dp.toPx())1f else progress()
            val inputHeight=(size.height-48.dp.toPx()*expanded).coerceAtLeast(0f)
            drawRoundRect(fill,cornerRadius=CornerRadius((frameRadius ?: (c.radius ?: 24).dp).toPx()),size=Size(size.width,inputHeight))
        } })) { children, constraints ->
        val p = if (c.style == ComposerStyle.Message || constraints.maxWidth < 260.dp.roundToPx()) 1f else progress()
        fun blend(from: Int, to: Int) = (from + (to - from) * p).roundToInt()
        val width = constraints.maxWidth
        val action = 48.dp.roundToPx()
        // Keep real gesture targets at their committed endpoints. Decorative reels
        // have no input handlers and never share the centre of the row.
        fun Placeable.PlacementScope.moveButton(button: Placeable, x: Int, y: Int, part: ComposerPart? = null): Int {
            val at = if (mirrored) width - button.width - x else x
            button.placeRelativeWithLayer(at, y) {
                val lift = when (part) {
                    ComposerPart.Attachment -> addLift.value
                    ComposerPart.Keyboard -> keyLift.value
                    ComposerPart.Emoji -> emojiLift.value
                    ComposerPart.Action -> actionLift.value
                    else -> 0f
                } * strength.coerceIn(0f, 1f)
                val visibility = if (c.style == ComposerStyle.Message && part == ComposerPart.Keyboard) 1f - keyboardFold * (1f - attachmentProgress)
                    else if (part == null) attachmentProgress else 1f
                val reveal = composerLift(visibility)
                alpha = if (rolling) 0f else reveal
                translationY = -4.dp.toPx() * lift
                scaleX = (1f + .024f * lift) * (.88f + .12f * reveal)
                scaleY = (1f + .075f * lift) * (.78f + .22f * reveal)
            }
            return at
        }
        fun reels(slots: Map<ComposerPart, ComposerSlot>): List<Placeable> {
            if (!rolling) return emptyList()
            return rollOrder.mapIndexed { index, part ->
                children[5 + index].measure(Constraints.fixed(slots.getValue(part).width, action))
            }
        }
        val edge = 4.dp.roundToPx(); val gap = 6.dp.roundToPx()
        if (c.style == ComposerStyle.Message || fifth != null) {
            val inset = 0 // The Message composer parent uses the same 6dp margin as messages.
            val maxBubble = minOf(width - inset * 2, MessageBubbleMetrics.maxWidth.roundToPx()).coerceAtLeast(1)
            val bubbleWidth = (draftWidth ?: maxBubble).coerceIn(1, maxBubble)
            val reveal = draftReveal.value * (1f - attachmentProgress)
            val room = (constraints.maxHeight - action).coerceAtLeast(0)
            val spacing = (8.dp.toPx() * reveal).roundToInt().coerceAtMost(room)
            val editorHeight = ((textHeight.value + (MessageBubbleMetrics.verticalPadding * 2).roundToPx()) * reveal)
                .roundToInt().coerceIn(0, room - spacing)
            val height = constraints.constrainHeight(editorHeight + spacing + action)
            // Keep a measured focus target for the IME without reserving draft space.
            val editor = children[0].measure(Constraints.fixed(bubbleWidth, editorHeight.coerceAtLeast(1)))
            val parts = listOf(ComposerPart.Attachment, ComposerPart.Emoji, ComposerPart.Action, ComposerPart.Keyboard)
            val extras = if (fifth == null) null else attachmentSlots(width, action, gap, c.messageOrder, keyboardFold, attachmentProgress)
            val slots = extras?.first ?: composerSlots(width, action, gap, c.messageOrder, keyboardFold)
            val extra = extras?.second
            val contact = extra?.let { children[5].measure(Constraints.fixed(it.width, action)) }
            val buttons = parts.mapIndexed { i, part ->
                children[i + 1].measure(Constraints.fixed(slots.getValue(part).width, action))
            }
            val wave = reels(slots)
            val editorY = if (c.draftBelow) action + spacing else 0
            val rowY = if (c.draftBelow) 0 else editorHeight + spacing
            val editorX = width - inset - bubbleWidth
            return@Layout layout(width, height) {
                val locations = parts.mapIndexed { i, part ->
                    moveButton(buttons[i], slots.getValue(part).x, rowY, part)
                }
                if (contact != null && extra != null && extra.width > 0) moveButton(contact, extra.x, rowY)
                wave.forEachIndexed { i, item -> item.placeRelative(slots.getValue(rollOrder[i]).x, rowY, 1f) }
                onGeometry?.invoke(buildMap {
                    put(ComposerPart.Text, Rect(editorX.toFloat(), editorY.toFloat(), (editorX + bubbleWidth).toFloat(), (editorY + editorHeight).toFloat()))
                    parts.forEachIndexed { i, part -> val left = locations[i]; put(part, Rect(left.toFloat(), rowY.toFloat(), (left + slots.getValue(part).width).toFloat(), (rowY + action).toFloat())) }
                })
                editor.placeRelativeWithLayer(editorX, editorY) {
                    alpha = reveal
                    translationY = 4.dp.toPx() * (1f - reveal)
                }

            }
        }
        val compactButton = composerSideSlot(c.buttonSize)
        val pill = ((width - edge * 2 - gap * 2) / 3).coerceAtLeast(1)
        val expandedHeight = maxOf(52.dp.roundToPx(), textHeight.value.roundToInt() + 24.dp.roundToPx()) + action
        val height = constraints.constrainHeight(blend(compactSize.value.roundToInt(), expandedHeight))
        val editorHeight = (height - (action * p).roundToInt()).coerceAtLeast(1)
        val order = c.order
        val compactTextWidth = composerEditorWidth(width, c.buttonSize)
        val compactPositions = mutableMapOf<ComposerPart, Int>()
        var cursor = edge
        order.forEach { part ->
            compactPositions[part] = cursor
            cursor += when (part) {
                ComposerPart.Text -> compactTextWidth
                ComposerPart.Action -> action
                else -> compactButton
            }
        }
        val actionOrder = order.filter { it != ComposerPart.Text }
        val expandedPositions = mutableMapOf<ComposerPart, Int>()
        cursor = edge
        actionOrder.forEach { part -> expandedPositions[part] = cursor; cursor += pill + gap }
        val left = blend(compactPositions.getValue(ComposerPart.Text), 12.dp.roundToPx())
        val textWidth = blend(compactTextWidth, width - 24.dp.roundToPx())
        val editor = children[0].measure(Constraints.fixed(textWidth.coerceAtLeast(1), editorHeight))
        val parts = listOf(ComposerPart.Attachment, ComposerPart.Emoji, ComposerPart.Action)
        val buttons = parts.mapIndexed { index, part ->
            val buttonWidth = blend(if (part == ComposerPart.Action) action else compactButton, pill)
            children[index + 1].measure(Constraints.fixed(buttonWidth, action))
        }
        val waveSlots = if (rolling) parts.associateWith { part ->
            ComposerSlot(blend(compactPositions.getValue(part), expandedPositions.getValue(part)), buttons[parts.indexOf(part)].width)
        } else emptyMap()
        val wave = reels(waveSlots)
        val keyboard = children[4].measure(Constraints.fixed(0, 0))
        val y = blend((height - action) / 2, height - action - 2.dp.roundToPx())
        layout(width, height) {
            val editorLeft = handPosition(left, editor.width, width, hand.value)
            val geometry = if (onGeometry != null) mutableMapOf(ComposerPart.Text to Rect(editorLeft.toFloat(), 0f, (editorLeft + editor.width).toFloat(), editorHeight.toFloat())) else null
            editor.placeRelativeWithLayer(editorLeft, 0) {
                // Hide inline text while the empty slot changes sides. Keep the IME focus node.
                alpha = if (rolling && p < 1f) {
                    val distance = kotlin.math.abs(2f * hand.value - 1f)
                    p + (1f - p) * ((distance - .64f) / .36f).coerceIn(0f, 1f)
                } else 1f
            }
            parts.forEachIndexed { index, part ->
                val base = blend(compactPositions.getValue(part), expandedPositions.getValue(part))
                val x = moveButton(buttons[index], base, y, part)
                geometry?.set(part, Rect(x.toFloat(), y.toFloat(), (x + buttons[index].width).toFloat(), (y + action).toFloat()))
            }
            wave.forEachIndexed { i, item ->
                val slot = waveSlots.getValue(rollOrder[i])
                val opposite = waveSlots.getValue(rollOrder[rollOrder.lastIndex - i])
                val destination = width - opposite.x - opposite.width
                val x = (slot.x + (destination - slot.x) * hand.value).roundToInt()
                item.placeRelative(x, y, 1f)
            }
            keyboard.place(0, 0)
            if (geometry != null) onGeometry?.invoke(geometry)
        }
    }
}

@Composable internal fun composerInputBackground(): Color = LocalAppearance.current.composer.background?.let { Color(it) }
    ?: if (LocalAppearance.current.composer.style == ComposerStyle.Message) messageBackground(true) else DefaultDesign.colors.panel
@Composable internal fun composerInputText(): Color = accentForSurface(LocalAppearance.current.composer.text?.let { Color(it) }
    ?: if (LocalAppearance.current.composer.style == ComposerStyle.Message) messageForeground(true) else DefaultDesign.colors.text, composerInputBackground().copy(alpha = 1f))
@Composable internal fun composerTextStyle() = if (LocalAppearance.current.composer.style == ComposerStyle.Message) messageTypography().copy(color = composerInputText())
    else androidx.compose.material3.MaterialTheme.typography.bodyLarge.copy(color = composerInputText())
