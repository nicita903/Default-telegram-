package com.vector.messenger.feature

import android.content.Context
import androidx.compose.runtime.*
import androidx.compose.ui.window.SecureFlagPolicy
import com.vector.messenger.design.MaterialSymbols

internal class CapturePreference(context: Context) {
    private val store = context.getSharedPreferences("display_privacy", Context.MODE_PRIVATE)
    var allowed by mutableStateOf(store.getBoolean("screenshots", true))
        private set
    fun update(value: Boolean) {
        allowed = value
        store.edit().putBoolean("screenshots", value).apply()
    }
}

internal val LocalCapture = staticCompositionLocalOf<CapturePreference?> { null }

@Composable
internal fun capturePolicy(restricted: Boolean = false) =
    if (restricted || LocalCapture.current?.allowed == false) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit

@Composable
internal fun CaptureSetting() {
    val preference = LocalCapture.current ?: return
    CompactSettingsRow("Allow screenshots", icon = MaterialSymbols.PhotoLibrary, checked = preference.allowed,
        subtitle = "Protected content and sensitive screens stay private.", subtitleLines = 2) {
        preference.update(!preference.allowed)
    }
}
