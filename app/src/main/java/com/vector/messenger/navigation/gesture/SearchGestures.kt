package com.vector.messenger.navigation.gesture

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/** Release-only decision shared with the hold recognizer. All dimensions are physical pixels. */
fun isFastSearchSwipe(dx: Float, dy: Float, elapsed: Long, velocityX: Float, distance: Float, velocity: Float): Boolean =
    elapsed in 1..350 && abs(dx) >= distance && abs(dx) > abs(dy) * 2 && abs(velocityX) >= velocity && dx * velocityX > 0

@Stable
class PullSearchState {
    var distance by mutableFloatStateOf(0f)
        internal set
    var tracking by mutableStateOf(false)
        internal set
}

private class PullCoordinates { var current: LayoutCoordinates? = null }

/** Claims only a downward touch drag that starts at the top of Chats. */
fun Modifier.pullToSearch(
    list: LazyListState, state: PullSearchState, enabled: Boolean, thresholdDp: Int,
    haptics: Boolean, onOpen: () -> Unit,
): Modifier = composed {
    val threshold = with(LocalDensity.current) { thresholdDp.dp.toPx() }
    val slop = LocalViewConfiguration.current.touchSlop
    val haptic = LocalHapticFeedback.current
    val open by rememberUpdatedState(onOpen)
    val coordinates = remember { PullCoordinates() }
    onGloballyPositioned { coordinates.current = it }.pointerInput(list, state, enabled, threshold, slop, haptics) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (down.type != PointerType.Touch || list.canScrollBackward) return@awaitEachGesture
            fun position(change: PointerInputChange) = coordinates.current?.takeIf { it.isAttached }
                ?.localToRoot(change.position) ?: change.position
            val start = position(down)
            var claimed = false
            var ticked = false
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.singleOrNull()?.takeIf { it.id == down.id } ?: break
                    val delta = position(change) - start
                    if (!change.pressed) {
                        if (change.changedToUp() && claimed && state.distance >= threshold) {
                            change.consume()
                            open()
                        }
                        break
                    }
                    if (!claimed) {
                        if (delta.y < -slop || (abs(delta.x) > slop && abs(delta.x) >= abs(delta.y))) break
                        if (delta.y <= slop || delta.y < abs(delta.x) * 1.5f || list.canScrollBackward) continue
                        claimed = true
                        state.tracking = true
                    }
                    state.distance = (delta.y - slop).coerceIn(0f, threshold * 2f)
                    if (!ticked && state.distance >= threshold) {
                        ticked = true
                        if (haptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    change.consume()
                }
            } finally {
                state.distance = 0f
                state.tracking = false
            }
        }
    }
}
