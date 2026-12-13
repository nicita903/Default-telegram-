package com.vector.messenger

import com.vector.messenger.feature.*
import com.vector.messenger.design.VectorMotionSpec
import com.vector.messenger.design.appearanceContrast
import com.vector.messenger.design.personalizationColors
import androidx.compose.ui.graphics.Color
import com.vector.messenger.navigation.gesture.*
import org.junit.Assert.*
import org.junit.Test

class AppearanceSettingsTest {
    @Test fun directionalMessageStylingUsesSharedDefaultsAndCanResetIndependently() {
        val initial = AppearanceSettings(bubbleCorners = 3, bubbleOpacity = 90, messageSp = 16)
        val customized = initial.withMessageStyle(outgoing = true) { MessageStyleOverrides(4, 80, 20) }
        assertEquals(3, customized.messageCorners(false))
        assertEquals(90, customized.messageOpacity(false))
        assertEquals(16, customized.messageSize(false))
        assertEquals(4, customized.messageCorners(true))
        assertEquals(80, customized.messageOpacity(true))
        assertEquals(20, customized.messageSize(true))
        assertEquals(initial, customized.withMessageStyle(outgoing = true) { MessageStyleOverrides() })
        assertEquals(MessageStyleOverrides(), customized.resetChatAppearance().outgoingStyle)
    }

    @Test fun systemThemeFollowsThePlatformWithoutReplacingTheStoredChoice() {
        val settings = AppearanceSettings(theme = AppTheme.System)
        assertEquals(AppTheme.Dark, settings.theme.resolve(systemDark = true))
        assertEquals(AppTheme.White, settings.theme.resolve(systemDark = false))
        assertEquals(AppTheme.System, settings.normalized().theme)
        assertEquals(AppTheme.White, AppTheme.White.resolve(systemDark = true))
        assertEquals(AppTheme.Dark, AppTheme.Dark.resolve(systemDark = false))
    }

    @Test fun whiteUsesTheSpecifiedSurfacesAndReadableForegrounds() {
        val white = personalizationColors(AppearanceSettings(theme = AppTheme.White))
        assertEquals(Color.White, white.base)
        assertEquals(Color(0xFFF5F6F8), white.panel)
        assertEquals(Color.White, white.raised)
        assertEquals(Color(0xFFE9EBEF), white.line)
        assertEquals(Color(0xFFF0F1F4), white.incoming)
        assertEquals(Color(0xFFE8EBFF), white.outgoing)
        assertEquals(Color(0xFF141519), white.text)
        assertEquals(Color(0xFF7C8CFF), white.active)
        assertEquals(Color.Black, white.mediaCanvas)
        for (foreground in listOf(white.text, white.secondary, white.accent, white.online)) {
            assertTrue(appearanceContrast(foreground, white.panel) >= 4.5f)
        }
        assertTrue(appearanceContrast(white.onAccent, white.accent) >= 4.5f)
    }

    @Test fun themeSwitchPreservesStoredCustomizationAndDarkDefaults() {
        val standard = AppearanceSettings()
        assertEquals(AppTheme.Dark, standard.theme)
        assertEquals(Color(0xFF070910), personalizationColors(standard).base)
        val dark = standard.copy(amoledBlack = true, appBackground = AppBackground.Amoled,
            customAccent = 0xFFE05263, wallpaper = ChatWallpaper(WallpaperKind.Black),
            composer = ComposerAppearance(opacity = 80))
        val white = dark.copy(theme = AppTheme.White).normalized()
        assertEquals(dark, white.copy(theme = AppTheme.Dark))
        assertEquals(Color.White, personalizationColors(white).base)
        assertEquals(Color.Black, personalizationColors(dark).base)
        assertEquals(Color(0xFFE05263), personalizationColors(white).active)
        assertEquals(AppTheme.Dark, white.resetPersonalization().theme)
    }

    @Test fun allNumericPreferencesAreBoundedAndNormalizationIsIdempotent() {
        val low = AppearanceSettings(distance = -1, hold = 0, zoom = -1, speed = 0, pullDistance = 0,
            sensitivity = 0, accent = -1, intensity = -1, typeScale = 0).normalized()
        assertEquals(listOf(20, 120, 0, 50, 48, 70, 0, 0, 85),
            listOf(low.distance, low.hold, low.zoom, low.speed, low.pullDistance, low.sensitivity, low.accent, low.intensity, low.typeScale))
        val high = AppearanceSettings(distance = 999, hold = 999, zoom = 999, speed = 999, pullDistance = 999,
            sensitivity = 999, accent = 999, intensity = 999, typeScale = 999).normalized()
        assertEquals(listOf(60, 400, 10, 150, 120, 140, AccentPalette.lastIndex, 100, 130),
            listOf(high.distance, high.hold, high.zoom, high.speed, high.pullDistance, high.sensitivity, high.accent, high.intensity, high.typeScale))
        assertEquals(high, high.normalized())
        assertEquals(AppearanceSettings(), AppearanceSettings().normalized())
    }
    @Test fun systemReducedMotionOverridesWithoutChangingStoredIntent() {
        val saved = AppearanceSettings(reducedMotion = false)
        val effective = saved.respectingSystemMotion(false)
        assertTrue(effective.reducedMotion)
        assertEquals(0, VectorMotionSpec.duration(180, effective))
        assertEquals(1f, VectorMotionSpec.surfaceScale(true, effective), 0f)
        assertFalse(saved.reducedMotion)
        assertFalse(saved.respectingSystemMotion(true).reducedMotion)
        assertTrue(saved.copy(reducedMotion = true).respectingSystemMotion(true).reducedMotion)
    }
    @Test fun moduleDistanceAndHoldSettingsDriveRecognitionIndependently() {
        for (distance in listOf(20, 28, 60)) for (hold in listOf(120, 180, 400)) {
            val settings = AppearanceSettings(distance = distance, hold = hold)
            val recognizer = VectorGestureRecognizer(GestureThresholds(settings.distance.toFloat(), 8f, 20f, 14f))
            recognizer.down(); recognizer.move(distance - .1f, 0f)
            assertEquals(VectorGestureState.Tracking, recognizer.state)
            recognizer.move(distance.toFloat(), 0f); recognizer.beginHold(1000, settings.hold.toLong())
            assertFalse(recognizer.activate(1000L + hold - 1))
            assertTrue(recognizer.activate(1000L + hold))
            assertEquals(VectorGestureDirection.Right, recognizer.release())
            assertNull(recognizer.release())
        }
    }
}
