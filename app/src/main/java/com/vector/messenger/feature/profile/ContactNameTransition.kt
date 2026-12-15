package com.vector.messenger.feature.profile

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import com.vector.messenger.design.VectorMotionSpec
import com.vector.messenger.feature.LocalAppearance

internal val LocalProfileNameModifier = compositionLocalOf<Modifier> { Modifier }

internal fun LayoutCoordinates.nameScreenBounds(): Rect? {
    val start = localToScreen(Offset.Zero)
    if (!start.isSpecified || size.width == 0 || size.height == 0) return null
    return Rect(start.x, start.y, start.x + size.width, start.y + size.height)
}

// The conversation and profile dialog have separate window origins. Replay the actual
// card text above its clipped parents until it reaches its measured resting position.
@Composable
internal fun ContactNameTransition(origin: Rect?, content: @Composable () -> Unit) {
    val duration = VectorMotionSpec.duration(350, LocalAppearance.current)
    if (origin == null || duration == 0) {
        content()
        return
    }
    val layer = rememberGraphicsLayer()
    val progress = remember(origin) { Animatable(0f) }
    var root by remember { mutableStateOf<Offset?>(null) }
    var target by remember { mutableStateOf<Rect?>(null) }
    var finished by remember(origin) { mutableStateOf(false) }
    val ready = root != null && target != null
    LaunchedEffect(ready, duration, origin) {
        if (ready && !finished) {
            progress.animateTo(1f, tween(duration))
            finished = true
        }
    }
    val name = if (finished) Modifier else Modifier
        .onGloballyPositioned { target = it.nameScreenBounds() }
        .drawWithContent {
            if (root != null && target != null) {
                layer.record { this@drawWithContent.drawContent() }
            } else drawContent()
        }
    Box(Modifier.fillMaxSize().onGloballyPositioned { root = it.nameScreenBounds()?.topLeft }
        .drawWithContent {
            drawContent()
            val end = target ?: return@drawWithContent
            val top = root ?: return@drawWithContent
            if (finished) return@drawWithContent
            val t = progress.value
            val initial = minOf(origin.height / end.height, origin.width / end.width, 1f)
            val factor = initial + (1f - initial) * t
            val x = origin.center.x + (end.center.x - origin.center.x) * (1f - (1f - t) * (1f - t))
            val y = origin.center.y + (end.center.y - origin.center.y) * t
            withTransform({
                translate(x - top.x - end.width * factor / 2f, y - top.y - end.height * factor / 2f)
                scale(factor, factor, Offset.Zero)
            }) { drawLayer(layer) }
        }) {
        CompositionLocalProvider(LocalProfileNameModifier provides name, content = content)
    }
}
