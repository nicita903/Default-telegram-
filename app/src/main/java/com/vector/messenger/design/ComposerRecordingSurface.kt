package com.vector.messenger.design

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.draw.clip
import com.vector.messenger.feature.composerControlShape
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.vector.messenger.feature.LocalAppearance

// Both the voice recorder and standard controls use the same translucent finish.
internal val ComposerInset = 3.dp
internal val LocalPanelProgress = compositionLocalOf { 0f }

@Composable internal fun composerVisualInset(): Dp = ComposerInset + 2.dp * LocalPanelProgress.current

// Use the same vertical rhythm for every control.
@Composable internal fun composerActionInset(): Dp = composerVisualInset()

@Composable internal fun composerPlaneTint() =
    if (DefaultDesign.colors.isWhite) Color(0xFF205CAB) else Color(0xFFBAD3FF)

@Composable internal fun composerActionIconSize() = composerRecordingIconSize() + 1.dp

@Composable internal fun composerButtonBrush(tint: Color? = null): Brush {
    val colors = DefaultDesign.colors
    val base = (tint ?: colors.panel).copy(alpha = if (colors.isWhite) .62f else .46f)
    return matteComposerBrush(base)
}

@Composable
internal fun matteComposerBrush(base: Color = Color.Transparent): Brush {
    val colors = DefaultDesign.colors
    val ink = colors.text
    val light = colors.isWhite
    return remember(ink, light, base) {
        Brush.verticalGradient(listOf(
            ink.copy(alpha = if (light) .055f else .125f).compositeOver(base),
            ink.copy(alpha = if (light) .085f else .075f).compositeOver(base)
        ))
    }
}

/** The composer owns the radius, matte stops, highlight and touch motion. */
@Composable
internal fun Modifier.defaultButtonSurface(
    pressed: Boolean, tint: Color? = null, focused: Boolean = false, enabled: Boolean = true,
): Modifier {
    val colors = DefaultDesign.colors
    val settings = LocalAppearance.current
    val shape = composerControlShape()
    val scale = animateFloatAsState(
        if (pressed && enabled) VectorMotionSpec.pressScale(.945f, settings) else 1f,
        VectorMotionSpec.press(pressed, settings), label = "Default button compression")
    val highlight = animateFloatAsState(if (pressed && enabled) .065f else 0f,
        VectorMotionSpec.feedback(settings), label = "Default button highlight")
    val line = when {
        focused -> colors.accent
        tint != null -> tint.copy(alpha = .32f)
        else -> colors.text.copy(alpha = .095f)
    }
    return graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
        alpha = if (enabled) 1f else .48f
    }.clip(shape).background(composerButtonBrush(tint))
        .drawBehind { drawRect(colors.text.copy(alpha = highlight.value)) }
        .border(1.dp, line, shape)
}

/** Observes presses without consuming or replacing the recorder's hold/slide gestures. */
@Composable
internal fun Modifier.composerRecordingSurface(enabled: Boolean): Modifier {
    val colors = DefaultDesign.colors
    val settings = LocalAppearance.current
    var pressed by remember { mutableStateOf(false) }
    val scale = animateFloatAsState(if (pressed) VectorMotionSpec.pressScale(.945f, settings) else 1f,
        VectorMotionSpec.press(pressed, settings), label = "Recorder press")
    val matte = composerButtonBrush()
    val padding = composerActionInset()
    val custom = settings.composer.send?.let { Color(it) }
    val edge = if (enabled && custom == null) composerPlaneTint().copy(alpha = .32f) else colors.text.copy(alpha = .095f)
    val highlight = animateFloatAsState(if (pressed && custom == null) .065f else 0f,
        VectorMotionSpec.feedback(settings), label = "Recorder highlight")
    return this.graphicsLayer { scaleX = scale.value; scaleY = scale.value }
        .drawBehind {
            val inset = padding.roundToPx().toFloat()
            if (size.minDimension > inset * 2f) {
                val origin = androidx.compose.ui.geometry.Offset(inset, inset)
                val surface = androidx.compose.ui.geometry.Size(size.width - 2 * inset, size.height - 2 * inset)
                val radius = (settings.composer.radius?.dp?.toPx() ?: surface.minDimension / 2f)
                    .coerceAtMost(surface.minDimension / 2f)
                val corners = androidx.compose.ui.geometry.CornerRadius(radius)
                if (custom == null) drawRoundRect(matte, origin, surface, corners)
                else drawRoundRect(custom, origin, surface, corners)
                val half = .5.dp.toPx()
                drawRoundRect(edge,
                    androidx.compose.ui.geometry.Offset(inset + half, inset + half),
                    androidx.compose.ui.geometry.Size(surface.width - 2 * half, surface.height - 2 * half),
                    androidx.compose.ui.geometry.CornerRadius((radius - half).coerceAtLeast(0f)), style = Stroke(2 * half))
                if (highlight.value > 0f) drawRoundRect(colors.text.copy(alpha = highlight.value), origin, surface, corners)
            }
        }
        .pointerInput(enabled) {
            if (!enabled) return@pointerInput
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                pressed = true
                try {
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                    } while (event.changes.any { it.pressed })
                } finally { pressed = false }
            }
        }
}

@Composable internal fun composerSendTint() = LocalAppearance.current.composer.send?.let {
    accentForSurface(DefaultDesign.colors.onAccent, Color(it))
} ?: composerPlaneTint()

@Composable internal fun composerRecordingIconSize() = when (LocalAppearance.current.composer.buttonSize) { 0 -> 20.dp; 2 -> 25.dp; else -> 23.dp } - 2.dp * LocalPanelProgress.current

@Composable internal fun composerRecordingTint() = composerSendTint()
