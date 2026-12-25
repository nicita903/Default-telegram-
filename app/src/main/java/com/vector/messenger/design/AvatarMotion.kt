package com.vector.messenger.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import com.vector.messenger.feature.LocalAppearance
import com.vector.messenger.feature.profile.nameScreenBounds
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal class AvatarFrame(val bounds: Rect, val image: ImageBitmap?, val name: String, val owner: Long)

internal class AvatarAnchor {
    var bounds by mutableStateOf<Rect?>(null)
    var image: ImageBitmap? = null
    var name = ""
    var owner = 0L
    fun frame() = bounds?.let { AvatarFrame(it, image, name, owner) }
}

internal val TravelEase = CubicBezierEasing(.32f, 0f, .18f, 1f)

internal val FlightEase = CubicBezierEasing(.24f, .06f, .18f, 1f)

internal class AvatarFlight(
    val chat: Long, val source: AvatarFrame, val returning: Boolean = false,
    val openedFraction: Float = 1f,
) {
    val progress = Animatable(0f)
    // Keep the last rendered position for Back during a flight without recomposing the list.
    var rendered = source.bounds
    var renderedFraction = 0f
    fun reverse() = AvatarFlight(chat, AvatarFrame(rendered, source.image, source.name, source.owner),
        returning = true, openedFraction = renderedFraction)
}

internal class AvatarMotion {
    val visibleRows = mutableStateMapOf<Long, AvatarAnchor>()
    var profileMoving by mutableStateOf(false)
    var flight by mutableStateOf<AvatarFlight?>(null)
}

internal val LocalAvatarMotion = staticCompositionLocalOf<AvatarMotion?> { null }
internal val LocalHeaderAvatar = compositionLocalOf<AvatarAnchor?> { null }
internal val LocalAvatarAnchor = staticCompositionLocalOf<AvatarAnchor?> { null }

@Composable
internal fun MovingAvatar(anchor: AvatarAnchor?, chat: Long?, header: Boolean, content: @Composable () -> Unit) {
    val motion = LocalAvatarMotion.current
    if (anchor == null || motion == null) {
        content()
        return
    }
    if (!header && chat != null) {
        DisposableEffect(motion, chat, anchor) {
            motion.visibleRows[chat] = anchor
            onDispose {
                if (motion.visibleRows[chat] === anchor) motion.visibleRows.remove(chat)
            }
        }
    }
    Box(Modifier.onGloballyPositioned { anchor.bounds = it.nameScreenBounds() }.graphicsLayer {
        val active = motion.flight
        alpha = when {
            header && motion.profileMoving -> 0f
            active == null -> 1f
            header -> 0f
            active.chat == chat -> 0f
            else -> 1f
        }
    }) {
        CompositionLocalProvider(LocalAvatarAnchor provides anchor, content = content)
    }
}

@Composable
internal fun Modifier.conversationTitleEntrance(): Modifier {
    val motion = LocalAvatarMotion.current ?: return this
    return graphicsLayer {
        val t = motion.flight?.takeUnless { it.returning }?.progress?.value ?: 1f
        val show = flightPhase(t, .08f, .78f)
        val settle = flightPhase(t, .08f, .98f)
        alpha = show
        translationY = 5.dp.toPx() * (1f - settle)
        scaleX = .97f + .03f * settle
        scaleY = scaleX
    }
}

@Composable
internal fun AvatarReplica(frame: AvatarFrame, modifier: Modifier) {
    Box(modifier.clearAndSetSemantics {}.size(42.dp).clip(DefaultDesign.avatarShape)) {
        if (frame.image != null) Image(frame.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else ChatAvatar(frame.name, 42.dp, frame.owner)
    }
}

@Composable
internal fun AvatarOverlay(motion: AvatarMotion, header: AvatarAnchor, currentChat: Long?) {
    val active = motion.flight ?: return
    val settings = LocalAppearance.current
    val density = LocalDensity.current.density
    val strength = VectorMotionSpec.strength(settings)
    var root by remember { mutableStateOf<Offset?>(null) }
    // Navigation can publish its destination one frame after the row click.
    val destination by rememberUpdatedState(currentChat)
    val anchor by rememberUpdatedState(header)
    fun target(): Rect? = when {
        active.returning && destination == null -> motion.visibleRows[active.chat]?.bounds
        !active.returning && destination == active.chat -> anchor.bounds
        else -> null
    }
    LaunchedEffect(active, settings.speed, strength) {
        try {
            val ready = withTimeoutOrNull(if (active.returning) 130L else 240L) {
                snapshotFlow { target() != null && root != null }.first { it }
            }
            if (ready == true) {
                val end = target() ?: return@LaunchedEffect
                val distance = (active.source.bounds.center - end.center).getDistance() / density
                val millis = flightDuration(distance, active.returning)
                val duration = VectorMotionSpec.duration((millis * kotlin.math.sqrt(active.openedFraction)).toInt(), settings)
                active.progress.animateTo(1f, tween(duration, easing = FlightEase))
            }
        } finally {
            if (motion.flight === active) motion.flight = null
        }
    }
    DisposableEffect(active, currentChat) {
        onDispose {
            if (!active.returning && currentChat == active.chat && motion.flight === active) motion.flight = null
        }
    }
    Box(Modifier.fillMaxSize().onGloballyPositioned { root = it.nameScreenBounds()?.topLeft }) {
        AvatarReplica(active.source, Modifier.graphicsLayer {
            val from = active.source.bounds
            val to = target()
            if (to == null && active.progress.value > 0f) {
                // A reordered or recycled row must never send the portrait back to its source.
                alpha = 0f
                return@graphicsLayer
            }
            val end = to ?: from
            val t = active.progress.value
            val base = root ?: Offset.Zero
            val center = from.center + (end.center - from.center) * t
            val bend = minOf(16.dp.toPx(), kotlin.math.abs(from.center.y - end.center.y) * .042f) * strength
            val x = center.x + bend * active.openedFraction * flightArc(t)
            val resize = if (active.returning) flightPhase(t, .04f, .84f) else flightPhase(t, .16f, .96f)
            val radius = (from.width + (end.width - from.width) * resize) / 2f
            active.renderedFraction = t
            active.rendered = Rect(x - radius, center.y - radius, x + radius, center.y + radius)
            translationX = x - base.x - size.width / 2f
            translationY = center.y - base.y - size.height / 2f
            scaleX = 2f * radius / size.width
            scaleY = scaleX
            alpha = if (root == null) 0f else 1f
        })
    }
}
