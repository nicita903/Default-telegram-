package com.vector.messenger

import com.vector.messenger.navigation.gesture.*
import com.vector.messenger.feature.search.searchLocked
import org.junit.Assert.*
import org.junit.Test

class SearchGestureTest {
    @Test fun lensStaysRoundUntilReleaseAndExpandsContinuously() {
        assertEquals(0f, lensReveal(0f), 0f)
        assertEquals(1f, lensReveal(SearchArmedProgress), 0f)
        var previous = 0f
        for (frame in 0..1000) {
            val p = frame / 1000f
            val travel = searchFieldTravel(p)
            if (p <= SearchArmedProgress) assertEquals(0f, travel, 0f)
            else assertEquals(1f, lensReveal(p), 0f)
            assertTrue(travel in previous..1f)
            previous = travel
        }
        assertEquals(1f, previous, 0f)
    }

    @Test fun pullUsesTheListOriginAndKeepsItThroughTheTransition() {
        var progress = 0f
        val pull = PullSearchState(progress = { progress })
        pull.anchorBelowHeader(220f)
        pull.sharedIcon = true
        pull.tracking = true
        pull.anchorBelowHeader(0f)
        progress = SearchArmedProgress
        assertEquals(1f, pull.inputGap(), .001f)
        pull.tracking = false
        for (frame in 0..100) {
            progress = SearchArmedProgress + (1f - SearchArmedProgress) * frame / 100f
            pull.anchorBelowHeader(900f)
            assertEquals(220f, pull.headerBottom, 0f)
            assertEquals(1f, pull.inputGap() + searchFieldTravel(progress), .001f)
        }
        assertEquals(0f, pull.inputGap(), .001f)
        progress = 0f
        pull.anchorBelowHeader(180f)
        assertEquals(180f, pull.headerBottom, 0f)
    }

    private fun fast(dx: Float = 100f, dy: Float = 0f, elapsed: Long = 100, velocity: Float = 1000f) =
        isFastSearchSwipe(dx, dy, elapsed, velocity, 56f, 600f)
    @Test fun fastSwipeRequiresDistanceDirectionVelocityAndTime() {
        assertTrue(fast())
        assertTrue(fast(dx = -100f, velocity = -1000f))
        assertFalse(fast(dx = 30f))
        assertFalse(fast(dy = 80f))
        assertFalse(fast(elapsed = 500))
        assertFalse(fast(velocity = 200f))
        assertFalse(fast(velocity = -1000f))
        assertFalse(fast(elapsed = 0))
    }
    @Test fun automaticLockIncludesWhitespaceAndClearsOnlyWhenEmpty() {
        assertTrue(searchLocked("Mira", true))
        assertTrue(searchLocked(" ", true))
        assertFalse(searchLocked("", true))
        assertFalse(searchLocked("Mira", false))
    }
    @Test fun heldOrCancelledGestureCannotProduceReleaseNavigationTwice() {
        val recognizer = VectorGestureRecognizer(GestureThresholds(28f, 8f, 20f, 14f))
        recognizer.down(); recognizer.move(32f, 0f); recognizer.beginHold(0); recognizer.activate(180)
        assertEquals(VectorGestureDirection.Right, recognizer.release())
        assertNull(recognizer.release())
        recognizer.down(); recognizer.move(100f, 0f); recognizer.cancel()
        assertNull(recognizer.release())
    }
}
