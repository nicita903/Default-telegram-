package com.vector.messenger.signal

import androidx.compose.runtime.Composable
import com.vector.messenger.feature.profile.StoryEntry

@Composable
internal fun signalStoryEntries(): List<StoryEntry> = emptyList()

@Composable
internal fun signalStoryPublishingAvailable() = false

@Composable
internal fun SignalStoryComposer(close: () -> Unit) { androidx.compose.runtime.LaunchedEffect(Unit) { close() } }
