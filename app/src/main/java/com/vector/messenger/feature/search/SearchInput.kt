package com.vector.messenger.feature.search

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.dp
import com.vector.messenger.navigation.MenuMotion
import kotlin.math.abs

/** Attach only to the grab handle and exit control, outside scrolling content and system edges. */
internal fun Modifier.searchExitGesture(
    enabled: Boolean, thresholdDp: Int, motion: MenuMotion, onDismiss: () -> Unit,
): Modifier = composed {
    val dismiss by rememberUpdatedState(onDismiss)
    pointerInput(enabled, thresholdDp, motion) {
        if (!enabled) return@pointerInput
        val travel = 2f * thresholdDp.dp.toPx()
        val slop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val velocity = VelocityTracker()
            velocity.addPosition(down.uptimeMillis, down.position)
            var ownsDrag = false
            var start = 1f
            try {
                while (true) {
                    val change = awaitPointerEvent().changes.singleOrNull() ?: break
                    if (change.id != down.id || change.isConsumed) break
                    velocity.addPosition(change.uptimeMillis, change.position)
                    val delta = change.position - down.position
                    if (!change.pressed) {
                        if (ownsDrag) {
                            change.consume()
                            val speed = velocity.calculateVelocity().y / travel
                            if (motion.finishDrag(speed)) dismiss()
                        }
                        break
                    }
                    if (!ownsDrag) {
                        if (abs(delta.x) > slop && abs(delta.x) >= abs(delta.y)) break
                        if (delta.y > slop) break
                        if (delta.y >= -slop) continue
                        ownsDrag = true
                        start = motion.progress
                        motion.startDrag()
                    }
                    motion.preview(start + (delta.y + slop).coerceAtMost(0f) / travel)
                    change.consume()
                }
            } finally {
                if (ownsDrag && motion.dragging) motion.cancelDrag()
            }
        }
    }
}
