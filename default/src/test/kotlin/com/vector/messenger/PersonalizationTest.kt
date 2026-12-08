package com.vector.messenger

import com.vector.messenger.feature.*
import com.vector.core.identity.*
import org.junit.Assert.*
import org.junit.Test
import androidx.compose.ui.graphics.Color
import com.vector.messenger.design.*

class PersonalizationTest {
    @Test fun malformedComposerLayoutsCannotRemoveOrDuplicateRequiredControls() {
        val valid = DefaultComposerOrder.reversed()
        assertEquals(valid, validComposerOrder(valid))
        assertEquals(DefaultComposerOrder, validComposerOrder(listOf(ComposerPart.Text)))
        assertEquals(DefaultComposerOrder, validComposerOrder(listOf(ComposerPart.Text, ComposerPart.Text, ComposerPart.Emoji, ComposerPart.Action)))
        assertEquals(DefaultComposerOrder, validComposerOrder(emptyList()))
        // Saved semantic names remain meaningful regardless of their positions.
        assertEquals(valid, valid.map { ComposerPart.valueOf(it.name) })
    }
    @Test fun composerStylesRetainIndependentLayoutsAndSafeDefaults() {
        val adaptive = DefaultComposerOrder.reversed()
        val message = listOf(ComposerPart.Keyboard, ComposerPart.Emoji, ComposerPart.Action, ComposerPart.Attachment)
        val first = ComposerAppearance().withOrder(adaptive)
        val second = first.copy(style = ComposerStyle.Message).withOrder(message)
        assertEquals(adaptive, second.copy(style = ComposerStyle.Adaptive).order)
        assertEquals(message, second.order)
        assertEquals(ComposerStyle.Adaptive, ComposerAppearance().style)
        assertEquals(DefaultComposerOrder, ComposerAppearance().order)
        assertNull(ComposerAppearance().radius)
        assertNull(ComposerAppearance().background)
    }
    @Test fun sectionResetsPreserveOtherSectionAndAccountOverrides() {
        val composer = ComposerAppearance(style = ComposerStyle.Message, send = 0xFFABCDEF, draftBelow = true)
        val a = AppearanceSettings(composer = composer, outgoingBubble = 0xFF998877, messageSp = 20,
            customAccent = 0xFF112233, hold = 350, wallpaper = ChatWallpaper(WallpaperKind.Dots),
            chatWallpapers = mapOf("qualified" to ChatWallpaper(WallpaperKind.Black)))
        val chatReset = a.resetChatAppearance()
        assertEquals(composer, chatReset.composer)
        assertEquals(a.customAccent, chatReset.customAccent)
        assertEquals(a.chatWallpapers, chatReset.chatWallpapers)
        assertEquals(a.hold, chatReset.hold)
        assertNull(chatReset.outgoingBubble)
        assertNull(chatReset.messageSp)
        assertEquals(ChatWallpaper(), chatReset.wallpaper)
        val inputReset = a.copy(composer = ComposerAppearance())
        assertEquals(a.wallpaper, inputReset.wallpaper)
        assertEquals(a.outgoingBubble, inputReset.outgoingBubble)
        assertEquals(a.messageSp, inputReset.messageSp)
    }
    @Test fun malformedCustomizationIsBoundedWithoutChangingDefaultOverrides() {
        val normalized = AppearanceSettings(messageSp = 100, bubbleOpacity = -1,
            composer = ComposerAppearance(buttonSize = 100, radius = -1, opacity = -10, text = 0x123456)).normalized()
        assertEquals(20, normalized.messageSp)
        assertEquals(75, normalized.bubbleOpacity)
        assertEquals(2, normalized.composer.buttonSize)
        assertEquals(6, normalized.composer.radius)
        assertEquals(70, normalized.composer.opacity)
        assertEquals(0xFF123456, normalized.composer.text)
        assertEquals(AppearanceSettings(), AppearanceSettings().normalized())
    }
    @Test fun customAndPresetControlColorsKeepReadableContrastOnLightAndDarkSurfaces() {
        val colors = AccentPalette.map { Color(it.argb) } + listOf(Color.Black, Color.White, Color(0xFF101010), Color(0xFFEEEEEE), Color(0xFF777777))
        listOf(Color.Black, Color(0xFF121316), Color(0xFF161C2E), Color.White, Color(0xFF777777)).forEach { background ->
            colors.forEach { color ->
                val accent = accentForSurface(color, background)
                assertTrue("Unreadable control accent", appearanceContrast(accent, background) >= 4.5f)
                assertTrue(maxOf(appearanceContrast(Color.Black, accent), appearanceContrast(Color.White, accent)) >= 4.5f)
            }
        }
    }
    @Test fun consoleMigrationRetainsUnrelatedPreferencesAndLegacyColors() {
        val old = AppearanceSettings(interfaceStyle = InterfaceStyle.Console, accent = 2, hold = 320, distance = 48,
            amoledBlack = true, glassBlur = 1, modules = false)
        val migrated = old.normalized()
        assertEquals(InterfaceStyle.Standard, migrated.interfaceStyle)
        assertEquals(2, migrated.accent)
        assertEquals(0xFF48E3C0, AccentPalette[migrated.accent].argb)
        assertEquals(320, migrated.hold)
        assertEquals(48, migrated.distance)
        assertTrue(migrated.amoledBlack)
        assertFalse(migrated.modules)
        assertEquals(1, migrated.glassBlur)
    }
    @Test fun qualifiedOverrideDoesNotLeakAcrossAccountsOrProviders() {
        fun key(provider: String, account: String) = CoreIdentityCodec.encode(CoreChatId(AccountId(ProviderId(provider), account), "42"))
        val first = key("telegram", "100")
        val override = ChatWallpaper(WallpaperKind.Dots)
        val global = ChatWallpaper(WallpaperKind.Gradient)
        val settings = AppearanceSettings(wallpaper = global, chatWallpapers = mapOf(first to override))
        assertEquals(override, settings.wallpaperFor(first))
        assertEquals(global, settings.wallpaperFor(key("telegram", "200")))
        assertEquals(global, settings.wallpaperFor(key("other", "100")))
        assertEquals(global, settings.wallpaperFor(null))
        assertEquals(global, settings.copy(chatWallpapers = emptyMap()).wallpaperFor(first))
    }
    @Test fun resetPreservesPerChatWallpaperAndNavigationConfiguration() {
        val existing = AppearanceSettings(accent = 9, customAccent = 0xFF135791, wallpaper = ChatWallpaper(WallpaperKind.Image, image = "wall_1234.jpg"),
            chatWallpapers = mapOf("qualified-chat" to ChatWallpaper(WallpaperKind.Black)), modules = false, hold = 320, distance = 48,
            pullDistance = 96, autoLock = false, sensitivity = 85)
        val reset = existing.resetPersonalization()
        assertEquals(existing.chatWallpapers, reset.chatWallpapers)
        assertEquals(existing.hold, reset.hold)
        assertEquals(existing.distance, reset.distance)
        assertEquals(existing.modules, reset.modules)
        assertEquals(existing.pullDistance, reset.pullDistance)
        assertEquals(existing.autoLock, reset.autoLock)
        assertEquals(existing.sensitivity, reset.sensitivity)
        assertEquals(ChatWallpaper(), reset.wallpaper)
        assertNull(reset.customAccent)
        assertEquals(0, reset.accent)
    }
    @Test fun invalidWallpaperCannotEscapeAppOwnedDirectory() {
        assertNull(ChatWallpaper(image = "../accounts/database").normalized().image)
        assertNull(ChatWallpaper(image = "wall_1234.jpg/../../file").normalized().image)
        assertEquals("wall_1234.jpg", ChatWallpaper(image = "wall_1234.jpg").normalized().image)
        val normalized = ChatWallpaper(dim = 300, blur = 100).normalized()
        assertEquals(90, normalized.dim)
        assertEquals(16, normalized.blur)
    }
    @Test fun paletteAndCustomAccentsSurviveNormalization() {
        AccentPalette.indices.forEach { index -> assertEquals(index, AppearanceSettings(accent = index).normalized().accent) }
        assertEquals(0xFF7C8CFF, AccentPalette.first().argb)
        assertEquals(0xFF112233, AppearanceSettings(customAccent = 0x112233).normalized().customAccent)
    }
    @Test fun systemReducedMotionDoesNotOverwritePreference() {
        val saved = AppearanceSettings(reducedMotion = false, intensity = 100)
        assertTrue(saved.respectingSystemMotion(false).reducedMotion)
        assertFalse(saved.reducedMotion)
        assertFalse(saved.respectingSystemMotion(true).reducedMotion)
    }
}
