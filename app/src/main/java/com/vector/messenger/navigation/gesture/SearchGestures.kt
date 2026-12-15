package com.vector.messenger.navigation.gesture

import android.os.SystemClock
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import android.view.HapticFeedbackConstants
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/** Release-only decision shared with the hold recognizer. All dimensions are physical pixels. */
fun isFastSearchSwipe(dx: Float, dy: Float, elapsed: Long, velocityX: Float, distance: Float, velocity: Float): Boolean =
    elapsed in 1..350 && abs(dx) >= distance && abs(dx) > abs(dy) * 2 && abs(velocityX) >= velocity && dx * velocityX > 0

@Stable
class PullSearchState internal constructor(
    internal val preview: (Float) -> Unit = {},
    internal val release: (Float) -> Unit = {},
    internal val cancel: () -> Unit = {},
    internal val arm: () -> Unit = {},
    private val progress: () -> Float = { 0f },
) {
    var distance by mutableFloatStateOf(0f)
        internal set
    var tracking by mutableStateOf(false)
        internal set
    internal var sharedIcon by mutableStateOf(false)
    internal var armCount by mutableIntStateOf(0)
    internal var headerBottom by mutableFloatStateOf(0f)
        private set
    internal fun anchorBelowHeader(top: Float) {
        // Freeze the origin while the underlying chat surface translates and scales.
        if (!tracking && progress() == 0f && top > 0f) headerBottom = top
    }
    internal fun inputGap(): Float {
        if (!sharedIcon) return 0f
        val value = progress()
        return if (value <= SearchArmedProgress) value / SearchArmedProgress
        else 1f - searchFieldTravel(value)
    }
}

internal fun lensReveal(progress: Float): Float =
    (progress / SearchArmedProgress).coerceIn(0f, 1f)

internal fun searchFieldTravel(progress: Float): Float {
    val t = ((progress - SearchArmedProgress) / .74f).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

internal fun searchPullFraction(distance: Float, threshold: Float): Float =
    distance.coerceAtLeast(0f).let { it / (it + threshold) }

internal const val SearchHoldMillis = 160L
internal const val SearchArmedProgress = .12f

private class PullCoordinates { var current: LayoutCoordinates? = null }

/** Claims only a downward touch drag that starts at the top of Chats. */
fun Modifier.pullToSearch(
    list: LazyListState, state: PullSearchState, enabled: Boolean, thresholdDp: Int,
    haptics: Boolean, onOpen: () -> Unit,
): Modifier = composed {
    val threshold = with(LocalDensity.current) { thresholdDp.dp.toPx() }
    val reverseTolerance = with(LocalDensity.current) { 22.dp.toPx() }
    val slop = LocalViewConfiguration.current.touchSlop
    val view = LocalView.current
    val strength by rememberUpdatedState(com.vector.messenger.feature.LocalAppearance.current.hapticStrength)
    val open by rememberUpdatedState(onOpen)
    val coordinates = remember { PullCoordinates() }
    onGloballyPositioned { coordinates.current = it }.pointerInput(list, state, enabled, threshold, slop, haptics, reverseTolerance) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (down.type != PointerType.Touch || list.canScrollBackward) return@awaitEachGesture
            fun position(change: PointerInputChange) = coordinates.current?.takeIf { it.isAttached }
                ?.localToRoot(change.position) ?: change.position
            val start = position(down)
            val velocity = VelocityTracker().also { it.addPosition(down.uptimeMillis, start) }
            val machine = VectorGestureRecognizer(GestureThresholds(threshold, slop, reverseTolerance, reverseTolerance), rightOnly = true)
            machine.down()
            var claimed = false
            var finished = false
            fun armIfDue() {
                if (machine.activate(SystemClock.uptimeMillis())) {
                    state.arm()
                    state.armCount++
                    if (haptics && strength > 0) view.performHapticFeedback(when {
                        strength == 1 -> HapticFeedbackConstants.CLOCK_TICK
                        android.os.Build.VERSION.SDK_INT >= 34 -> HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE
                        else -> HapticFeedbackConstants.CONTEXT_CLICK
                    })
                }
            }
            try {
                while (true) {
                    val deadline = machine.holdDeadlineMillis
                    val event = if (deadline == null) awaitPointerEvent(PointerEventPass.Initial) else {
                        val remaining = deadline - SystemClock.uptimeMillis()
                        if (remaining > 0) withTimeoutOrNull(remaining) { awaitPointerEvent(PointerEventPass.Initial) } else null
                    }
                    if (event == null) {
                        armIfDue()
                        continue
                    }
                    val change = event.changes.singleOrNull()?.takeIf { it.id == down.id } ?: break
                    val point = position(change)
                    val delta = point - start
                    velocity.addPosition(change.uptimeMillis, point)
                    if (!change.pressed) {
                        if (change.changedToUp() && claimed) {
                            change.consume()
                            val distance = state.distance + threshold
                            val speed = velocity.calculateVelocity().y * threshold / (distance * distance)
                            armIfDue()
                            if (machine.release() != null) {
                                state.release(speed)
                                finished = true
                                open()
                            }
                        }
                        break
                    }
                    if (!claimed) {
                        if (delta.y < -slop || (abs(delta.x) > slop && abs(delta.x) >= abs(delta.y))) break
                        if (delta.y <= slop || delta.y < abs(delta.x) * 1.5f || list.canScrollBackward) continue
                        claimed = true
                        state.tracking = true
                        state.sharedIcon = true
                    }
                    state.distance = (delta.y - slop).coerceAtLeast(0f)
                    machine.move(state.distance, delta.x)
                    if (machine.state == VectorGestureState.Cancelled) break
                    if (machine.state == VectorGestureState.ThresholdReached) {
                        machine.beginHold(SystemClock.uptimeMillis(), SearchHoldMillis)
                    }
                    val fraction = searchPullFraction(state.distance, threshold)
                    val progress = SearchArmedProgress * (2f * fraction).coerceAtMost(1f)
                    state.preview(progress)
                    change.consume()
                }
            } finally {
                if (claimed && !finished) state.cancel()
                state.distance = 0f
                state.tracking = false
            }
        }
    }
}
