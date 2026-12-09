package com.vector.messenger.feature.media

import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Shared across all visible looping media when graphics resources are constrained. */
private val lightweightPlayback = Semaphore(2)

internal suspend fun <T> withAnimationBudget(lightweight: Boolean, play: suspend () -> T): T =
    if (lightweight) lightweightPlayback.withPermit { play() } else play()
