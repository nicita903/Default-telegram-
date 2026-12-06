package com.vector.messenger.telegram

import com.vector.core.auth.*
import org.json.JSONArray
import org.json.JSONObject

internal fun request(type: String, vararg fields: Pair<String, Any?>) = JSONObject().put("@type", type).apply {
    fields.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) }
}

internal fun AuthAction.toRequest(): JSONObject = when (this) {
    is AuthAction.Phone -> request("setAuthenticationPhoneNumber", "phone_number" to normalizePhoneNumber(value), "settings" to null)
    is AuthAction.Code -> request("checkAuthenticationCode", "code" to value)
    is AuthAction.Password -> request("checkAuthenticationPassword", "password" to value)
    is AuthAction.Email -> request("setAuthenticationEmailAddress", "email_address" to value)
    is AuthAction.EmailCode -> request("checkAuthenticationEmailCode", "code" to request("emailAddressAuthenticationCode", "code" to value))
    AuthAction.Qr -> request("requestQrCodeAuthentication", "other_user_ids" to JSONArray())
    AuthAction.Resend -> request("resendAuthenticationCode", "reason" to null)
    AuthAction.Logout -> request("logOut")
}

internal fun mapAuthorization(json: JSONObject): AuthStep = when (json.optString("@type")) {
    "authorizationStateWaitTdlibParameters" -> AuthStep.Starting
    "authorizationStateWaitPhoneNumber" -> AuthStep.Phone
    "authorizationStateWaitCode" -> {
        val info = json.optJSONObject("code_info")
        val type = mapCodeDelivery(info?.optJSONObject("type"))
        val delivery = when (type) {
            AuthCodeDelivery.TelegramMessage -> "Check the verified Telegram service chat on another device where you're already signed in."
            AuthCodeDelivery.Sms -> "Enter the verification code sent by SMS."
            AuthCodeDelivery.SmsWord -> "Enter the verification word sent by SMS."
            AuthCodeDelivery.SmsPhrase -> "Enter the verification phrase sent by SMS."
            AuthCodeDelivery.Call -> "Enter the verification code spoken in Telegram's phone call."
            AuthCodeDelivery.MissedCall -> "Enter the requested final digits of the number from Telegram's missed call."
            AuthCodeDelivery.FlashCall -> "Enter the phone number from Telegram's verification call."
            AuthCodeDelivery.Fragment -> "Retrieve your code from Fragment using your authorized wallet."
            AuthCodeDelivery.FirebaseAndroid, AuthCodeDelivery.FirebaseIos -> "Telegram selected device verification that this build cannot complete. Request another method when available or use an official Telegram application."
            AuthCodeDelivery.Unknown -> "Telegram selected a verification method this build does not recognize. No SMS fallback is available unless Telegram offers it."
        }
        val next = info?.optJSONObject("next_type")
        val nextType = next?.let(::mapCodeDelivery)
        AuthStep.Code(delivery, next != null, info?.optInt("timeout")?.coerceAtLeast(0) ?: 0,
            nextType?.let(::codeDeliveryLabel), type, nextType)
    }
    "authorizationStateWaitPassword" -> AuthStep.Password(json.optString("password_hint").take(256))
    "authorizationStateWaitOtherDeviceConfirmation" -> {
        val link = json.optString("link")
        if (link.startsWith("tg://login?token=") && link.length <= 4096) AuthStep.Qr(link)
        else AuthStep.Unsupported("Telegram returned an unsupported QR login link.")
    }
    "authorizationStateWaitEmailAddress" -> AuthStep.Email
    "authorizationStateWaitEmailCode" -> AuthStep.EmailCode(json.optJSONObject("code_info")?.optString("email_address_pattern").orEmpty().take(256))
    "authorizationStateReady" -> AuthStep.Ready
    "authorizationStateLoggingOut", "authorizationStateClosing" -> AuthStep.LoggingOut
    "authorizationStateClosed" -> AuthStep.Closed
    "authorizationStateWaitRegistration" -> AuthStep.Unsupported("Create your account using an official Telegram application, then sign in here. Registration is not implemented in this phase.")
    "authorizationStateWaitPremiumPurchase" -> AuthStep.Unsupported("Telegram requires a purchase to complete this login. Use an official Telegram application for the required purchase; this client cannot bypass it.")
    else -> AuthStep.Unsupported("This authentication step is not supported by this build. Use an official Telegram client or update the integration.")
}

private fun mapCodeDelivery(json: JSONObject?): AuthCodeDelivery =
    AuthCodeDelivery.entries.firstOrNull { it != AuthCodeDelivery.Unknown && "authenticationCodeType${it.name}" == json?.optString("@type") }
        ?: AuthCodeDelivery.Unknown

private fun codeDeliveryLabel(type: AuthCodeDelivery): String = when (type) {
    AuthCodeDelivery.TelegramMessage -> "Telegram message"
    AuthCodeDelivery.Sms -> "SMS"
    AuthCodeDelivery.SmsWord -> "SMS word"
    AuthCodeDelivery.SmsPhrase -> "SMS phrase"
    AuthCodeDelivery.Call -> "phone call"
    AuthCodeDelivery.MissedCall -> "missed call"
    AuthCodeDelivery.FlashCall -> "flash call"
    AuthCodeDelivery.Fragment -> "Fragment"
    AuthCodeDelivery.FirebaseAndroid, AuthCodeDelivery.FirebaseIos -> "device verification (unsupported in this build)"
    AuthCodeDelivery.Unknown -> "an unrecognized verification method"
}

/** Fixed enum labels only; never interpolate raw code_info or its delivery-specific fields. */
internal fun codeDeliveryDiagnostic(step: AuthStep.Code): String =
    "delivery=${step.deliveryType.name} nextDelivery=${step.nextDeliveryType?.name ?: "none"} resendTimeoutSeconds=${step.resendAfterSeconds}"

/** Never show arbitrary TDLib text. In particular, code 406 must not have its message processed. */
internal fun mapTdlibFailure(json: JSONObject): AuthFailure {
    val code = json.optInt("code")
    if (code == 406) return AuthFailure.Unavailable
    if (code == 429) return AuthFailure.RateLimited
    val message = json.optString("message")
    if (message == "Authentication code can't be resend") return AuthFailure.ResendUnavailable
    if (message in setOf("Call to requestQrCodeAuthentication unexpected", "Call to setAuthenticationPhoneNumber unexpected",
            "Call to resendAuthenticationCode unexpected")) return AuthFailure.WrongStep
    val token = message.substringBefore(':').substringBefore(' ')
    if (token.matches(Regex("FLOOD_(PREMIUM_)?WAIT_[0-9]+"))) return AuthFailure.RateLimited
    return when (token) {
        "PHONE_NUMBER_INVALID" -> AuthFailure.InvalidPhone
        "PHONE_NUMBER_BANNED" -> AuthFailure.BannedPhone
        "API_ID_INVALID", "API_ID_PUBLISHED_FLOOD", "API_HASH_INVALID" -> AuthFailure.InvalidConfiguration
        "PHONE_CODE_INVALID", "PHONE_CODE_EMPTY", "EMAIL_CODE_INVALID", "EMAIL_CODE_EMPTY" -> AuthFailure.InvalidCode
        "PHONE_CODE_EXPIRED", "PHONE_CODE_HASH_INVALID", "EMAIL_CODE_EXPIRED" -> AuthFailure.CodeExpired
        "AUTH_TOKEN_EXPIRED" -> AuthFailure.QrExpired
        "PASSWORD_HASH_INVALID", "PASSWORD_TOO_FRESH" -> AuthFailure.InvalidPassword
        "FLOOD_WAIT", "FLOOD_PREMIUM_WAIT", "PHONE_NUMBER_FLOOD", "PHONE_PASSWORD_FLOOD" -> AuthFailure.RateLimited
        "UPDATE_APP_TO_LOGIN", "PHONE_NUMBER_APP_SIGNUP_FORBIDDEN" -> AuthFailure.UnsupportedMethod
        "AUTH_RESTART" -> AuthFailure.RestartRequired
        "SESSION_PASSWORD_NEEDED", "EMAIL_ADDRESS_REQUIRED" -> AuthFailure.AdditionalVerification
        else -> if (code >= 500 || code == 0) AuthFailure.Network else AuthFailure.Unavailable
    }
}
