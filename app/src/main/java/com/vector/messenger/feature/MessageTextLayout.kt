package com.vector.messenger.feature

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.ceil

internal data class MessageFit(val width: Int, val below: Boolean)

internal fun fitMessageTime(limit: Int, textWidth: Int, lastEdge: Int, stamp: Int,
    gap: Int, allowInline: Boolean, full: Boolean): MessageFit {
    val required = lastEdge + gap + stamp
    val below = !allowInline || required > limit
    val natural = maxOf(textWidth, if (below) stamp else required)
    return MessageFit(if (full) limit else natural.coerceAtMost(limit), below)
}

private class LineMetrics { var result: TextLayoutResult? = null }

// Keep the actual annotated Text node, including inline emoji and link coordinates.
// Its layout callback runs during measurement. Never recompose just to fit a timestamp.
@Composable
internal fun MessageTextLayout(
    modifier: Modifier, full: Boolean,
    body: @Composable ((TextLayoutResult) -> Unit) -> Unit,
    timestamp: @Composable () -> Unit,
) {
    val metrics = remember { LineMetrics() }
    Layout(content = {
        Box { body { metrics.result = it } }
        Box { timestamp() }
    }, modifier = modifier) { children, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val text = children[0].measure(loose)
        val time = children[1].measure(loose)
        val result = metrics.result
        val last = (result?.lineCount ?: 0) - 1
        val rtl = layoutDirection == LayoutDirection.Rtl
        val valid = result != null && last >= 0 && result.size.width == text.width
        val edge = if (valid && result != null) ceil(if (rtl) text.width - result.getLineLeft(last)
            else result.getLineRight(last)).toInt().coerceIn(0, text.width) else text.width
        val lineHeight = if (valid && result != null) result.getLineBottom(last) - result.getLineTop(last) else 0f
        val fit = fitMessageTime(loose.maxWidth, text.width, edge, time.width, 8.dp.roundToPx(),
            valid && time.height <= lineHeight, full)
        val width = maxOf(constraints.minWidth, fit.width)
        val height = (text.height + if (fit.below) 3.dp.roundToPx() + time.height else 0)
            .coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) {
            text.placeRelative(0, 0)
            time.placeRelative(width - time.width, height - time.height)
        }
    }
}
