package com.vector.messenger

import com.vector.messenger.design.*
import org.junit.Test

class FlightTimingTest {
    @Test fun distanceAndDirection() {
        for (returning in listOf(false, true)) {
            val durations = (0..1000).map { flightDuration(it.toFloat(), returning) }
            check(durations.zipWithNext().all { (a, b) -> b >= a })
            check(durations.first() < durations.last())
            check(durations.last() == flightDuration(2000f, returning))
        }
        check(flightDuration(300f, true) < flightDuration(300f, false))
    }

    @Test fun avatarAndNameEndpoints() {
        check(flightArc(0f) == 0f && flightArc(1f) == 0f)
        check(nameTravel(0f) == 0f && nameTravel(1f) == 1f)
        check(sheetRemaining(0f) == 1f && sheetRemaining(1f) == 0f)
        for (i in 0..1000) {
            val t = i / 1000f
            check(flightArc(t) in 0f..1f)
            check(kotlin.math.abs(flightArc(t) - flightArc(1f - t)) < .00001f)
            check(nameTravel(t) in t..1f)
            check(sheetRemaining(t) in 0f..(1f - t))
        }
    }

    @Test fun smoothForwardAndReverse() {
        for ((start, end) in listOf(.04f to .86f, .18f to .98f, .08f to .96f, .16f to .96f, .04f to .84f)) {
            val phases = (0..1000).map { flightPhase(it / 1000f, start, end) }
            check(phases.first() == 0f && phases.last() == 1f)
            check(phases.zipWithNext().all { (a, b) -> b - a in 0f..0.003f })
            for (turn in listOf(25, 300, 750, 999)) {
                val reverse = (turn downTo 0).map { flightPhase(it / 1000f, start, end) }
                check(reverse.first() == phases[turn] && reverse.last() == 0f)
            }
        }
    }
}
