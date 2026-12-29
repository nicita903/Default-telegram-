package com.vector.messenger

import com.vector.messenger.feature.ComposerPart
import com.vector.messenger.feature.composerSlots
import com.vector.messenger.feature.handPosition
import org.junit.Test

class ComposerSlotsTest {
    @Test fun keyboardCollapsePreservesControlsInEveryOrder() {
        fun orders(parts: List<ComposerPart>): List<List<ComposerPart>> =
            if (parts.isEmpty()) listOf(emptyList()) else parts.flatMap { part ->
                orders(parts - part).map { listOf(part) + it }
            }
        val layouts = orders(ComposerPart.values().filterNot { it == ComposerPart.Text })
        check(layouts.size == 24)
        for (order in layouts) for (width in listOf(192, 206, 210, 257, 320, 351, 411, 600)) {
            var previous = width
            for (step in 0..100) {
                val slots = composerSlots(width, 48, 6, order, step / 100f)
                val key = slots.getValue(ComposerPart.Keyboard).width
                check(key in 0..previous)
                previous = key
                if (step == 100) check(key == 0)
                val widths = slots.filterKeys { step == 0 || it != ComposerPart.Keyboard }.values.map { it.width }
                check(widths.max() - widths.min() <= 1)
                check(slots.filterKeys { it != ComposerPart.Keyboard }.values.all { it.width >= 48 })
                for (side in listOf(0f, 1f)) {
                    val regions = slots.values.filter { it.width > 0 }.map {
                        val x = handPosition(it.x, it.width, width, side)
                        x until x + it.width
                    }.sortedBy { it.first }
                    check(regions.first().first == 0 && regions.last().last == width - 1)
                    check(regions.zipWithNext().all { (a,b) -> a.last < b.first })
                }
            }
        }
    }
}
