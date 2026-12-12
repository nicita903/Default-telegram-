package com.vector.messenger

import com.vector.messenger.navigation.*
import com.vector.messenger.navigation.gesture.*
import org.junit.Assert.*
import org.junit.Test

class VectorNavigationTest {
    private fun recognizer() = VectorGestureRecognizer(GestureThresholds(28f, 8f, 20f, 14f))

    @Test fun searchMediaMatchesNativeTelegramPhotosWithoutAnAttachment() {
        val photo = com.vector.core.media.TelegramMedia(com.vector.core.media.MediaKind.Photo,
            com.vector.core.media.MediaFile(1), "sunrise.jpg", "image/jpeg")
        val message = com.vector.core.Message(1, 2, "", "", com.vector.core.Delivery.Received, media = photo)
        assertTrue(com.vector.messenger.feature.search.matchesSearchMessage(message, "sunrise"))
        assertFalse(com.vector.messenger.feature.search.matchesSearchMessage(message, "sunset"))
        assertFalse(com.vector.messenger.feature.search.matchesSearchMessage(message, ""))
    }

    @Test fun searchHoldRequiresFullDwellAndArmsOnce() {
        val machine = VectorGestureRecognizer(GestureThresholds(72f, 8f, 22f, 22f), rightOnly = true)
        machine.down()
        machine.move(80f, 0f)
        machine.beginHold(500, SearchHoldMillis)
        assertFalse(machine.activate(659))
        assertNull(machine.release())
        machine.down()
        machine.move(80f, 0f)
        machine.beginHold(500, SearchHoldMillis)
        assertTrue(machine.activate(660))
        assertFalse(machine.activate(661))
        assertEquals(VectorGestureDirection.Right, machine.release())
    }

    @Test fun searchNamesWaitForAnIdentityOrUseThePublicUsername() {
        assertNull(com.vector.messenger.feature.search.contactDisplayName("   "))
        assertEquals("@alex", com.vector.messenger.feature.search.contactDisplayName("", "alex"))
        assertEquals("Alex", com.vector.messenger.feature.search.contactDisplayName(" Alex ", "alex"))
    }

    @Test fun searchPullTracksFromZeroAndAddsResistancePastTheThreshold() {
        assertEquals(0f, searchPullFraction(0f, 72f), 0f)
        assertTrue(searchPullFraction(8f, 72f) > 0f)
        val activation = searchPullFraction(72f, 72f)
        assertEquals(.5f, activation, .001f)
        assertTrue(searchPullFraction(144f, 72f) - activation < activation)
        val motion = MenuMotion(false)
        motion.preview(searchPullFraction(45f, 72f))
        assertFalse(motion.finishDrag(1.6f))
        motion.preview(searchPullFraction(83f, 72f))
        motion.preview(searchPullFraction(40f, 72f))
        assertTrue(motion.finishDrag(-.4f))
    }

    @Test fun globalGestureRejectsLeftAndCanCancelAfterRightHold() {
        val global = VectorGestureRecognizer(GestureThresholds(28f, 8f, 20f, 14f), rightOnly = true)
        global.down()
        global.move(-40f, 0f)
        assertEquals(VectorGestureState.Cancelled, global.state)
        assertNull(global.release())

        global.down()
        global.move(40f, 0f)
        global.beginHold(0)
        assertTrue(global.activate(180))
        global.move(85f, 0f)
        global.move(26f, 0f)
        assertEquals(VectorGestureState.Activated, global.state)
        global.move(0f, 0f)
        assertNull(global.release())
    }
    @Test fun moduleBackPopsVisitHistoryWithoutCreatingLoops() {
        val controller = VectorNavigationController(VectorModuleHistory())
        controller.select(AppModule.Music)
        controller.select(AppModule.Contacts)
        controller.select(AppModule.Contacts)
        assertEquals(3, controller.history.visits.size)
        assertTrue(controller.previous())
        assertEquals(AppModule.Music, controller.module)
        assertTrue(controller.previous())
        assertEquals(AppModule.Chats, controller.module)
        assertFalse(controller.previous())
    }
    @Test fun historyKeepsRepeatedVisitsButBoundsMemory() {
        var history = VectorModuleHistory()
        repeat(100) { history = history.visit(if (it % 2 == 0) AppModule.Music else AppModule.Chats) }
        assertEquals(32, history.visits.size)
        assertEquals(AppModule.Music, history.previous().current)
    }
    @Test fun thresholdAndHoldDoNotNavigateUntilRelease() {
        val machine = recognizer()
        machine.down(); machine.move(27f, 0f)
        assertEquals(VectorGestureState.Tracking, machine.state)
        machine.move(28f, 0f)
        assertEquals(VectorGestureState.ThresholdReached, machine.state)
        machine.beginHold(0)
        assertTrue(machine.activate(180))
        assertFalse(machine.activate(180)) // Only one activation/haptic per sequence.
        assertEquals(VectorGestureState.Activated, machine.state)
        assertEquals(VectorGestureDirection.Right, machine.release())
        assertNull(machine.release()) // No second navigation.
    }
    @Test fun leftGestureUsesTheSameThreshold() {
        val machine = recognizer()
        machine.down(); machine.move(-28f, 1f); machine.beginHold(0); machine.activate(180)
        assertEquals(VectorGestureDirection.Left, machine.release())
    }
    @Test fun earlyReleaseNeverNavigates() {
        val machine = recognizer()
        machine.down(); machine.move(30f, 0f); machine.beginHold(0)
        assertNull(machine.release())
        assertFalse(machine.activate(180))
    }
    @Test fun verticalIntentWinsBeforeAndAfterThreshold() {
        val machine = recognizer()
        machine.down(); machine.move(4f, 9f)
        assertEquals(VectorGestureState.Cancelled, machine.state)
        machine.reset(); machine.down(); machine.move(30f, 0f); machine.beginHold(0); machine.activate(180); machine.move(30f, 21f)
        assertNull(machine.release())
    }
    @Test fun reversalCancelsEvenAfterActivation() {
        val machine = recognizer()
        machine.down(); machine.move(40f, 0f); machine.beginHold(0); machine.activate(180); machine.move(25f, 0f)
        assertNull(machine.release())
    }
    @Test fun multiplePointersAndConsumedChildMovementCancel() {
        for (consumed in listOf(false, true)) {
            val machine = recognizer()
            machine.down(); machine.move(28f, 0f); machine.beginHold(0)
            machine.move(30f, 0f, pointerCount = if (consumed) 1 else 2, consumed = consumed)
            assertFalse(machine.activate(180))
            assertNull(machine.release())
        }
    }
    @Test fun cancelledSequenceDoesNotPoisonNextAttempt() {
        val machine = recognizer()
        repeat(10) {
            machine.down(); machine.move(0f, 30f); machine.reset()
            machine.down(); machine.move(28f, 0f); machine.beginHold(0); assertTrue(machine.activate(180))
            assertEquals(VectorGestureDirection.Right, machine.release()); machine.reset()
        }
    }
    @Test fun pixelThresholdScalesWithDensity() {
        val machine = VectorGestureRecognizer(GestureThresholds(84f, 24f, 60f, 42f))
        machine.down(); machine.move(28f, 0f)
        assertEquals(VectorGestureState.Tracking, machine.state)
        machine.move(84f, 0f)
        assertEquals(VectorGestureState.ThresholdReached, machine.state)
    }
}
