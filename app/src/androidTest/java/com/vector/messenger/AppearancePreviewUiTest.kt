package com.vector.messenger

import android.content.res.Configuration
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.vector.messenger.design.DefaultTheme
import com.vector.messenger.design.DefaultDesign
import com.vector.messenger.feature.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AppearancePreviewUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun bothInputStylesAreSelectableAndKeepTheirOwnOrder() {
        var appearance by mutableStateOf(AppearanceSettings(reducedMotion = true,
            composer = ComposerAppearance(adaptiveOrder = DefaultComposerOrder.reversed())))
        compose.setContent {
            CompositionLocalProvider(LocalAppearance provides appearance) {
                DefaultTheme {
                    Column {
                        AppearanceInputStyleSelector(appearance.composer.style) {
                            appearance = appearance.copy(composer = appearance.composer.copy(style = it))
                        }
                        ComposerAppearancePreview(appearance, null, "", false, {}, {})
                    }
                }
            }
        }
        compose.onNodeWithText("Adaptive Composer").assertIsSelected()
        compose.onNodeWithTag("appearance_composer_Keyboard").assertDoesNotExist()
        compose.onNodeWithText("Message Composer").performClick().assertIsSelected()
        compose.onNodeWithTag("appearance_composer_Keyboard").assertIsDisplayed()
        compose.runOnIdle { assertEquals(DefaultMessageComposerOrder, appearance.composer.order) }
        compose.onNodeWithText("Adaptive Composer").performClick().assertIsSelected()
        compose.runOnIdle { assertEquals(DefaultComposerOrder.reversed(), appearance.composer.order) }
    }

    @Test fun systemThemeRespondsToNightModeWithoutReplacingCompositionState() {
        var systemDark by mutableStateOf(false)
        var canvas = Color.Unspecified
        val initialIdentity = Any()
        var mountedIdentity: Any? = null
        compose.setContent {
            val current = LocalConfiguration.current
            val configuration = remember(current, systemDark) {
                Configuration(current).apply {
                    uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                        if (systemDark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
                }
            }
            CompositionLocalProvider(LocalAppearance provides AppearanceSettings(theme = AppTheme.System),
                LocalConfiguration provides configuration) {
                DefaultTheme {
                    val identity = remember { if (systemDark) Any() else initialIdentity }
                    val background = DefaultDesign.colors.base
                    SideEffect { canvas = background; mountedIdentity = identity }
                }
            }
        }
        compose.runOnIdle {
            assertEquals(Color.White, canvas)
            systemDark = true
        }
        compose.runOnIdle {
            assertEquals(Color(0xFF070910), canvas)
            assertSame(initialIdentity, mountedIdentity)
        }
    }

    @Test fun conversationTargetsRemainDistinctAcrossThemeChanges() {
        var appearance by mutableStateOf(AppearanceSettings(reducedMotion = true))
        var selected by mutableStateOf<AppearanceTarget?>(null)
        compose.setContent {
            CompositionLocalProvider(LocalAppearance provides appearance) {
                DefaultTheme {
                    AppearancePreview(appearance.wallpaper, selected = selected) { selected = it }
                }
            }
        }
        for (theme in listOf(AppTheme.Dark, AppTheme.White)) {
            compose.runOnIdle { appearance = appearance.copy(theme = theme) }
            for (target in listOf(AppearanceTarget.Incoming, AppearanceTarget.Outgoing, AppearanceTarget.IncomingText,
                AppearanceTarget.OutgoingText, AppearanceTarget.Background)) {
                val node = compose.onNodeWithContentDescription("Customize ${target.label.lowercase()}", useUnmergedTree = true)
                node.performSemanticsAction(SemanticsActions.OnClick).assertIsSelected()
            }
            compose.onNodeWithText("10:41", useUnmergedTree = true).performTouchInput { click() }
            compose.onNodeWithContentDescription("Customize incoming message", useUnmergedTree = true).assertIsSelected()
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun aTapSelectsAHoldReordersAndASwipeScrolls() {
        var appearance by mutableStateOf(AppearanceSettings(reducedMotion = true, composer = ComposerAppearance(style = ComposerStyle.Message)))
        var selections = 0
        var reorderCount = 0
        var scrollOffset: () -> Int = { 0 }
        compose.setContent {
            CompositionLocalProvider(LocalAppearance provides appearance) {
                DefaultTheme {
                    val scroll = rememberScrollState()
                    SideEffect { scrollOffset = { scroll.value } }
                    Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
                        ComposerAppearancePreview(appearance, null, "", false, onOrderChange = { order ->
                            reorderCount++
                            appearance = appearance.copy(composer = appearance.composer.withOrder(order))
                        }, onSelect = { selections++ })
                        Spacer(Modifier.height(1600.dp))
                    }
                }
            }
        }
        val attachment = compose.onNodeWithTag("appearance_composer_Attachment", useUnmergedTree = true)
        attachment.performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, selections) }
        attachment.performTouchInput { down(center) }
        compose.waitUntil(3_000) {
            attachment.fetchSemanticsNode().config.getOrElse(SemanticsProperties.StateDescription) { "" } == "Rearranging"
        }
        attachment.performTouchInput {
            moveBy(Offset(width * 1.25f, 0f))
            up()
        }
        compose.runOnIdle {
            assertEquals(1, reorderCount)
            assertEquals(1, selections)
            assertNotEquals(DefaultMessageComposerOrder, appearance.composer.order)
        }
        attachment.performTouchInput { swipeUp(durationMillis = 180) }
        compose.runOnIdle {
            assertTrue(scrollOffset() > 0)
            assertEquals(1, reorderCount)
            assertEquals(1, selections)
        }
    }
}
