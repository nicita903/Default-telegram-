package com.vector.messenger.design

// The caller supplies eased travel. Keep intermediate phases continuous when reversing.
internal fun flightPhase(progress: Float, start: Float, end: Float): Float {
    val t = ((progress - start) / (end - start)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

internal fun flightDuration(distanceDp: Float, returning: Boolean): Int {
    val distance = (distanceDp / 690f).coerceIn(0f, 1f)
    return if (returning) 232 + (108 * distance).toInt() else 292 + (120 * distance).toInt()
}

internal fun flightArc(t: Float) = 4f * t * (1f - t)

// The sheet starts off screen but covers most of the distance before the name settles.
internal fun sheetRemaining(progress: Float): Float {
    val remaining = 1f - progress.coerceIn(0f, 1f)
    return remaining * remaining
}

internal fun nameTravel(progress: Float): Float =
    progress + .32f * progress * (1f - progress)
