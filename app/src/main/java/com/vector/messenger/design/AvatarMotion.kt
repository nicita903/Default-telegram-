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

internal class AvatarFlight(val chat: Long, val source: AvatarFrame, val returning: Boolean = false) {
    val progress = Animatable(0f)
    // Keep the last rendered position for Back during a flight without recomposing the list.
    var rendered = source.bounds
    fun reverse() = AvatarFlight(chat, AvatarFrame(rendered, source.image, source.name, source.owner), returning = true)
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
        val show = (t / .86f).coerceIn(0f, 1f)
        alpha = show
        translationY = 7.dp.toPx() * (1f - show)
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
    val duration = VectorMotionSpec.duration(if (active.returning) 340 else 420, LocalAppearance.current)
    var root by remember { mutableStateOf<Offset?>(null) }
    // Navigation can publish its destination one frame after the row click.
    val destination by rememberUpdatedState(currentChat)
    val anchor by rememberUpdatedState(header)
    fun target(): Rect? = when {
        active.returning && destination == null -> motion.visibleRows[active.chat]?.bounds
        !active.returning && destination == active.chat -> anchor.bounds
        else -> null
    }
    LaunchedEffect(active, duration) {
        try {
            val ready = withTimeoutOrNull(if (active.returning) 96L else 450L) {
                snapshotFlow { target() != null && root != null }.first { it }
            }
            if (ready == true) {
                active.progress.animateTo(1f, tween(duration, easing = TravelEase))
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
            val to = target() ?: from
            val t = active.progress.value
            val base = root ?: Offset.Zero
            val center = from.center + (to.center - from.center) * t
            val bend = minOf(10.dp.toPx(), kotlin.math.abs(from.top - to.top) * .025f)
            val x = center.x + bend * 4f * t * (1f - t)
            val radius = (from.width + (to.width - from.width) * t) / 2f
            active.rendered = Rect(x - radius, center.y - radius, x + radius, center.y + radius)
            translationX = x - base.x - size.width / 2f
            translationY = center.y - base.y - size.height / 2f
            scaleX = 2f * radius / size.width
            scaleY = scaleX
            alpha = if (root == null) 0f else 1f
        })
    }
}
