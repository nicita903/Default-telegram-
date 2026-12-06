package com.vector.core.auth

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

sealed interface AuthStep {
    data object Starting : AuthStep
    data object Phone : AuthStep
    data class Code(val delivery: String, val canResend: Boolean, val resendAfterSeconds: Int = 0,
        val nextDelivery: String? = null, val deliveryType: AuthCodeDelivery = AuthCodeDelivery.Unknown,
        val nextDeliveryType: AuthCodeDelivery? = null) : AuthStep
    data class Password(val hint: String) : AuthStep
    data class Qr(val link: String) : AuthStep { override fun toString() = "Qr([redacted])" }
    data object Email : AuthStep
    data class EmailCode(val pattern: String) : AuthStep
    data object Ready : AuthStep
    data object LoggingOut : AuthStep
    data object Closed : AuthStep
    data class SetupRequired(val reason: String) : AuthStep
    data class Unsupported(val explanation: String) : AuthStep
}

/** Fixed enum values only; never retain the phone-bearing native code_info object. */
enum class AuthCodeDelivery {
    TelegramMessage, Sms, SmsWord, SmsPhrase, Call, MissedCall, FlashCall, Fragment,
    FirebaseAndroid, FirebaseIos, Unknown,
}

data class AuthState(val step: AuthStep = AuthStep.Starting, val busy: Boolean = false, val error: String? = null,
    val resendSeconds: Int = 0, val stepRevision: Long = 0)

/** Intentionally redacted, including subclasses, so diagnostic interpolation cannot reveal input. */
sealed class AuthAction {
    final override fun toString() = "AuthAction([redacted])"
    class Phone(val value: String) : AuthAction()
    class Code(val value: String) : AuthAction()
    class Password(val value: String) : AuthAction()
    class Email(val value: String) : AuthAction()
    class EmailCode(val value: String) : AuthAction()
    data object Qr : AuthAction()
    data object Resend : AuthAction()
    data object Logout : AuthAction()
}

enum class AuthFailure(val description: String) {
    InvalidInput("Check the details and try again."),
    InvalidPhone("Check your phone number, including the country code."),
    BannedPhone("Telegram has banned this phone number. Contact Telegram support using an official application."),
    InvalidConfiguration("Telegram rejected this application's API configuration. Check the local API ID and hash and rebuild."),
    InvalidCode("The code is invalid or expired. Check it or request another code when available."),
    CodeExpired("This verification code has expired. Request another code when Telegram allows it."),
    QrExpired("This QR login link has expired. Wait for Telegram to provide an updated link or use phone verification."),
    RestartRequired("Telegram restarted this login attempt. Follow the updated verification step or try signing in again."),
    ResendUnavailable("Telegram hasn't offered another verification option."),
    WrongStep("Telegram cannot perform this action in the current verification step. Follow its updated sign-in instructions."),
    InvalidPassword("The password was not accepted. Try again."),
    RateLimited("Telegram has limited further attempts. Please try again later."),
    Network("Unable to complete the request. Check your connection and try again."),
    Storage("Unable to unlock Telegram storage. Existing data has been preserved."),
    UnsupportedMethod("Telegram requires a verification method this build cannot complete. Use another supported method or an official Telegram application."),
    AdditionalVerification("Telegram requires another verification step. Follow the updated sign-in instructions."),
    AwaitingState("Telegram accepted the request but has not provided the next verification step. Check your connection before retrying."),
    Unavailable("Telegram could not complete this request. Please try again."),
}

interface TelegramAuthClient {
    val steps: Flow<AuthStep>
    suspend fun start()
    suspend fun execute(action: AuthAction): AuthFailure?
}

interface AuthenticationRepository {
    val state: StateFlow<AuthState>
    fun start()
    suspend fun submit(action: AuthAction)
}

/** Pinned TDLib permits replacing a number/starting QR during these incomplete login steps. */
fun AuthStep.canChangeNumber(): Boolean = this is AuthStep.Code || this is AuthStep.Password ||
    this is AuthStep.EmailCode || this == AuthStep.Email

/** td_api.tl / AuthManager::request_qr_code_authentication: no pending query required.
 * WaitOtherDeviceConfirmation refreshes via TDLib updates, not another QR request. */
fun AuthStep.canStartQr(): Boolean = this == AuthStep.Phone || this is AuthStep.Code ||
    this is AuthStep.Password || this == AuthStep.Email || this is AuthStep.EmailCode

/** Remove presentation separators only; never guess a country or silently remove letters. */
fun normalizePhoneNumber(value: String): String = buildString {
    value.forEach { if (!it.isWhitespace() && it != '\u00a0' && it !in "()-.") append(it) }
}.let { if (it.startsWith("00")) "+" + it.drop(2) else it }

fun AuthStep.accepts(action: AuthAction): Boolean = when (action) {
    is AuthAction.Phone -> this == AuthStep.Phone || canChangeNumber()
    is AuthAction.Code -> this is AuthStep.Code
    is AuthAction.Password -> this is AuthStep.Password
    is AuthAction.Email -> this == AuthStep.Email
    is AuthAction.EmailCode -> this is AuthStep.EmailCode
    AuthAction.Qr -> canStartQr()
    AuthAction.Resend -> (this is AuthStep.Code && canResend) || this is AuthStep.EmailCode
    AuthAction.Logout -> this == AuthStep.Ready
}
