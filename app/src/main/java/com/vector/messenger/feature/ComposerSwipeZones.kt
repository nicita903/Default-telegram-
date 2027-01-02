package com.vector.messenger.feature

// The four zones follow the physical order, including mirrored and RTL layouts.
internal fun swipeKey(order: List<ComposerPart>, fraction: Float, reversed: Boolean): ComposerPart {
    if (order.size != 4 || ComposerPart.Keyboard !in order) return ComposerPart.Keyboard
    val i = (fraction * 4).toInt().coerceIn(0, 3)
    return order[if (reversed) 3 - i else i]
}

internal fun swipeDistance(part: ComposerPart) = when (part) {
    ComposerPart.Keyboard, ComposerPart.Text -> 16f
    ComposerPart.Action -> 48f
    else -> 32f
}

// Symmetric, bounded lift with a softer finish at the activation point.
internal fun composerLift(progress: Float): Float {
    val p = progress.coerceIn(0f, 1f)
    return p * p * (3f - 2f * p)
}
