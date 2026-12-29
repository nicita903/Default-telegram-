package com.vector.messenger

import com.vector.messenger.feature.handPosition
import com.vector.messenger.feature.handPull
import com.vector.messenger.feature.handLift
import com.vector.messenger.feature.handCoordinate
import org.junit.Test
import com.vector.messenger.feature.rollPhase

class HandMotionTest {
    @Test fun slotsRollInSwipeOrderAndReverseWithoutJumps() {
        for (count in 3..4) for (i in 0 until count) {
            var last = 0f
            for (step in 0..1000) {
                val t = step / 1000f
                val u = rollPhase(t, i, count, true)
                check(u in last..1f)
                if (step == 0 || step == 1000) check(u == t)
                check(kotlin.math.abs(u + rollPhase(1f - t, i, count, false) - 1f) < .00001f)
                if (i > 0) check(u <= rollPhase(t, i - 1, count, true))
                last = u
            }
        }
    }

    @Test fun liftSettlesWithoutClippingOrPixelJumps() {
        check(handLift(0f) == 0f && handLift(1f) == 0f && handLift(.5f) == 1f)
        check(handLift(.001f) < .00002f)
        for (i in 0..1000) {
            val t = i / 1000f
            val lift = handLift(t)
            check(kotlin.math.abs(lift - handLift(1f - t)) < .00001f)
            check(23f * (1f - .09f * lift) + 2.75f * lift <= 24f)
            val position = handCoordinate(307, 48, 355, t, .14f)
            check(kotlin.math.abs(position - handPosition(307, 48, 355, t, .14f)) <= .5f)
        }
    }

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
