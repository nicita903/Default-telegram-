package com.vector.messenger

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.semantics.SemanticsProperties
import com.vector.core.auth.*
import com.vector.messenger.design.DefaultTheme
import com.vector.messenger.feature.AuthenticationContent
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AuthenticationUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun phoneSubmissionIsNormalizedAndRetainedAfterFailureUntilStateAdvances() {
        var submitted: AuthAction? = null
        val state = mutableStateOf(AuthState(AuthStep.Phone))
        compose.setContent { DefaultTheme { AuthenticationContent(state.value, { submitted = it; state.value = state.value.copy(busy = true) }, {}, {}) } }
        compose.onNode(hasSetTextAction()).performTextInput("+1 (202) 555-0123")
        compose.onNodeWithText("Continue").performClick()
        compose.runOnIdle { assertTrue(submitted is AuthAction.Phone); assertTrue((submitted as AuthAction.Phone).value == "+12025550123") }
        // A disabled Compose text field drops its SetText action while the request is pending.
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText))
            .assertTextEquals("Your phone number", "+1 (202) 555-0123").assertIsNotEnabled()
        compose.runOnIdle { state.value = state.value.copy(busy = false, error = AuthFailure.Network.description) }
        compose.onNode(hasSetTextAction()).assertIsEnabled().assertTextEquals("Your phone number", "+1 (202) 555-0123")
        compose.onNodeWithText(AuthFailure.Network.description).assertIsDisplayed()
        compose.runOnIdle { state.value = AuthState(AuthStep.Code("Check Telegram", true, 5, "SMS"), resendSeconds = 5, stepRevision = 1) }
        compose.onNode(hasSetTextAction()).assertTextEquals("Verification code", "")
        compose.onNodeWithText("Check Telegram").assertIsDisplayed()
        compose.onNodeWithText("Request another code in 5s").assertIsNotEnabled()
    }
    @Test fun passwordIsMaskedAndClearedBeforeRequestCompletes() {
        var submitted = false
        compose.setContent { DefaultTheme { AuthenticationContent(AuthState(AuthStep.Password("sample hint")), { submitted = it is AuthAction.Password }, {}, {}) } }
        compose.onNode(hasSetTextAction()).performTextInput("fake test password")
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password)).assertExists()
        compose.onNodeWithText("Continue").performClick()
        compose.runOnIdle { assertTrue(submitted) }
        compose.onNode(hasSetTextAction()).assertTextEquals("Two-step verification", "")
    }
    @Test fun accountStateDoesNotReplaceTheChatInterfaceWithRealMessages() {
        compose.setContent { DefaultTheme { AuthenticationContent(AuthState(AuthStep.Ready), {}, {}, {}) } }
        compose.onNodeWithText("Signed in to Telegram").assertIsDisplayed()
        compose.onNodeWithText("Log out").performClick()
        compose.onNodeWithText("Log out of Telegram?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Signed in to Telegram").assertIsDisplayed()
    }

    @Test fun telegramDeliveryExplainsNoResendAndWaitsForNativeQrState() {
        val instruction = "Check the verified Telegram service chat on another device where you're already signed in."
        val state = mutableStateOf(AuthState(AuthStep.Code(instruction, false, deliveryType = AuthCodeDelivery.TelegramMessage)))
        var submitted: AuthAction? = null
        compose.setContent { DefaultTheme { AuthenticationContent(state.value, { submitted = it; state.value = state.value.copy(busy = true) }, {}, {}) } }
        compose.onNodeWithText(instruction).assertIsDisplayed()
        compose.onNodeWithText("Telegram hasn't offered another verification option.").assertIsDisplayed()
        compose.onNodeWithText("Request another code").assertDoesNotExist()
        compose.onNodeWithText("Sign in with a QR code").performClick()
        compose.runOnIdle { assertEquals(AuthAction.Qr, submitted); assertTrue(state.value.step is AuthStep.Code) }
        compose.onNodeWithText("Scan to sign in").assertDoesNotExist()
        compose.runOnIdle { state.value = AuthState(AuthStep.Qr("tg://login?token=synthetic-first"), stepRevision = 1) }
        compose.onNodeWithText("Scan to sign in").assertIsDisplayed()
        compose.runOnIdle { state.value = AuthState(AuthStep.Qr("tg://login?token=synthetic-refreshed"), stepRevision = 2) }
        compose.onNodeWithText("Scan to sign in").assertIsDisplayed()
        compose.onNodeWithText("Use a phone number instead").assertDoesNotExist()
    }

    @Test fun smsDeliveryCountdownAndRateLimitStayOnVerificationScreen() {
        val state = mutableStateOf(AuthState(AuthStep.Code("Enter the verification code sent by SMS.", true, 2, "phone call",
            AuthCodeDelivery.Sms, AuthCodeDelivery.Call), resendSeconds = 2))
        var action: AuthAction? = null
        compose.setContent { DefaultTheme { AuthenticationContent(state.value, { action = it }, {}, {}) } }
        compose.onNodeWithText("Enter the verification code sent by SMS.").assertIsDisplayed()
        compose.onNodeWithText("Request another code in 2s").assertIsNotEnabled()
        compose.runOnIdle { assertNull(action); state.value = state.value.copy(resendSeconds = 0) }
        compose.onNodeWithText("Request another code").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(AuthAction.Resend, action); state.value = state.value.copy(error = AuthFailure.RateLimited.description) }
        compose.onNodeWithText(AuthFailure.RateLimited.description).assertIsDisplayed()
        compose.onNode(hasSetTextAction() and hasText("Verification code")).assertExists()
    }
}
