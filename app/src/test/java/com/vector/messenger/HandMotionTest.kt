package com.vector.messenger

import com.vector.messenger.feature.handPosition
import com.vector.messenger.feature.handPull
import org.junit.Test

class HandMotionTest {
    @Test fun buttonsTravelWithinBoundsAndReturnToExactMirroredSlots() {
        for (width in listOf(192, 240, 320, 360, 411, 720, 1080)) {
            val flexible = width - 48 - 18
            val button = flexible / 3
            val sizes = listOf(button, flexible - button * 2, button, 48)
            for (order in listOf(sizes, sizes.reversed(), sizes.drop(1) + sizes.first())) {
                var x = 0
                for (size in order) {
                    for (lead in listOf(.14f, -.08f, -.16f, .045f)) {
                        val positions = (0..100).map { handPosition(x, size, width, it / 100f, lead) }
                        check(positions.first() == x)
                        check(positions.last() == width - size - x)
                        check(positions.all { it >= 0 && it + size <= width })
                        check(positions.zipWithNext().all { (a, b) ->
                            if (positions.first() < positions.last()) a <= b else a >= b
                        })
                    }
                    x += size + 6
                }
                check(x - 6 == width)
            }
        }
    }

    @Test fun onlyInwardDragsPreviewTheSwitch() {
        check(handPull(60f, false, false) == 0f)
        check(handPull(-60f, false, false) == .25f)
        check(handPull(-60f, true, true) == 1f)
        check(handPull(60f, true, true) == .75f)
        check(handPull(-900f, false, false) <= .31f)
    }
}
