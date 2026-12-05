package com.vector.messenger.feature

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.StateFlow
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import androidx.core.content.edit

@Singleton
class AppearanceStore @Inject constructor(@ApplicationContext context: Context) : AppearancePreferences {
    private val prefs = context.getSharedPreferences("appearance_v2", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(AppearanceSettings(
        interfaceStyle = runCatching { InterfaceStyle.valueOf(prefs.getString("interfaceStyle", "AuroraGlass") ?: "AuroraGlass") }.getOrDefault(InterfaceStyle.AuroraGlass),
        modules = prefs.getBoolean("modules", true), distance = prefs.getInt("distance", 28),
        hold = prefs.getInt("hold", 180), haptics = prefs.getBoolean("haptics", true),
        zoom = prefs.getInt("zoom", 5), speed = prefs.getInt("speed", 100),
        pullSearch = prefs.getBoolean("pullSearch", true), pullDistance = prefs.getInt("pullDistance", 72),
        dismissSearch = prefs.getBoolean("dismissSearch", true),
        fastSearch = prefs.getBoolean("fastSearch", true), sensitivity = prefs.getInt("sensitivity", 100),
        autoLock = prefs.getBoolean("autoLock", true), lockVisible = prefs.getBoolean("lockVisible", true),
        elastic = prefs.getBoolean("elastic", true), compact = prefs.getBoolean("compact", true),
        accent = prefs.getInt("accent", 0), intensity = prefs.getInt("intensity", 100),
        reducedMotion = prefs.getBoolean("reducedMotion", false), typeScale = prefs.getInt("typeScale", 100),
        amoledBlack = prefs.getBoolean("amoledBlack", false), glassBlur = prefs.getInt("glassBlur", 2),
    ).normalized())
    override val state = mutable.asStateFlow()
    @Synchronized
    override fun update(change: (AppearanceSettings) -> AppearanceSettings) {
        val next = change(mutable.value).normalized()
        if (next == mutable.value) return
        mutable.value = next
        prefs.edit { putString("interfaceStyle", next.interfaceStyle.name).putBoolean("modules", next.modules).putInt("distance", next.distance).putInt("hold", next.hold)
            .putBoolean("haptics", next.haptics).putInt("zoom", next.zoom).putInt("speed", next.speed)
            .putBoolean("pullSearch", next.pullSearch).putInt("pullDistance", next.pullDistance).putBoolean("dismissSearch", next.dismissSearch)
            .putBoolean("fastSearch", next.fastSearch).putInt("sensitivity", next.sensitivity)
            .putBoolean("autoLock", next.autoLock).putBoolean("lockVisible", next.lockVisible).putBoolean("elastic", next.elastic)
            .putBoolean("compact", next.compact).putInt("accent", next.accent).putInt("intensity", next.intensity)
            .putBoolean("reducedMotion", next.reducedMotion).putInt("typeScale", next.typeScale)
            .putBoolean("amoledBlack", next.amoledBlack).putInt("glassBlur", next.glassBlur)
            // Removed controls: dropped on the next write so an old install cannot revive them.
            .remove("glassEffects").remove("glassOpacity")
            .remove("glassBorders").remove("reducedTransparency") }
    }
}
