package com.vector.messenger

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.vector.messenger.design.*
import com.vector.messenger.feature.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class WhiteThemeUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun selectorRecolorsTheSameCompositionAndKeepsItsDraft() {
        val appearance = mutableStateOf(AppearanceSettings(reducedMotion = true))
        var canvas = Color.Unspecified
        var onSurface = Color.Unspecified
        var outgoing = Color.Unspecified
        compose.setContent {
            CompositionLocalProvider(LocalAppearance provides appearance.value) {
                DefaultTheme {
                    var draft by remember { mutableStateOf("") }
                    val colors = DefaultDesign.colors
                    val scheme = MaterialTheme.colorScheme
                    val bubble = messageBackground(outgoing = true)
                    SideEffect {
                        canvas = colors.base
                        onSurface = scheme.onSurface
                        outgoing = bubble
                    }
                    Column {
                        AppearanceThemeSelector(appearance.value.theme) { appearance.value = appearance.value.copy(theme = it) }
                        DefaultInput(draft, { draft = it }, "Draft")
                        Text(draft)
                    }
                }
            }
        }
        compose.onNodeWithText("Dark").assertIsSelected()
        compose.onNode(hasSetTextAction()).performTextInput("Keep this draft")
        compose.onNodeWithText("White").performClick().assertIsSelected()
        compose.runOnIdle {
            assertEquals(Color.White, canvas)
            assertEquals(Color(0xFF141519), onSurface)
            assertEquals(Color(0xFFE8EBFF), outgoing)
        }
        compose.onNode(hasSetTextAction()).assertTextContains("Keep this draft")
        compose.onNodeWithText("Dark").performClick().assertIsSelected()
        compose.runOnIdle { assertEquals(Color(0xFF090B12), canvas) }
        compose.onNode(hasSetTextAction()).assertTextContains("Keep this draft")
    }
}
