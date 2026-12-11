package com.vector.messenger

import android.view.KeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.vector.messenger.design.DefaultTheme
import com.vector.messenger.navigation.AppModule
import com.vector.messenger.navigation.VectorModuleMenu
import org.junit.Rule
import org.junit.Test
import org.junit.Before

class UnifiedSettingsUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Before fun waitForMainWindow() {
        compose.runOnUiThread { compose.activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        compose.waitUntil(15_000) {
            runCatching { compose.onNodeWithContentDescription("Open navigation").fetchSemanticsNode() }.isSuccess
        }
    }

    @Test fun settingsBackRestoresTheMenuAndKeepsTheActiveModule() {
        compose.onNodeWithContentDescription("Open navigation").performClick()
        compose.onNodeWithText("Music").performClick()
        compose.onNodeWithText("Albums").performClick()
        compose.onNodeWithContentDescription("Open navigation").performClick()
        compose.onNodeWithText("Settings").assertDoesNotExist()
        compose.onNodeWithText("Ghost Mode").assertDoesNotExist()
        val storage = compose.onNodeWithTag("menu_settings_storage")
        storage.performScrollTo()
        val menu = compose.onNodeWithTag("module_menu")
        val before = menu.scrollPosition()
        storage.performClick()
        compose.onNodeWithText("Manage cache").assertIsDisplayed()
        compose.onNodeWithText("Manage cache").performClick()
        systemBack()
        compose.onNodeWithText("Manage cache").assertIsDisplayed()
        systemBack()
        storage.assertIsDisplayed()
        val restored = menu.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        org.junit.Assert.assertEquals(before.coerceAtMost(restored.maxValue()), restored.value(), 1f)
        compose.onNode(hasText("Music") and isSelected()).assertIsDisplayed()
        compose.onNodeWithContentDescription("Close navigation").performScrollTo().performClick()
        compose.onNodeWithTag("music_section:Albums").assertIsDisplayed()
    }

    @Test fun androidBackReturnsDirectlyToTheMenuFromSuccessiveCategories() {
        compose.onNodeWithContentDescription("Open navigation").performClick()
        for ((section, content) in listOf("sounds" to "Message sounds", "privacy" to "Ghost Mode")) {
            compose.onNodeWithTag("menu_settings_$section").performScrollTo().performClick()
            compose.onNodeWithText(content).assertIsDisplayed()
            systemBack()
            compose.onNodeWithTag("module_menu").assertIsDisplayed()
        }
    }

    private fun systemBack() {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()
    }

    @Test fun settingsSearchOpensTheRelocatedControl() {
        compose.onNodeWithContentDescription("Open navigation").performClick()
        compose.onNodeWithText("Search").performClick()
        compose.onNodeWithContentDescription("Search settings").performClick()
        compose.onNodeWithText("Search settings…").performTextInput("ringback")
        compose.onNodeWithText("Call sound effects").performClick()
        compose.onNodeWithText("Ringtone volume").assertIsDisplayed()
    }
}

class UnifiedMenuScrollingTest {
    @get:Rule val compose = createComposeRule()

    @Test fun panelSlidesInFromTheLeftAndClosesToTheLeft() {
        val open = mutableStateOf(false)
        compose.setContent {
            DefaultTheme {
                VectorModuleMenu(open.value, AppModule.Chats, { open.value = false }, {})
            }
        }
        val panel = compose.onNodeWithTag("module_menu_panel")
        val screenWidth = compose.onRoot().fetchSemanticsNode().boundsInRoot.width
        compose.mainClock.autoAdvance = false
        try {
            compose.runOnIdle { open.value = true }
            compose.mainClock.advanceTimeBy(96)
            org.junit.Assert.assertTrue(panel.fetchSemanticsNode().boundsInRoot.right in 1f..<screenWidth)
            compose.mainClock.advanceTimeBy(500)
            org.junit.Assert.assertEquals(screenWidth, panel.fetchSemanticsNode().boundsInRoot.right, 1f)

            compose.runOnIdle { open.value = false }
            compose.mainClock.advanceTimeBy(96)
            org.junit.Assert.assertTrue(panel.fetchSemanticsNode().boundsInRoot.right in 1f..<screenWidth)
            compose.mainClock.advanceTimeBy(500)
            panel.assertDoesNotExist()
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun smallViewportRestoresScrolledTilesAfterClosing() {
        val open = mutableStateOf(true)
        var destination: String? = null
        compose.setContent {
            DefaultTheme {
                Box(Modifier.fillMaxWidth().height(440.dp)) {
                    VectorModuleMenu(open.value, AppModule.Downloads, { open.value = false }, {},
                        onSettings = { destination = it; open.value = false })
                }
            }
        }
        val storage = compose.onNodeWithTag("menu_settings_storage")
        storage.assertIsNotDisplayed()
        compose.onNodeWithTag("module_menu").performTouchInput { swipeUp() }
        storage.performScrollTo().assertIsDisplayed()
        val menu = compose.onNodeWithTag("module_menu")
        val position = menu.scrollPosition()
        org.junit.Assert.assertTrue(position > 0f)
        storage.performClick()
        compose.runOnIdle {
            org.junit.Assert.assertEquals("storage", destination)
            open.value = true
        }
        storage.assertIsDisplayed()
        org.junit.Assert.assertEquals(position, menu.scrollPosition(), 1f)
    }
}

private fun SemanticsNodeInteraction.scrollPosition() =
    fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
