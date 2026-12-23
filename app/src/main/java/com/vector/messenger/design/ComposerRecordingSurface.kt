package com.vector.messenger.design

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.vector.messenger.feature.LocalAppearance

// Both the voice recorder and standard controls use the same translucent finish.
internal val ComposerInset = 3.dp

@Composable
internal fun matteComposerBrush(): Brush {
    val colors = DefaultDesign.colors
    val ink = colors.text
    val light = colors.isWhite
    return remember(ink, light) {
        Brush.verticalGradient(listOf(
            ink.copy(alpha = if (light) .055f else .125f),
            ink.copy(alpha = if (light) .085f else .075f)
        ))
    }
}

/** Observes presses without consuming or replacing the recorder's hold/slide gestures. */
@Composable
internal fun Modifier.composerRecordingSurface(enabled: Boolean): Modifier {
    val colors = DefaultDesign.colors
    val settings = LocalAppearance.current
    var pressed by remember { mutableStateOf(false) }
    val scale = animateFloatAsState(if (pressed) VectorMotionSpec.pressScale(.945f, settings) else 1f,
        VectorMotionSpec.press(pressed, settings), label = "Recorder press")
    val matte = matteComposerBrush()
    val custom = settings.composer.primary?.let { Color(it) }
    val highlight = animateFloatAsState(if (pressed) .065f else 0f,
        VectorMotionSpec.feedback(settings), label = "Recorder highlight")
    return this.graphicsLayer { scaleX = scale.value; scaleY = scale.value }
        .drawBehind {
            val inset = ComposerInset.toPx()
            if (size.minDimension > inset * 2f) {
                val origin = androidx.compose.ui.geometry.Offset(inset, inset)
                val surface = androidx.compose.ui.geometry.Size(size.width - 2 * inset, size.height - 2 * inset)
                val radius = (settings.composer.radius?.dp?.toPx() ?: surface.minDimension / 2f)
                    .coerceAtMost(surface.minDimension / 2f)
                val corners = androidx.compose.ui.geometry.CornerRadius(radius)
                if (custom == null) drawRoundRect(matte, origin, surface, corners)
                else drawRoundRect(custom, origin, surface, corners)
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

@Composable internal fun composerRecordingTint() = LocalAppearance.current.composer.primary?.let {
    accentForSurface(DefaultDesign.colors.text, Color(it))
} ?: DefaultDesign.colors.text

@Composable internal fun composerRecordingIconSize() = when (LocalAppearance.current.composer.buttonSize) { 0 -> 20.dp; 2 -> 25.dp; else -> 23.dp }
