package com.vector.messenger.navigation.gesture

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import com.vector.messenger.design.VectorMotionSpec
import com.vector.messenger.feature.LocalAppearance

@Composable
internal fun MenuGestureIcon(controller: VectorGestureController, tint: Color) {
    val appearance = LocalAppearance.current
    val strength = VectorMotionSpec.strength(appearance)
    val pulse = remember { Animatable(1f) }
    val seen = remember { mutableIntStateOf(controller.activations) }
    LaunchedEffect(controller.activations) {
        if (seen.intValue != controller.activations) {
            seen.intValue = controller.activations
            pulse.animateTo(VectorMotionSpec.pressScale(.86f, appearance), VectorMotionSpec.press(true, appearance))
            pulse.animateTo(1f, VectorMotionSpec.press(false, appearance))
        }
    }
    val release = animateFloatAsState(controller.iconPull, VectorMotionSpec.feedback(appearance), label = "Menu icon return")
    Canvas(Modifier.fillMaxSize()) {
        val pull = if (controller.direction == VectorGestureDirection.Right) controller.iconPull else release.value
        for (line in -1..1) {
            val shift = (2f - kotlin.math.abs(line)) * pull * strength * size.width / 16f
            val half = size.width * .33f * pulse.value
            val y = center.y + line * size.height / 6f * pulse.value
            drawLine(tint, Offset(center.x - half + shift, y), Offset(center.x + half + shift, y),
                strokeWidth = size.width / 12f, cap = StrokeCap.Round)
        }
    }
}