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
    handPull: Float? = null, onGeometry: ((Map<ComposerPart, Rect>) -> Unit)? = null,
    frameFill: Color? = null, frameRadius: Dp? = null, mirrored: Boolean = false, content: @Composable () -> Unit) {
    val a = LocalAppearance.current
    val c = a.composer
    val strength = VectorMotionSpec.strength(a)
    val endpoint = if (mirrored) 1f else 0f
    val hand = animateFloatAsState(
        if (strength > 0f) handPull ?: endpoint else endpoint,
        if (handPull != null && strength > 0f) VectorMotionSpec.feedback(a)
        else androidx.compose.animation.core.tween(VectorMotionSpec.duration(370, a),
            easing = androidx.compose.animation.core.CubicBezierEasing(.22f, .74f, .18f, 1f)),
        label = "Composer hand switch")
    val surface = c.background?.let { Color(it) } ?: DefaultDesign.colors.panel
    val fill = frameFill ?: surface.copy(alpha = c.opacity?.div(100f) ?: if (!DefaultDesign.colors.isWhite && a.canvasBackground == AppBackground.Amoled) 1f else .88f)
    val draftReveal = animateFloatAsState(if (messageEditorVisible) 1f else 0f,
        ChatMotion.geometry(a), label = "Draft appearance")
    val textHeight = animateFloatAsState(expandedTextHeight.toFloat(), ChatMotion.geometry(a), label = "Draft line height")
    val compactSize = animateFloatAsState(compactHeight.toFloat(), ChatMotion.geometry(a), label = "Compact input height")
    Layout(content = content, modifier = modifier.then(if (c.style == ComposerStyle.Message) Modifier.clipToBounds() else
        Modifier.drawWithCache { onDrawBehind {
            val expanded=if(size.width<260.dp.toPx())1f else progress()
            val inputHeight=(size.height-48.dp.toPx()*expanded).coerceAtLeast(0f)
            drawRoundRect(fill,cornerRadius=CornerRadius((frameRadius ?: (c.radius ?: 24).dp).toPx()),size=Size(size.width,inputHeight))
        } })) { children, constraints ->
        val p = if (c.style == ComposerStyle.Message || constraints.maxWidth < 260.dp.roundToPx()) 1f else progress()
        fun blend(from: Int, to: Int) = (from + (to - from) * p).roundToInt()
        val width = constraints.maxWidth
        val action = 48.dp.roundToPx()
        // The primary action travels above the other controls. The editor stays readable.
        fun Placeable.PlacementScope.moveButton(button: Placeable, x: Int, y: Int, part: ComposerPart): Int {
            val t = hand.value.coerceIn(0f, 1f)
            val primary = part == ComposerPart.Action
            val lead = when (part) {
                ComposerPart.Action -> .14f
                ComposerPart.Emoji -> -.08f
                ComposerPart.Keyboard -> -.16f
                else -> .045f
            }
            val at = handPosition(x, button.width, width, t, lead)
            val arc = (4f * t * (1f - t)).coerceIn(0f, 1f)
            button.placeRelativeWithLayer(at, y, zIndex = if (primary) 2f else 1f) {
                val travel = arc * strength.coerceAtMost(1f)
                scaleX = 1f - (if (primary) .12f else .25f) * travel
                scaleY = scaleX
                translationY = (if (primary) -6.dp else 4.dp).toPx() * travel
                alpha = if (primary) 1f else 1f - .84f * travel * travel
            }
            return at
        }
        val edge = 4.dp.roundToPx(); val gap = 6.dp.roundToPx()
        if (c.style == ComposerStyle.Message) {
            val inset = 0 // The Message composer parent uses the same 6dp margin as messages.
            val maxBubble = minOf(width - inset * 2, MessageBubbleMetrics.maxWidth.roundToPx()).coerceAtLeast(1)
            val bubbleWidth = (draftWidth ?: maxBubble).coerceIn(1, maxBubble)
            val reveal = draftReveal.value
            val room = (constraints.maxHeight - action).coerceAtLeast(0)
            val spacing = (8.dp.toPx() * reveal).roundToInt().coerceAtMost(room)
            val editorHeight = ((textHeight.value + (MessageBubbleMetrics.verticalPadding * 2).roundToPx()) * reveal)
                .roundToInt().coerceIn(0, room - spacing)
            val height = constraints.constrainHeight(editorHeight + spacing + action)
            // Keep a measured focus target for the IME without reserving draft space.
            val editor = children[0].measure(Constraints.fixed(bubbleWidth, editorHeight.coerceAtLeast(1)))
            val parts = listOf(ComposerPart.Attachment, ComposerPart.Emoji, ComposerPart.Action, ComposerPart.Keyboard)
            val flexible = (width - action - gap * 3).coerceAtLeast(0)
            val sizes = parts.associateWith { part -> when (part) {
                ComposerPart.Action -> action
                ComposerPart.Keyboard -> flexible - 2 * (flexible / 3)
                else -> flexible / 3
            } }
            val buttons = parts.mapIndexed { i, part -> children[i + 1].measure(Constraints.fixed(sizes.getValue(part), action)) }
            val positions = mutableMapOf<ComposerPart, Int>()
            var x = inset
            c.messageOrder.forEach { part ->
                positions[part] = x
                x += sizes.getValue(part) + gap
            }
            val editorY = if (c.draftBelow) action + spacing else 0
            val rowY = if (c.draftBelow) 0 else editorHeight + spacing
            val editorX = width - inset - bubbleWidth
            return@Layout layout(width, height) {
                val locations = parts.mapIndexed { i, part ->
                    moveButton(buttons[i], positions.getValue(part), rowY, part)
                }
                onGeometry?.invoke(buildMap {
                    put(ComposerPart.Text, Rect(editorX.toFloat(), editorY.toFloat(), (editorX + bubbleWidth).toFloat(), (editorY + editorHeight).toFloat()))
                    parts.forEachIndexed { i, part -> val left = locations[i]; put(part, Rect(left.toFloat(), rowY.toFloat(), (left + sizes.getValue(part)).toFloat(), (rowY + action).toFloat())) }
                })
                editor.placeRelativeWithLayer(editorX, editorY) {
                    alpha = reveal
                    translationY = 4.dp.toPx() * (1f - reveal)
                }

            }
        }
        val compactButton = composerSideSlot(c.buttonSize)
        val pill = ((width - edge * 2 - action - gap * 2) / 2).coerceAtLeast(1)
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
        actionOrder.forEach { part -> expandedPositions[part] = cursor; cursor += if (part == ComposerPart.Action) action + gap else pill + gap }
        val left = blend(compactPositions.getValue(ComposerPart.Text), 12.dp.roundToPx())
        val textWidth = blend(compactTextWidth, width - 24.dp.roundToPx())
        val editor = children[0].measure(Constraints.fixed(textWidth.coerceAtLeast(1), editorHeight))
        val parts = listOf(ComposerPart.Attachment, ComposerPart.Emoji, ComposerPart.Action)
        val buttons = parts.mapIndexed { index, part ->
            val buttonWidth = if (part == ComposerPart.Action) action else blend(compactButton, pill)
            children[index + 1].measure(Constraints.fixed(buttonWidth, action))
        }
        val keyboard = children[4].measure(Constraints.fixed(0, 0))
        val y = blend((height - action) / 2, height - action - 2.dp.roundToPx())
        layout(width, height) {
            val below = c.style == ComposerStyle.Message && c.draftBelow
            val editorLeft = handPosition(left, editor.width, width, hand.value)
            val geometry = if (onGeometry != null) mutableMapOf(ComposerPart.Text to Rect(editorLeft.toFloat(), 0f, (editorLeft + editor.width).toFloat(), editorHeight.toFloat())) else null
            editor.placeRelative(editorLeft, if (below) action else 0)
            parts.forEachIndexed { index, part ->
                val base = blend(compactPositions.getValue(part), expandedPositions.getValue(part))
                val x = moveButton(buttons[index], base, if (below) 0 else y, part)
                geometry?.set(part, Rect(x.toFloat(), y.toFloat(), (x + buttons[index].width).toFloat(), (y + action).toFloat()))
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
