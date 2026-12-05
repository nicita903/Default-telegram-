package com.vector.messenger.feature

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.StateFlow

enum class InterfaceStyle { Console, AuroraGlass }

/** Non-sensitive UI preferences only. Never stores account information or search queries. */
data class AppearanceSettings(
    val modules: Boolean = true, val distance: Int = 28, val hold: Int = 180,
    val haptics: Boolean = true, val zoom: Int = 5, val speed: Int = 100,
    val pullSearch: Boolean = true, val pullDistance: Int = 72, val dismissSearch: Boolean = true,
    val fastSearch: Boolean = true, val sensitivity: Int = 100,
    val autoLock: Boolean = true, val lockVisible: Boolean = true, val elastic: Boolean = true,
    val compact: Boolean = true, val accent: Int = 0, val intensity: Int = 100,
    val reducedMotion: Boolean = false, val typeScale: Int = 100,
    val amoledBlack: Boolean = false, val glassBlur: Int = 2,
    val interfaceStyle: InterfaceStyle = InterfaceStyle.AuroraGlass,
)

/** Shared bounds for loading and live updates: malformed configuration cannot disable navigation. */
fun AppearanceSettings.normalized() = copy(
    distance = distance.coerceIn(20, 60), hold = hold.coerceIn(120, 400), zoom = zoom.coerceIn(0, 10),
    speed = speed.coerceIn(50, 150), pullDistance = pullDistance.coerceIn(48, 120),
    sensitivity = sensitivity.coerceIn(70, 140), accent = accent.coerceIn(0, 2),
    intensity = intensity.coerceIn(0, 100), typeScale = typeScale.coerceIn(85, 130),
    glassBlur = glassBlur.coerceIn(0, 3),
)

fun AppearanceSettings.respectingSystemMotion(animationsEnabled: Boolean) =
    copy(reducedMotion = reducedMotion || !animationsEnabled)

val LocalAppearance = staticCompositionLocalOf { AppearanceSettings() }

interface AppearancePreferences {
    val state: StateFlow<AppearanceSettings>
    fun update(change: (AppearanceSettings) -> AppearanceSettings)
}

