package com.vector.messenger.feature.profile

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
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
internal fun Modifier.photoGridZoom(columns: Int, minimum: Int, animateCells: Boolean = false,
    change: (Int, Offset, Float) -> Unit): Modifier {
    val update by rememberUpdatedState(change)
    var scale by remember { mutableFloatStateOf(1f) }
    var pinching by remember { mutableStateOf(false) }
    var release by remember { mutableIntStateOf(0) }
    var focus by remember { mutableStateOf(Offset.Zero) }
    var origin by remember { mutableStateOf(TransformOrigin.Center) }
    val duration = VectorMotionSpec.duration(190, LocalAppearance.current)
    LaunchedEffect(pinching, release, duration) {
        if (!pinching && scale != 1f) {
            animate(scale, 1f, animationSpec = tween(duration)) { value, _ -> scale = value }
        }
    }
    return clipToBounds().pointerInput(columns, minimum, animateCells) {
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
                            focus = center
                            origin = TransformOrigin(center.x / size.width.coerceAtLeast(1),
                                center.y / size.height.coerceAtLeast(1))
                            pinching = true
                        }
                        zoom = (zoom * event.calculateZoom()).coerceIn(.33f, 3f)
                        val bound = (zoom < 1f && columns == 6) || (zoom > 1f && columns == minimum)
                        val delta = zoom - 1f
                        val resistance = if (bound) 12f else if (delta < 0f) 2.8f else 1.8f
                        scale = 1f + delta / (1f + kotlin.math.abs(delta) * resistance)
                    }
                    if (pinching) event.changes.forEach { it.consume() }
                } while (pressed > 0)
                val target = photoColumns(columns, zoom, minimum)
                if (target != columns) {
                    update(target, focus, scale)
                    scale = if (animateCells) 1f else (scale * target / columns).coerceIn(.82f, 1.25f)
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

internal val sharedGap = 3.dp
internal val sharedInset = 12.dp

internal data class GridAnchor(val row: Int, val scrollOffset: Int)

// Preserve the photo under the fingers and its vertical position within the viewport.
internal fun gridAnchor(old: Int, next: Int, count: Int, row: Int, top: Int, edge: Float,
    gap: Float, x: Float, y: Float): GridAnchor {
    val column = (x / (edge + gap)).toInt().coerceIn(0, old - 1)
    val index = (row * old + column).coerceIn(0, count - 1)
    val newEdge = ((edge + gap) * old / next - gap).coerceAtLeast(1f)
    val fraction = ((y - top) / edge).coerceIn(0f, 1f)
    return GridAnchor(index / next, (fraction * newEdge - y).roundToInt())
}

// Store only row geometry. Each visible thumbnail moves from its old cell into the new one.
internal class GridReflow(
    private val list: LazyListState, private val old: Int, private val next: Int,
    private val focus: Offset, private val pinch: Float, private val inset: Float,
    private val gap: Float, private val rtl: Boolean
) {
    private val layout = list.layoutInfo
    private val width = layout.viewportSize.width.toFloat()
    private val edge = ((width - 2 * inset + gap) / old - gap).coerceAtLeast(1f)
    private val rows = layout.visibleItemsInfo.associate { it.index to it.offset }
    private var progress by mutableFloatStateOf(0f)

    fun anchor(count: Int): GridAnchor {
        val y = focus.y - layout.beforeContentPadding
        val row = rows.minByOrNull { kotlin.math.abs(it.value + edge / 2f - y) }
        val x = (if (rtl) width - focus.x else focus.x) - inset
        return gridAnchor(old, next, count, row?.key ?: 0, row?.value ?: 0, edge, gap, x, y)
    }

    suspend fun settle(duration: Int) {
        animate(0f, 1f, animationSpec = tween(duration)) { value, _ -> progress = value }
    }

    fun cell(index: Int): Modifier = Modifier.graphicsLayer {
        val oldTop = rows[index / old]
        val newTop = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index / next }?.offset
        if (oldTop == null || newTop == null || size.width == 0f) {
            alpha = progress
        } else {
            val t = 1f - progress
            val oldX = inset + (index % old) * (edge + gap) + edge / 2f
            val newX = inset + (index % next) * (size.width + gap) + size.width / 2f
            val oldY = oldTop + layout.beforeContentPadding + edge / 2f
            val newY = newTop + layout.beforeContentPadding + size.height / 2f
            val pivotX = if (rtl) width - focus.x else focus.x
            translationX = (oldX - newX + (oldX - pivotX) * (pinch - 1f)) * t * (if (rtl) -1f else 1f)
            translationY = (oldY - newY + (oldY - focus.y) * (pinch - 1f)) * t
            scaleX = 1f + (edge * pinch / size.width - 1f) * t
            scaleY = scaleX
        }
    }
}
