package com.vector.messenger

import com.vector.messenger.feature.*
import org.junit.Assert.*
import org.junit.Test

class PresentationStateTest {
    @Test fun selectionKeepsPerMessageFlagsAndEnforcesItsBound() {
        val selection = MessageSelection()
        selection.start(1)
        assertTrue(selection.contains(1)); assertFalse(selection.contains(2))
        selection.toggle(2)
        assertEquals(2, selection.count); assertTrue(selection.contains(1)); assertTrue(selection.contains(2))
        selection.toggle(1)
        assertFalse(selection.contains(1)); assertTrue(selection.contains(2)); assertTrue(selection.active)
        for (id in 3L..101) selection.add(id)
        assertEquals(100, selection.count); assertFalse(selection.add(102))
        selection.retain(setOf(2, 3))
        assertEquals(listOf(2L, 3L), selection.ids())
        selection.clear(); assertEquals(0, selection.count); assertFalse(selection.active)
    }
    @Test fun pressureKeepsCompressionAndVibrationButStopsAfterRelease() {
        var now = 100L
        val pressure = MessagePressureHold { now }
        pressure.begin(now, 450)
        now = 700; pressure.frame(now)
        assertTrue(pressure.running); assertTrue(pressure.scale < 1f); assertNotEquals(0f, pressure.x)
        pressure.menuReady(); now += 45; pressure.frame(now)
        assertTrue(pressure.scale < 1f)
        pressure.settle(); now += 121; pressure.frame(now)
        assertFalse(pressure.running); assertEquals(1f, pressure.scale, 0f)
        assertEquals(0f, pressure.x, 0f); assertEquals(0f, pressure.tint, 0f)
    }
    @Test fun pressureCancellationImmediatelyResetsThePressedMessageOnly() {
        var now = 100L
        val pressed = MessagePressureHold { now }
        val other = MessagePressureHold { now }
        pressed.begin(now, 450); now += 600; pressed.frame(now)
        assertTrue(pressed.running); assertFalse(other.running)
        pressed.reset(); assertFalse(pressed.running); assertEquals(1f, pressed.scale, 0f)
        assertEquals(1f, other.scale, 0f)
    }
    @Test fun appearanceModelBoundsAndSystemMotionRemainIndependentOfStorage() {
        val settings = AppearanceSettings(hold = 0, speed = 0, glassBlur = 20).normalized()
        assertEquals(120, settings.hold); assertEquals(50, settings.speed); assertEquals(3, settings.glassBlur)
        assertEquals(settings, settings.normalized())
        assertTrue(settings.respectingSystemMotion(false).reducedMotion)
    }
}
