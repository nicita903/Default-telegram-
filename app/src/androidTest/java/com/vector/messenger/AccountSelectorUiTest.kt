package com.vector.messenger

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.vector.messenger.signal.signalAvailable
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class AccountSelectorUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun chooserRoutesToTelegramAndBackToSignal() {
        assumeTrue(signalAvailable)
        compose.onNodeWithContentDescription("Open navigation").performClick()
        compose.onNodeWithText("Add account").assertIsDisplayed().performClick()
        compose.onNodeWithText("Signal").assertIsDisplayed()
        compose.onNodeWithText("Telegram").performClick()
        compose.onNodeWithContentDescription("Close account").assertIsDisplayed()
        compose.onNodeWithText("Add account").performClick()
        compose.onNodeWithText("Signal").performClick()
        compose.onNodeWithContentDescription("Close Signal").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("Close account").performClick()
        compose.onNodeWithTag("chat_list").assertIsDisplayed()
    }

    @Test fun primaryWarningAndCountrySelectionCanBeCancelledWithoutSending() {
        assumeTrue(signalAvailable && InstrumentationRegistry.getInstrumentation().targetContext.packageName.endsWith(".accountuitest"))
        compose.onNodeWithContentDescription("Open navigation").performClick()
        compose.onNodeWithText("Add account").performClick()
        compose.onNodeWithText("Signal").performClick()
        compose.onNodeWithText("Use phone number").performScrollTo().performClick()
        compose.onNodeWithText("may unregister", substring = true).performScrollTo().assertIsDisplayed()
        compose.waitUntil(15000) { compose.onAllNodesWithTag("signal_country").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("signal_country").performScrollTo().performClick()
        compose.onNodeWithText("Country or calling code").performTextInput("+44")
        compose.onAllNodesWithText("+44", substring = true).filterToOne(hasClickAction() and hasText("United Kingdom", substring = true)).performClick()
        compose.onNodeWithText("Signal phone number").performTextInput("123")
        compose.onNodeWithText("Continue").performScrollTo().performClick()
        compose.onNodeWithText("Check the country and phone number.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Cancel registration").performScrollTo().performClick()
        compose.onNodeWithText("Show QR code").assertExists()
    }

    @Test fun isolatedLiveQrCanBeCancelled() {
        assumeTrue(signalAvailable && InstrumentationRegistry.getInstrumentation().targetContext.packageName.endsWith(".accountuitest"))
        compose.onNodeWithContentDescription("Open navigation").performClick()
        compose.onNodeWithText("Add account").performClick()
        compose.onNodeWithText("Signal").performClick()
        compose.onNodeWithText("Show QR code").performScrollTo().performClick()
        compose.waitUntil(30000) {
            compose.onAllNodesWithContentDescription("Signal linking QR code").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Signal linking QR code").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Cancel").performScrollTo().performClick()
        compose.onNodeWithText("Show QR code").assertExists()
        compose.onNodeWithContentDescription("Close Signal").performClick()
        compose.onNodeWithTag("chat_list").assertIsDisplayed()
    }
}
