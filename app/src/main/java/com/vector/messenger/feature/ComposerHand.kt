package com.vector.messenger.feature

import android.content.Context
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.LayoutDirection
import com.vector.core.audio.composerSwipeLeftHanded

internal class ComposerHand(context: Context) {
    private val prefs = context.getSharedPreferences("composer-hand", Context.MODE_PRIVATE)
    var mirrored by mutableStateOf(prefs.getBoolean("mirror", false))
        private set
    var pull by mutableStateOf<Float?>(null)
    var bounds = emptyMap<ComposerPart, Rect>()
    var actionOnLeft = false
    var discard by mutableFloatStateOf(0f)
    var lock by mutableFloatStateOf(0f)
    fun resetDrag() { discard = 0f; lock = 0f }
    fun setMirror(value: Boolean) {
        if (mirrored == value) return
        mirrored = value
        prefs.edit().putBoolean("mirror", value).apply()
    }
}
internal val LocalComposerHand = staticCompositionLocalOf<ComposerHand?> { null }

@Composable
internal fun rememberComposerHand(chatId: Long): ComposerHand {
    val context = LocalContext.current.applicationContext
    return remember(context, chatId) { ComposerHand(context) }
}

// Only gestures starting on the controls qualify. Never steal text selection or a held mic.
internal fun Modifier.handSwipe(hand: ComposerHand, recording: State<Boolean>, direction: LayoutDirection) = pointerInput(hand, direction) {
    awaitEachGesture {
        val down = awaitFirstDown(false, PointerEventPass.Initial)
        if (recording.value) return@awaitEachGesture
        val rtl = direction == LayoutDirection.Rtl
        val point = if (rtl) down.position.copy(x = size.width - down.position.x) else down.position
        val hit = hand.bounds.entries.firstOrNull { it.key != ComposerPart.Text && it.value.contains(point) }
            ?: return@awaitEachGesture
        var moving = false
        val onLeft = hand.actionOnLeft
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.singleOrNull() ?: break
                if (change.id != down.id || recording.value || change.isConsumed) break
                val d = change.position - down.position
                if (!moving) {
                    val limit = if (hit.key == ComposerPart.Action) 180L else viewConfiguration.longPressTimeoutMillis
                    if (change.uptimeMillis - down.uptimeMillis >= limit) break
                    if (d.getDistance() < viewConfiguration.touchSlop) {
                        if (!change.pressed) break
                        continue
                    }
                    if (kotlin.math.abs(d.x) <= 2f * kotlin.math.abs(d.y)) break
                    moving = true
                }
                change.consume()
                hand.pull = handPull(d.x / density, onLeft, hand.mirrored)
                if (!change.pressed) {
                    val left = composerSwipeLeftHanded(d.x / density, d.y / density) ?: break
                    if (left != onLeft) hand.setMirror(!hand.mirrored)
                    break
                }
            }
        } finally {
            hand.pull = null
        }
    }
}
