package com.vector.messenger

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.vector.messenger.feature.*
import com.vector.messenger.notifications.NotificationPreferenceStore
import org.junit.Assert.*
import org.junit.Test

class AppearancePersistenceTest {
    @Test fun notificationPreviewChoiceSurvivesAppearanceUpdatesAndReopening() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "appearance_notification_restore_test"
        val context = object : ContextWrapper(target) {
            override fun getSharedPreferences(ignored: String, mode: Int) = target.getSharedPreferences(name, mode)
        }
        target.deleteSharedPreferences(name)
        try {
            val notifications = NotificationPreferenceStore(context)
            val appearance = AppearanceStore(context)
            for (hidden in listOf(true, false)) {
                notifications.update { it.copy(hideContent = hidden) }
                appearance.update { it.copy(appFont = if (hidden) TypefaceChoice.Inter else TypefaceChoice.Manrope) }
                appearance.flush()
                assertEquals(hidden, NotificationPreferenceStore(context).state.value.hideContent)
            }
        } finally { target.deleteSharedPreferences(name) }
    }

    @Test fun everyPreferenceSurvivesReopeningAndUpdatesImmediately() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "appearance_persistence_test"
        val context = object : ContextWrapper(target) {
            override fun getSharedPreferences(ignored: String, mode: Int) = target.getSharedPreferences(name, mode)
        }
        target.deleteSharedPreferences(name)
        try {
            val store = AppearanceStore(context)
            assertEquals(AppearanceSettings(), store.state.value)
            val expected = AppearanceSettings(modules = false, distance = 48, hold = 320, haptics = false,
                zoom = 8, speed = 125, pullSearch = false, pullDistance = 96, dismissSearch = false,
                fastSearch = false, sensitivity = 120, autoLock = false, lockVisible = false, elastic = false,
                appFont = TypefaceChoice.Inter, messageFont = TypefaceChoice.Rubik, messageWeight = 600,
                lineSpacing = 115, iconTone = IconTone.Accent, compact = false, accent = 2, intensity = 75, reducedMotion = true, typeScale = 115, theme = AppTheme.System)
            store.update { expected }
            assertEquals(expected, store.state.value)
            store.flush()
            // Barrier waits for queued apply() writes; subsequent construction uses the persisted file.
            assertTrue(context.getSharedPreferences("appearance_v2", Context.MODE_PRIVATE).edit().commit())
            val persisted = java.io.File(target.applicationInfo.dataDir, "shared_prefs/$name.xml").readText()
            assertTrue(persisted.contains("name=\"dismissSearch\" value=\"false\""))
            assertTrue(persisted.contains("name=\"typeScale\" value=\"115\""))
            val restored = AppearanceStore(context)
            assertEquals(expected, restored.state.value)
            restored.update { it.copy(speed = 0, distance = 999, accent = -1) }
            restored.flush()
            assertEquals(50, restored.state.value.speed)
            assertEquals(60, AppearanceStore(context).state.value.distance)
            assertEquals(0, AppearanceStore(context).state.value.accent)
            assertEquals(AppTheme.System, AppearanceStore(context).state.value.theme)
        } finally { target.deleteSharedPreferences(name) }
    }
    @Test fun legacyDesignAndThemeKeysAreIgnoredRatherThanApplied() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "appearance_migration_test"
        val context = object : ContextWrapper(target) {
            override fun getSharedPreferences(ignored: String, mode: Int) = target.getSharedPreferences(name, mode)
        }
        try {
            target.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().putInt("distance", 28).commit()
            assertTrue(AppearanceStore(context).state.value.dismissSearch)
            assertEquals(AppearanceSettings(), AppearanceStore(context).state.value)
            target.getSharedPreferences(name, Context.MODE_PRIVATE).edit().putString("appearance.theme", "invalid").commit()
            assertEquals(AppTheme.Dark, AppearanceStore(context).state.value.theme)
            // Files written by the removed three-design, light/dark builds must not resurrect them.
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
                .putString("interfaceDesign", "SoftConsole").putString("theme", "Light").commit()
            assertEquals(AppearanceSettings(), AppearanceStore(context).state.value)
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
                .putString("interfaceDesign", "TelegramGlass").putString("theme", "invalid").commit()
            assertEquals(AppearanceSettings(), AppearanceStore(context).state.value)
            // Removed glass controls: a stale value must neither load nor survive the next save.
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
                .putBoolean("glassEffects", false).putInt("glassOpacity", 40)
                .putBoolean("glassBorders", false).putBoolean("reducedTransparency", true).commit()
            assertEquals(AppearanceSettings(), AppearanceStore(context).state.value)
            AppearanceStore(context).also { it.update { it.copy(glassBlur = 1) }; it.flush() }
            assertTrue(context.getSharedPreferences("appearance_v2", Context.MODE_PRIVATE).edit().commit())
            val file = java.io.File(target.applicationInfo.dataDir, "shared_prefs/$name.xml").readText()
            for (removed in listOf("glassEffects", "glassOpacity", "glassBorders", "reducedTransparency"))
                assertFalse("$removed should be dropped", file.contains(removed))
            assertEquals(1, AppearanceStore(context).state.value.glassBlur)
        } finally { target.deleteSharedPreferences(name) }
    }

    @Test fun composerAndChatOverridesRoundTripAndInvalidOrdersRecover() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "interactive_appearance_persistence_test"
        val context = object : ContextWrapper(target) {
            override fun getSharedPreferences(ignored: String, mode: Int) = target.getSharedPreferences(name, mode)
        }
        target.deleteSharedPreferences(name)
        try {
            val store = AppearanceStore(context)
            val expected = AppearanceSettings(messageSp = 19, bubbleOpacity = 85, incomingBubble = 0xFFEEDDCC,
                incomingStyle = MessageStyleOverrides(1, 80, 18), outgoingStyle = MessageStyleOverrides(4, 95, 20),
                outgoingText = 0xFF112233, composer = ComposerAppearance(style = ComposerStyle.Message,
                    adaptiveOrder = DefaultComposerOrder.reversed(),
                    messageOrder = listOf(ComposerPart.Keyboard, ComposerPart.Emoji, ComposerPart.Action, ComposerPart.Attachment),
                    draftBelow = true, background = 0xFF123456, text = 0xFFFEDCBA, placeholder = 0xFF778899,
                    buttons = 0xFF998877, primary = 0xFF445566, send = 0xFFABCDEF, buttonSize = 2, radius = 16, opacity = 80,
                    attachmentColor = 0xFF123123, emojiColor = 0xFF789789, keyboardColor = 0xFFFED123))
            store.update { expected }
            assertEquals(expected, store.state.value)
            store.flush()
            assertEquals(expected, AppearanceStore(context).state.value)
            store.update { it.copy(composer = ComposerAppearance()) }
            store.flush()
            assertEquals(expected.copy(composer = ComposerAppearance()), AppearanceStore(context).state.value)
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().putString("composer.appearance",
                """{"style":"FutureStyle","adaptive":["Text","Text"],"message":["Unknown"]}""").commit()
            assertEquals(ComposerAppearance(), AppearanceStore(context).state.value.composer)
        } finally { target.deleteSharedPreferences(name) }
    }
}
