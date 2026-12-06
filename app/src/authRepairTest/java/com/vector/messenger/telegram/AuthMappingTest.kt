package com.vector.messenger.telegram

import com.vector.core.auth.*
import org.junit.Assert.*
import org.junit.Test

/** Synthetic JSON only; never creates a client or receives real verification codes. */
class AuthMappingTest {
    @Test fun requestsMatchPinnedTdlibSchemaAndPreserveInternationalNumber() {
        val phone = AuthAction.Phone("+1 (202) 555-0123").toRequest()
        assertEquals("setAuthenticationPhoneNumber", phone.getString("@type"))
        assertEquals("+12025550123", phone.getString("phone_number")); assertTrue(phone.isNull("settings"))
        assertEquals("checkAuthenticationCode", AuthAction.Code("synthetic").toRequest().getString("@type"))
        assertEquals("checkAuthenticationPassword", AuthAction.Password("synthetic").toRequest().getString("@type"))
        assertEquals("emailAddressAuthenticationCode", AuthAction.EmailCode("synthetic").toRequest().getJSONObject("code").getString("@type"))
        assertEquals("requestQrCodeAuthentication", AuthAction.Qr.toRequest().getString("@type"))
        assertEquals("resendAuthenticationCode", AuthAction.Resend.toRequest().getString("@type"))
    }
    @Test fun deliveryMethodsAndResendMetadataComeFromNativeCodeInfo() {
        val methods = mapOf("TelegramMessage" to "Telegram", "Sms" to "SMS", "SmsWord" to "word",
            "SmsPhrase" to "phrase", "Call" to "spoken", "MissedCall" to "missed", "FlashCall" to "phone number",
            "Fragment" to "Fragment", "FirebaseAndroid" to "cannot complete", "FirebaseIos" to "cannot complete")
        for ((method, instruction) in methods) {
            val info = request("authenticationCodeInfo", "phone_number" to "synthetic-private-number",
                "type" to request("authenticationCodeType$method", "url" to "synthetic-private-token"), "next_type" to request("authenticationCodeTypeCall"), "timeout" to 30)
            val step = mapAuthorization(request("authorizationStateWaitCode", "code_info" to info)) as AuthStep.Code
            assertTrue(step.delivery.contains(instruction)); assertFalse(step.delivery.contains("synthetic-private-number"))
            assertTrue(step.canResend); assertEquals(30, step.resendAfterSeconds); assertEquals("phone call", step.nextDelivery)
            assertEquals(AuthCodeDelivery.valueOf(method), step.deliveryType); assertEquals(AuthCodeDelivery.Call, step.nextDeliveryType)
            val diagnostic = codeDeliveryDiagnostic(step)
            assertEquals("delivery=$method nextDelivery=Call resendTimeoutSeconds=30", diagnostic)
            assertFalse(diagnostic.contains("synthetic-private"))
        }
        val noNext = mapAuthorization(request("authorizationStateWaitCode", "code_info" to request("authenticationCodeInfo",
            "type" to request("authenticationCodeTypeSms"), "next_type" to null, "timeout" to -1))) as AuthStep.Code
        assertFalse(noNext.canResend); assertEquals(0, noNext.resendAfterSeconds); assertNull(noNext.nextDeliveryType)
        assertTrue(codeDeliveryDiagnostic(noNext).contains("nextDelivery=none"))
    }
    @Test fun errorsRetainSafeCategoriesWithoutDisplayingRawMessages() {
        val cases = mapOf("PHONE_NUMBER_INVALID" to AuthFailure.InvalidPhone, "PHONE_NUMBER_BANNED" to AuthFailure.BannedPhone,
            "API_ID_INVALID" to AuthFailure.InvalidConfiguration, "API_ID_PUBLISHED_FLOOD" to AuthFailure.InvalidConfiguration,
            "PHONE_CODE_INVALID" to AuthFailure.InvalidCode, "PHONE_CODE_EXPIRED" to AuthFailure.CodeExpired,
            "PASSWORD_HASH_INVALID" to AuthFailure.InvalidPassword, "SESSION_PASSWORD_NEEDED" to AuthFailure.AdditionalVerification,
            "AUTH_TOKEN_EXPIRED" to AuthFailure.QrExpired, "AUTH_RESTART" to AuthFailure.RestartRequired,
            "UPDATE_APP_TO_LOGIN" to AuthFailure.UnsupportedMethod)
        for ((message, expected) in cases) {
            val failure = mapTdlibFailure(request("error", "code" to 400, "message" to "$message: synthetic-private-value"))
            assertEquals(expected, failure); assertFalse(failure.description.contains("synthetic-private-value"))
        }
        assertEquals(AuthFailure.Unavailable, mapTdlibFailure(request("error", "code" to 406, "message" to "PHONE_NUMBER_BANNED")))
        assertEquals(AuthFailure.Network, mapTdlibFailure(request("error", "code" to 500)))
        assertEquals(AuthFailure.RestartRequired, mapTdlibFailure(request("error", "code" to 500, "message" to "AUTH_RESTART")))
        assertEquals(AuthFailure.RateLimited, mapTdlibFailure(request("error", "code" to 429)))
        assertEquals(AuthFailure.RateLimited, mapTdlibFailure(request("error", "code" to 420, "message" to "FLOOD_WAIT_30")))
        assertEquals(AuthFailure.RateLimited, mapTdlibFailure(request("error", "code" to 400, "message" to "FLOOD_PREMIUM_WAIT_90")))
        assertEquals(AuthFailure.ResendUnavailable, mapTdlibFailure(request("error", "code" to 400, "message" to "Authentication code can't be resend")))
        assertEquals(AuthFailure.WrongStep, mapTdlibFailure(request("error", "code" to 400, "message" to "Call to requestQrCodeAuthentication unexpected")))
    }
    @Test fun initializationEmailPasswordQrAndRestorationStatesRemainUpdateDriven() {
        assertEquals(AuthStep.Starting, mapAuthorization(request("authorizationStateWaitTdlibParameters")))
        assertEquals(AuthStep.Phone, mapAuthorization(request("authorizationStateWaitPhoneNumber")))
        assertEquals(AuthStep.Email, mapAuthorization(request("authorizationStateWaitEmailAddress")))
        assertTrue(mapAuthorization(request("authorizationStateWaitEmailCode")) is AuthStep.EmailCode)
        assertTrue(mapAuthorization(request("authorizationStateWaitPassword")) is AuthStep.Password)
        assertTrue(mapAuthorization(request("authorizationStateWaitOtherDeviceConfirmation", "link" to "tg://login?token=synthetic")) is AuthStep.Qr)
        assertTrue(mapAuthorization(request("authorizationStateWaitOtherDeviceConfirmation", "link" to "https://example.invalid")) is AuthStep.Unsupported)
        assertEquals(AuthStep.Ready, mapAuthorization(request("authorizationStateReady")))
    }

    @Test fun unknownMethodsCannotLeakNativeValuesOrInventSmsFallback() {
        val step = mapAuthorization(request("authorizationStateWaitCode", "code_info" to request("authenticationCodeInfo",
            "phone_number" to "private-phone", "type" to request("private-native-value"),
            "next_type" to request("private-next-value"), "timeout" to 100_000))) as AuthStep.Code
        assertEquals(AuthCodeDelivery.Unknown, step.deliveryType); assertEquals(AuthCodeDelivery.Unknown, step.nextDeliveryType)
        assertEquals(100_000, step.resendAfterSeconds)
        assertEquals("delivery=Unknown nextDelivery=Unknown resendTimeoutSeconds=100000", codeDeliveryDiagnostic(step))
        assertFalse(step.delivery.contains("private-")); assertNotEquals("SMS", step.nextDelivery)
    }

    @Test fun telegramMessageInstructionNamesVerifiedServiceChatAndQrRotationComesFromUpdates() {
        val code = mapAuthorization(request("authorizationStateWaitCode", "code_info" to request("authenticationCodeInfo",
            "type" to request("authenticationCodeTypeTelegramMessage"), "next_type" to null))) as AuthStep.Code
        assertEquals("Check the verified Telegram service chat on another device where you're already signed in.", code.delivery)
        assertTrue(code.accepts(AuthAction.Qr))
        val first = mapAuthorization(request("authorizationStateWaitOtherDeviceConfirmation", "link" to "tg://login?token=synthetic-first")) as AuthStep.Qr
        val refreshed = mapAuthorization(request("authorizationStateWaitOtherDeviceConfirmation", "link" to "tg://login?token=synthetic-refreshed")) as AuthStep.Qr
        assertNotEquals(first.link, refreshed.link); assertFalse(refreshed.canStartQr())
        assertFalse(refreshed.accepts(AuthAction.Phone("+12025550123")))
    }
}
