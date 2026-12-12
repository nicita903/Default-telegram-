package com.vector.messenger.design

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.vector.messenger.feature.LocalAppearance
import android.os.SystemClock
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.roundToInt

/** Drift period in milliseconds. Longer than any reading task, so the field never competes. */
private const val DriftMillis = 26_000
/** Travel of each field, in dp, across one drift half-cycle. */
private val DriftTravel = 54.dp
private const val IdleDriftMillis = 4_000L

internal class AuroraActivity {
    val wake = Channel<Unit>(Channel.CONFLATED)
    var animateUntil = SystemClock.uptimeMillis() + IdleDriftMillis
        private set

    fun noteInput() {
        val now = SystemClock.uptimeMillis()
        if (animateUntil - now > IdleDriftMillis - 500) return
        animateUntil = now + IdleDriftMillis
        wake.trySend(Unit)
    }
}

internal fun Modifier.trackAuroraInput(activity: AuroraActivity) = pointerInput(activity) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        activity.noteInput()
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            activity.noteInput()
        } while (event.changes.any { it.pressed })
    }
}

/**
 * Aurora's colour field: three soft lights under the interface.
 *
 * The static gradients are drawn once and cached. Drift is a graphics-layer transform, so a moving
 * field never re-runs composition and never re-records its brush: only the layer matrix changes.
 * Reduced motion, disabled animation or zero intensity freezes the same three lights instead of
 * falling back to a flat sheet, so the design cannot degrade into plain black.
 */
@Composable
fun AuroraField(modifier: Modifier = Modifier, static: Boolean = false) =
    AuroraField(modifier, static, null)

@Composable
internal fun AuroraField(modifier: Modifier, static: Boolean, activity: AuroraActivity?) {
    val appearance = LocalAppearance.current
    var active by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    androidx.lifecycle.compose.LifecycleStartEffect(Unit) { active = true; onStopOrDispose { active = false } }
    val moving = !static && active && !appearance.reducedMotion && appearance.intensity > 0 && !useLightweightEffects()
    val drift = remember { Animatable(.5f) }
    val direction = remember { floatArrayOf(1f) }
    LaunchedEffect(moving, activity) {
        if (!moving) return@LaunchedEffect
        val durationScale = coroutineContext[MotionDurationScale]
        while (true) {
            if (durationScale?.scaleFactor == 0f) {
                snapshotFlow { durationScale.scaleFactor }.first { it > 0f }
            }
            val remaining = activity?.let { it.animateUntil - SystemClock.uptimeMillis() }
            if (activity != null && remaining != null && remaining <= 0L) {
                activity.wake.receive()
                continue
            }
            val destination = direction[0]
            val duration = (DriftMillis * abs(destination - drift.value)).roundToInt().coerceAtLeast(1)
            val reached = if (remaining == null) {
                drift.animateTo(destination, tween(duration, easing = LinearEasing))
                true
            } else withTimeoutOrNull(remaining) {
                drift.animateTo(destination, tween(duration, easing = LinearEasing))
                true
            } ?: false
            if (reached) direction[0] = 1f - destination
        }
    }
    val phase = if (static) null else drift.asState()
    val colors = DefaultDesign.colors
    val intensity = if (colors.isWhite) .12f else 1f
    Box(modifier.clipToBounds()) {
        AuroraBlob(colors.accent, Alignment.TopStart, 560.dp, (-150).dp, (-230).dp, phase, travelX = 1f, travelY = .55f, alpha = .52f * intensity)
        AuroraBlob(colors.secondaryAccent, Alignment.TopEnd, 470.dp, 120.dp, (-70).dp, phase, travelX = -.8f, travelY = .7f, alpha = .34f * intensity)
        AuroraBlob(colors.active, Alignment.CenterEnd, 520.dp, 200.dp, 120.dp, phase, travelX = -1.2f, travelY = -.5f, alpha = .22f * intensity)
        // Readability scrim: strongest behind the header, fading into the canvas by two thirds.
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(
            0f to colors.base.copy(alpha = .22f),
            .40f to colors.base.copy(alpha = .80f),
            .78f to colors.base,
            1f to colors.base,
        )))
    }
}

@Composable
private fun BoxScope.AuroraBlob(
    color: Color, alignment: Alignment, size: Dp, dx: Dp, dy: Dp,
    drift: State<Float>?, travelX: Float, travelY: Float, alpha: Float,
) {
    val travel = with(LocalDensity.current) { DriftTravel.toPx() }
    Box(
        Modifier.align(alignment).offset(x = dx, y = dy).size(size)
            .graphicsLayer {
                val t = (drift?.value ?: .5f) - .5f
                translationX = travel * t * 2f * travelX
                translationY = travel * t * 2f * travelY
            }
            .background(Brush.radialGradient(listOf(
                color.copy(alpha = alpha),
                color.copy(alpha = alpha * .42f),
                Color.Transparent,
            ))),
    )
}
