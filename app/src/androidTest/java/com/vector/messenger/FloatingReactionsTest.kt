package com.vector.messenger

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.vector.core.MessageReaction
import com.vector.messenger.design.DefaultTheme
import com.vector.messenger.feature.AppearanceSettings
import com.vector.messenger.feature.FloatingReactions
import com.vector.messenger.feature.LocalAppearance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class FloatingReactionsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun tapUpdatesSelectionAndLastRemovalClearsStrip() {
        var reactions by mutableStateOf(listOf(MessageReaction("🔥", 1)))
        compose.setContent {
            DefaultTheme {
                FloatingReactions(reactions, outgoing = false, enabled = true) { emoji ->
                    assertEquals("🔥", emoji)
                    reactions = listOf(MessageReaction(emoji, 2, chosen = true))
                }
            }
        }
        compose.onNodeWithText("🔥").assertIsNotSelected().performClick()
        compose.onNodeWithText("🔥").assertIsSelected()
        compose.onNodeWithText("2").assertIsDisplayed()
        compose.runOnIdle { reactions = emptyList() }
        compose.waitForIdle()
        compose.onNodeWithText("🔥").assertDoesNotExist()
    }

    @Test fun narrowDisabledStripWrapsWithoutLosingCounts() {
        compose.setContent {
            CompositionLocalProvider(LocalAppearance provides AppearanceSettings(reducedMotion = true)) {
                DefaultTheme {
                    Box(Modifier.width(135.dp)) {
                        FloatingReactions(listOf("🔥", "👍", "👏").map { MessageReaction(it, 123) },
                            outgoing = true, enabled = false) { error("Disabled reaction was sent") }
                    }
                }
            }
        }
        val first = compose.onNodeWithText("🔥").assertIsNotEnabled().fetchSemanticsNode().boundsInRoot
        val last = compose.onNodeWithText("👏").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(last.top > first.top)
        compose.onAllNodesWithText("123", useUnmergedTree = true).assertCountEquals(3)
    }
}
