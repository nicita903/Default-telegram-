package com.vector.messenger.feature.profile

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import com.vector.messenger.design.VectorMotionSpec
import com.vector.messenger.feature.LocalAppearance
import kotlin.math.roundToInt

internal fun photoColumns(current: Int, zoom: Float, minimum: Int): Int {
    if (!zoom.isFinite() || zoom <= 0f || zoom in .86f..1.16f) return current
    val target = (current / zoom).roundToInt()
    return (if (zoom > 1f) minOf(current - 1, target) else maxOf(current + 1, target))
        .coerceIn(minimum, 6)
}

// Keep the existing rows while fingers move. Regroup once on release.
@Composable
internal fun Modifier.photoGridZoom(columns: Int, minimum: Int, change: (Int) -> Unit): Modifier {
    val update by rememberUpdatedState(change)
    var scale by remember { mutableFloatStateOf(1f) }
    var pinching by remember { mutableStateOf(false) }
    var release by remember { mutableIntStateOf(0) }
    var origin by remember { mutableStateOf(TransformOrigin.Center) }
    val duration = VectorMotionSpec.duration(190, LocalAppearance.current)
    LaunchedEffect(pinching, release, duration) {
        if (!pinching && scale != 1f) {
            animate(scale, 1f, animationSpec = tween(duration)) { value, _ -> scale = value }
        }
    }
    return clipToBounds().pointerInput(columns, minimum) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var zoom = 1f
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val pressed = event.changes.count { it.pressed }
                    if (pressed >= 2) {
                        if (!pinching) {
                            val center = event.calculateCentroid(useCurrent = true)
                            origin = TransformOrigin(center.x / size.width.coerceAtLeast(1),
                                center.y / size.height.coerceAtLeast(1))
                            pinching = true
                        }
                        zoom = (zoom * event.calculateZoom()).coerceIn(.33f, 3f)
                        scale = zoom.coerceIn(.82f, 1.25f)
                    }
                    if (pinching) event.changes.forEach { it.consume() }
                } while (pressed > 0)
                val target = photoColumns(columns, zoom, minimum)
                if (target != columns) {
                    // Compensate for the new cell width before settling to its exact size.
                    scale = (scale * target / columns).coerceIn(.82f, 1.25f)
                    update(target)
                }
            } finally {
                if (pinching) release++
                pinching = false
            }
        }
    }.graphicsLayer {
        transformOrigin = origin
        scaleX = scale
        scaleY = scale
    }
}
