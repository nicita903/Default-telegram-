package com.vector.messenger

import com.vector.messenger.feature.SettingsRoutes
import com.vector.messenger.feature.searchSettings
import com.vector.messenger.navigation.AppModule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedSettingsTest {
    @Test fun menuContainsFourModulesAndSixCategories() {
        assertEquals(listOf(AppModule.Chats, AppModule.Contacts, AppModule.Music, AppModule.Downloads), AppModule.primary)
        assertEquals(listOf("Appearance", "Privacy", "Sounds", "Alerts", "Devices", "Storage"),
            SettingsRoutes.menuCategories.map { SettingsRoutes.title(it) })
    }

    @Test fun oldRoutesResolveToAuthoritativeControls() {
        val cases = listOf(
            Triple("motion", "haptic", "appearance?focus=haptic"),
            Triple("calling", "call_effects", "sounds?focus=call_effects"),
            Triple("calling", "full_screen", "notifications?focus=full_screen"),
            Triple("calling", "", "privacy?focus="),
            Triple("messaging", "video_autoplay", "storage?focus=video_autoplay"),
            Triple("tg_downloads", "", "storage?focus=tg_downloads"),
            Triple("tg_notifications_groups", "", "notifications?focus=tg_notifications_groups"),
            Triple("tg_antidelete", "", "privacy?focus=tg_antidelete")
        )
        cases.forEach { (old, focus, destination) ->
            assertEquals("settings/category/$destination", SettingsRoutes.category(old, focus))
        }
    }

    @Test fun searchIndexesMovedPreferencesOnceAndPreservesFocus() {
        val all = searchSettings("")
        assertEquals(all.size, all.map { it.destination }.distinct().size)
        assertTrue(searchSettings("download roaming").any { it.destination == SettingsRoutes.category("storage", "tg_downloads") })
        assertEquals("settings/category/appearance?focus=haptic", searchSettings("touch vibration").single().destination)
        assertEquals("settings/category/tg_privacy_p2p?focus=tg_privacy_p2p", searchSettings("direct relay").single().destination)
        assertEquals("settings/category/sounds?focus=call_effects", searchSettings("ringback").single().destination)
        assertTrue(searchSettings("missing preference 0817").isEmpty())
    }
}
