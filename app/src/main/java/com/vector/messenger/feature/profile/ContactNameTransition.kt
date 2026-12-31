package com.vector.messenger.feature.profile

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import com.vector.messenger.design.FlightEase
import androidx.compose.animation.core.LinearEasing
import com.vector.messenger.design.flightPhase
import com.vector.messenger.design.flightArc
import androidx.compose.ui.unit.dp
import com.vector.messenger.design.LocalAvatarMotion
import androidx.compose.ui.graphics.graphicsLayer
import com.vector.messenger.design.LocalHeaderAvatar
import com.vector.messenger.design.AvatarReplica
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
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

// The same normalized curve drives the image mask, identity and reverse flight.
internal fun profileTravel(time: Float): Float {
    val t = time.coerceIn(0f, 1f)
    val x = t.toDouble()
    return (x * x * (6.0 - 8.0 * x + 3.0 * x * x)).toFloat()
}

internal val LocalProfileNameModifier = compositionLocalOf<Modifier> { Modifier }

internal fun LayoutCoordinates.nameScreenBounds(): Rect? {
    val start = localToScreen(Offset.Zero)
    if (!start.isSpecified || size.width == 0 || size.height == 0) return null
    return Rect(start.x, start.y, start.x + size.width, start.y + size.height)
}

// The conversation and profile dialog have separate window origins. Replay the actual
// card text above its clipped parents until it reaches its measured resting position.
@Composable
internal fun ContactNameTransition(origin: Rect?, closing: Boolean, onClosed: () -> Unit, content: @Composable () -> Unit) {
    val duration = VectorMotionSpec.duration(if (closing) 255 else 355, LocalAppearance.current)
    val close by rememberUpdatedState(onClosed)
    if (duration == 0) {
        LaunchedEffect(closing) { if (closing) close() }
        content()
        return
    }
    if (origin == null) {
        val reveal = remember { Animatable(0f) }
        val entrance = remember { ProfileEntrance(null) { reveal.value } }
        var settled by remember { mutableStateOf(false) }
        LaunchedEffect(duration) {
            reveal.animateTo(1f, tween(duration, easing = FlightEase))
            settled = true
        }
        CompositionLocalProvider(LocalProfileEntrance provides if (settled) null else entrance, content = content)
        return
    }
    val layer = rememberGraphicsLayer()
    val progress = remember(origin) { Animatable(0f) }
    val header = LocalHeaderAvatar.current
    val entrance = remember(origin) { ProfileEntrance(header?.frame()) { profileTravel(progress.value) } }
    var root by remember { mutableStateOf<Offset?>(null) }
    var target by remember { mutableStateOf<Rect?>(null) }
    var finished by remember(origin) { mutableStateOf(false) }
    val motion = LocalAvatarMotion.current
    var fadeOnly by remember(origin) { mutableStateOf(false) }
    DisposableEffect(motion) {
        onDispose { motion?.profileMoving = false }
    }
    LaunchedEffect(duration, origin, closing) {
        if (closing) {
            // A scrolled-away title cannot be a useful shared element.
            val start = target
            fadeOnly = finished && (start == null || start.top < origin.top)
            finished = false
            motion?.profileMoving = !fadeOnly && progress.value > 0f
            val remaining = (duration * progress.value.coerceIn(0f, 1f)).toInt()
            progress.animateTo(0f, tween(if (fadeOnly) remaining / 2 else remaining, easing = LinearEasing))
            close()
            return@LaunchedEffect
        }
        if (finished) return@LaunchedEffect
        val ready = withTimeoutOrNull(350) {
            snapshotFlow { root != null && target != null }.first { it }
        }
        motion?.profileMoving = ready == true
        progress.animateTo(1f, tween(duration, easing = LinearEasing))
        finished = true
    }
    val tracking = Modifier.onGloballyPositioned { target = it.nameScreenBounds() }
    val name = if (finished || fadeOnly) tracking else tracking
        .drawWithContent {
            layer.record { this@drawWithContent.drawContent() }
        }
    Box(Modifier.fillMaxSize()
        .graphicsLayer { alpha = if (fadeOnly) entrance.progress() else 1f }
        .onGloballyPositioned { root = it.nameScreenBounds()?.topLeft }
        .drawWithContent {
            drawContent()
            val end = target ?: return@drawWithContent
            val top = root ?: return@drawWithContent
            if (finished || fadeOnly) return@drawWithContent
            val t = entrance.progress()
            val initial = minOf(origin.height / end.height, origin.width / end.width, .64f)
            val factor = initial + (1f - initial) * t
            val x = origin.center.x + (end.center.x - origin.center.x) * t
            val y = origin.center.y + (end.center.y - origin.center.y) * t
            withTransform({
                translate(x - top.x - end.width * factor / 2f, y - top.y - end.height * factor / 2f)
                scale(factor, factor, Offset.Zero)
            }) { drawLayer(layer) }
        }) {
        CompositionLocalProvider(LocalProfileNameModifier provides name,
            LocalProfileEntrance provides if (finished || fadeOnly) null else entrance, content = content)
        val frame = entrance.source
        if (!finished && !fadeOnly && frame != null) {
            AvatarReplica(frame, Modifier.graphicsLayer {
                val end = entrance.initials
                val top = root
                if (end == null || top == null) {
                    alpha = 0f
                } else {
                    val t = entrance.progress()
                    val delta = end.center - frame.bounds.center
                    val arc = minOf(8.dp.toPx(), kotlin.math.abs(delta.y) * .06f)
                    val center = frame.bounds.center + delta * t + Offset(arc * flightArc(t), 0f)
                    translationX = center.x - top.x - size.width / 2f
                    translationY = center.y - top.y - size.height / 2f
                    scaleX = (frame.bounds.width + (end.width - frame.bounds.width) * flightPhase(t, .04f, .94f)) / size.width
                    scaleY = scaleX
                    alpha = if (t >= 1f) 0f else 1f
                }
            })
        }
    }
}
