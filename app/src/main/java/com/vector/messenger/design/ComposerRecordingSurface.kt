package com.vector.messenger.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.vector.messenger.feature.LocalAppearance

/** Observes presses without consuming or replacing the recorder's hold/slide gestures. */
@Composable
internal fun Modifier.composerRecordingSurface(enabled: Boolean): Modifier {
    val colors = DefaultDesign.colors
    val settings = LocalAppearance.current
    var pressed by remember { mutableStateOf(false) }
    val scale = animateFloatAsState(if (pressed) VectorMotionSpec.pressScale(.96f, settings) else 1f,
        VectorMotionSpec.press(pressed, settings), label = "Recorder press")
    val fill = animateColorAsState(settings.composer.primary?.let { Color(it) } ?: colors.text.copy(alpha = if (pressed) .14f else if (settings.amoledBlack) .09f else .065f),
        VectorMotionSpec.feedback(settings), label = "Recorder surface")
    return this.graphicsLayer { scaleX = scale.value; scaleY = scale.value }
        .drawBehind {
            val radius = settings.composer.radius?.dp?.toPx() ?: 18.dp.toPx()
            drawRoundRect(fill.value, topLeft = androidx.compose.ui.geometry.Offset(6.dp.toPx(), 6.dp.toPx()),
                size = androidx.compose.ui.geometry.Size(size.width - 12.dp.toPx(), size.height - 12.dp.toPx()),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(radius, radius))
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

@Composable internal fun composerRecordingIconSize() = when (LocalAppearance.current.composer.buttonSize) { 0 -> 18.dp; 2 -> 22.dp; else -> 20.dp }
