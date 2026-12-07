package com.vector.messenger.feature

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.StateFlow

// Console remains a legacy decoding token only; it is never offered as an interface.
enum class InterfaceStyle { Console, AuroraGlass, Standard }
enum class AppBackground { Default, Amoled, Graphite, Midnight, Carbon, Obsidian, Aurora, Custom }
enum class WallpaperKind { Default, Black, Solid, Gradient, Dots, Lines, Grid, Image }
data class ChatWallpaper(val kind: WallpaperKind = WallpaperKind.Default, val color: Long = 0xFF101722,
    val secondColor: Long = 0xFF202238, val image: String? = null, val dim: Int = 30, val blur: Int = 0) {
    fun normalized() = copy(color = color or 0xFF000000, secondColor = secondColor or 0xFF000000,
        dim = dim.coerceIn(0, 90), blur = blur.coerceIn(0, 16), image = image?.takeIf { it.matches(Regex("wall_[a-f0-9-]+\\.jpg")) })
}
data class AccentPreset(val name: String, val argb: Long)
// Keep the first three indices and actual legacy colors intact on existing installs.
val AccentPalette = listOf(
    AccentPreset("Default Blue", 0xFF7C8CFF), AccentPreset("Legacy Violet", 0xFFA78BFA), AccentPreset("Legacy Mint", 0xFF48E3C0),
    AccentPreset("Ice Blue", 0xFF78C7FF), AccentPreset("Indigo", 0xFF6366F1), AccentPreset("Violet", 0xFF9867F0),
    AccentPreset("Lavender", 0xFFB39DDB), AccentPreset("Crimson", 0xFFE05263), AccentPreset("Rose", 0xFFE88BA7),
    AccentPreset("Emerald", 0xFF34C98B), AccentPreset("Mint", 0xFF6DDCCF), AccentPreset("Amber", 0xFFE8AD55),
    AccentPreset("Copper", 0xFFC68A65), AccentPreset("Monochrome", 0xFFBFC3CA))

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
    val customAccent: Long? = null,
    val appBackground: AppBackground = AppBackground.Default, val customBackground: Long = 0xFF121316,
    val wallpaper: ChatWallpaper = ChatWallpaper(), val chatWallpapers: Map<String, ChatWallpaper> = emptyMap(),
    val messageTextSize: Int = 1, val bubbleCorners: Int = 1, val bubbleTint: Int = 1, val chatDensity: Int = 1,
    val transparency: Int = 2, val hapticStrength: Int = 2,
)

/** Shared bounds for loading and live updates: malformed configuration cannot disable navigation. */
fun AppearanceSettings.normalized() = copy(
    distance = distance.coerceIn(20, 60), hold = hold.coerceIn(120, 400), zoom = zoom.coerceIn(0, 10),
    speed = speed.coerceIn(50, 150), pullDistance = pullDistance.coerceIn(48, 120),
    sensitivity = sensitivity.coerceIn(70, 140), accent = accent.coerceIn(0, AccentPalette.lastIndex),
    intensity = intensity.coerceIn(0, 100), typeScale = typeScale.coerceIn(85, 130),
    glassBlur = glassBlur.coerceIn(0, 3),
    interfaceStyle = if (interfaceStyle == InterfaceStyle.Console) InterfaceStyle.Standard else interfaceStyle,
    customAccent = customAccent?.let { it or 0xFF000000 }, customBackground = customBackground or 0xFF000000,
    wallpaper = wallpaper.normalized(), chatWallpapers = chatWallpapers.mapValues { it.value.normalized() },
    messageTextSize = messageTextSize.coerceIn(0, 2), bubbleCorners = bubbleCorners.coerceIn(0, 2),
    bubbleTint = bubbleTint.coerceIn(0, 1), chatDensity = chatDensity.coerceIn(0, 2),
    transparency = transparency.coerceIn(0, 2), hapticStrength = hapticStrength.coerceIn(0, 2),
)

fun AppearanceSettings.wallpaperFor(qualifiedChat: String?) = qualifiedChat?.let(chatWallpapers::get) ?: wallpaper
/** Reset presentation only: gestures, Pressure Hold configuration and per-chat overrides are retained. */
fun AppearanceSettings.resetPersonalization() = copy(accent = 0, customAccent = null, appBackground = AppBackground.Default,
    customBackground = 0xFF121316, amoledBlack = false, interfaceStyle = InterfaceStyle.AuroraGlass, wallpaper = ChatWallpaper(),
    messageTextSize = 1, bubbleCorners = 1, bubbleTint = 1, chatDensity = 1, transparency = 2, hapticStrength = 2,
    typeScale = 100, compact = true, glassBlur = 2, reducedMotion = false, intensity = 100, haptics = true)

fun AppearanceSettings.respectingSystemMotion(animationsEnabled: Boolean) =
    copy(reducedMotion = reducedMotion || !animationsEnabled)

val LocalAppearance = staticCompositionLocalOf { AppearanceSettings() }

interface AppearancePreferences {
    val state: StateFlow<AppearanceSettings>
    fun update(change: (AppearanceSettings) -> AppearanceSettings)
}

