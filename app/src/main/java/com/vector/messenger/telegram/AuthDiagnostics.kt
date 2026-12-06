package com.vector.messenger.telegram

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import android.util.Log
import com.vector.core.auth.AuthFailure
import com.vector.core.auth.AuthStep

/** Fixed labels only. Never accepts native messages, phone numbers, links or credentials. */
internal class AuthDiagnostics(context: Context) {
    private val enabled = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    private var lastStateAt = SystemClock.elapsedRealtime()
    @Synchronized fun state(step: AuthStep) {
        if (!enabled) return
        val type = when (step) {
            AuthStep.Starting -> "Starting"
            AuthStep.Phone -> "WaitPhoneNumber"
            is AuthStep.Code -> "WaitCode"
            is AuthStep.Password -> "WaitPassword"
            AuthStep.Email -> "WaitEmailAddress"
            is AuthStep.EmailCode -> "WaitEmailCode"
            is AuthStep.Qr -> "WaitOtherDeviceConfirmation"
            AuthStep.Ready -> "Ready"
            AuthStep.LoggingOut -> "LoggingOut"
            AuthStep.Closed -> "Closed"
            is AuthStep.SetupRequired -> "SetupRequired"
            is AuthStep.Unsupported -> "Unsupported"
        }
        val now = SystemClock.elapsedRealtime()
        val delivery = (step as? AuthStep.Code)?.let { " ${codeDeliveryDiagnostic(it)}" }.orEmpty()
        Log.d("DefaultAuth", "state=$type sincePreviousMs=${now - lastStateAt}$delivery")
        lastStateAt = now
    }
    fun result(request: String, phase: String, durationMs: Long, failure: AuthFailure? = null, code: Int? = null) {
        if (!enabled || request !in requestTypes || phase !in phases) return
        Log.d("DefaultAuth", "request=$request phase=$phase durationMs=$durationMs category=${failure?.name ?: "none"} code=${code ?: 0}")
    }
    private companion object {
        val requestTypes = setOf("setTdlibParameters", "setAuthenticationPhoneNumber", "checkAuthenticationCode",
            "checkAuthenticationPassword", "setAuthenticationEmailAddress", "checkAuthenticationEmailCode",
            "resendAuthenticationCode", "requestQrCodeAuthentication", "logOut")
        val phases = setOf("sent", "accepted", "rejected", "timeout", "failed", "not_sent_busy", "not_sent_state", "accepted_no_state_change")
    }
}
