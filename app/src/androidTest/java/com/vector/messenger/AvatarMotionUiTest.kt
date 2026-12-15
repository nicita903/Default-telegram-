package com.vector.messenger

import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.junit4.createComposeRule
import com.vector.messenger.design.*
import com.vector.messenger.feature.AppearanceSettings
import com.vector.messenger.feature.LocalAppearance
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AvatarMotionUiTest {
    @get:Rule val compose = createComposeRule()
    private val motion = AvatarMotion()
    private val chat = mutableStateOf<Long?>(7L)
    private val header = AvatarAnchor().apply { bounds = Rect(65f, 35f, 99f, 69f) }
    private val source = AvatarFrame(Rect(18f, 480f, 60f, 522f), null, "Example", 7L)

    private fun start(): AvatarFlight {
        compose.setContent {
            CompositionLocalProvider(LocalAppearance provides AppearanceSettings(reducedMotion = false)) {
                DefaultTheme { AvatarOverlay(motion, header, chat.value) }
            }
        }
        compose.mainClock.autoAdvance = false
        val flight = AvatarFlight(7L, source)
        compose.runOnIdle { motion.flight = flight }
        compose.mainClock.advanceTimeBy(96)
        return flight
    }

    @Test fun initialsReachHeaderAndReleaseOverlay() {
        val flight = start()
        compose.mainClock.advanceTimeBy(900)
        compose.runOnIdle {
            assertEquals(1f, flight.progress.value, .001f)
            assertNull(motion.flight)
        }
    }

    @Test fun reverseStartsAtRenderedPositionAndReturnsToMeasuredRow() {
        val flight = start()
        compose.mainClock.advanceTimeBy(80)
        lateinit var back: AvatarFlight
        compose.runOnIdle {
            back = flight.reverse()
            assertEquals(flight.rendered, back.source.bounds)
            motion.visibleRows[7L] = AvatarAnchor().apply { bounds = source.bounds }
            motion.flight = back
            chat.value = null
        }
        compose.mainClock.advanceTimeBy(900)
        compose.runOnIdle {
            assertEquals(1f, back.progress.value, .001f)
            assertNull(motion.flight)
        }
    }

    @Test fun backDuringEntryClearsPendingAvatar() {
        start()
        compose.runOnIdle { chat.value = null }
        compose.mainClock.advanceTimeBy(48)
        compose.runOnIdle { assertNull(motion.flight) }
    }
}
