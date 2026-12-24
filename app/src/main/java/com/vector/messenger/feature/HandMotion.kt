package com.vector.messenger.feature

import kotlin.math.roundToInt

/** Work in logical coordinates so placeRelative can handle RTL once. */
internal fun handPosition(x: Int, itemWidth: Int, width: Int, progress: Float, lead: Float = 0f): Int {
    val t = progress.coerceIn(0f, 1f)
    val path = t + lead * 4f * t * (1f - t)
    return (x + (width - itemWidth - 2 * x) * path).roundToInt().coerceIn(0, (width - itemWidth).coerceAtLeast(0))
}

internal fun handPull(dx: Float, actionOnLeft: Boolean, mirrored: Boolean): Float {
    val towardCenter = if (actionOnLeft) dx else -dx
    val pull = (towardCenter / 240f).coerceIn(0f, .31f)
    return if (mirrored) 1f - pull else pull
}
