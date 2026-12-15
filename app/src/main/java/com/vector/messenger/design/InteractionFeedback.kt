package com.vector.messenger.design

import android.os.SystemClock
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalHapticFeedback
import com.vector.messenger.feature.LocalAppearance

/** Use the platform tick so system touch feedback and the in-app switch both apply. */
@Composable
internal fun rememberLightTick(): () -> Unit {
    val feedback by rememberUpdatedState(LocalHapticFeedback.current)
    val settings by rememberUpdatedState(LocalAppearance.current)
    return remember {
        var last = -100L
        val tick: () -> Unit = {
            val now = SystemClock.uptimeMillis()
            if (settings.haptics && settings.hapticStrength > 0 && now - last >= 90L) {
                last = now
                feedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
        }
        tick
    }
}

/** Ignore initial composition, restoration and repeated recompositions at the same stop. */
@Composable
internal fun TickOnChange(value: Any?, resetKey: Any? = Unit) {
    val tick = rememberLightTick()
    var previous by remember(resetKey) { mutableStateOf(value) }
    LaunchedEffect(value, resetKey) {
        if (previous != value) {
            previous = value
            tick()
        }
    }
}
