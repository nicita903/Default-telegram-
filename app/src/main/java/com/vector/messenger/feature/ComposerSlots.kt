package com.vector.messenger.feature

import kotlin.math.roundToInt

internal data class ComposerSlot(val x: Int, val width: Int)

/** Collapse only the dedicated keyboard key and one gap. Keep every other touch target intact. */
internal fun composerSlots(width: Int, action: Int, gap: Int, order: List<ComposerPart>,
    keyboardFold: Float): Map<ComposerPart, ComposerSlot> {
    val visible = 1f - keyboardFold.coerceIn(0f, 1f)
    val spacing = minOf(gap, ((width - 4 * action) / 3).coerceAtLeast(0))
    val remaining = (width - 2 * spacing).coerceAtLeast(0)
    val keyboard = (((remaining - spacing) / 4f) * visible).roundToInt()
    val closingGap = (spacing * visible).roundToInt()
    val row = remaining - keyboard - closingGap
    var regular = 0
    var cursor = 0
    var index = 0
    return order.associateWith { part ->
        if (index > 0) {
            cursor += if (part == ComposerPart.Keyboard || (index == 1 && order.first() == ComposerPart.Keyboard)) closingGap else spacing
        }
        index++
        val button = if (part == ComposerPart.Keyboard) keyboard else {
            val start = (regular * row + 1) / 3
            regular++
            (regular * row + 1) / 3 - start
        }
        ComposerSlot(cursor, button).also { cursor += button }
    }
}
