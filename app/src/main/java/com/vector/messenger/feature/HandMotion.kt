package com.vector.messenger.feature

import kotlin.math.roundToInt

/** Work in logical coordinates so placeRelative can handle RTL once. */
internal fun handCoordinate(x: Int, itemWidth: Int, width: Int, progress: Float, lead: Float = 0f): Float {
    val t = progress.coerceIn(0f, 1f)
    val path = t + lead * 4f * t * (1f - t)
    return (x + (width - itemWidth - 2 * x) * path).coerceIn(0f, (width - itemWidth).coerceAtLeast(0).toFloat())
}

internal fun handPosition(x: Int, itemWidth: Int, width: Int, progress: Float, lead: Float = 0f): Int =
    handCoordinate(x, itemWidth, width, progress, lead).roundToInt()

// Zero slope at each end lets the controls land without a final vertical kick.
internal fun handLift(progress: Float): Float {
    val t = progress.coerceIn(0f, 1f)
    val arc = 4f * t * (1f - t)
    return arc * arc
}

internal fun handPull(dx: Float, actionOnLeft: Boolean, mirrored: Boolean): Float {
    val towardCenter = if (actionOnLeft) dx else -dx
    val pull = (towardCenter / 240f).coerceIn(0f, .31f)
    return if (mirrored) 1f - pull else pull
}

// The slot nearest the action starts first. Reverse traversal unwinds the same wave.
internal fun rollPhase(progress: Float, slot: Int, count: Int, actionFirst: Boolean): Float {
    val rank = if (actionFirst) slot else count - 1 - slot
    val delay = .32f * rank / (count - 1).coerceAtLeast(1)
    val u = ((progress - delay) / .68f).coerceIn(0f, 1f)
    return u * u * (3f - 2f * u)
}
