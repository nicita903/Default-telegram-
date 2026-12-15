package com.vector.messenger.feature.search

import com.vector.messenger.navigation.gesture.searchFieldTravel

/** Reserve the row during the pull, but keep it invisible until the lens clears it. */
internal fun shortcutReveal(progress: Float, floating: Boolean, index: Int): Float {
    if (floating && searchFieldTravel(progress) < .93f) return 0f
    val start = (if (floating) .75f else .30f) + index * .018f
    val t = ((progress - start) / (if (floating) .21f else .44f)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}
