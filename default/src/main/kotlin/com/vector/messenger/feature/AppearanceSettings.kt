package com.vector.messenger.feature

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.StateFlow

// Console remains a legacy decoding token only; it is never offered as an interface.
enum class TypefaceChoice(val label: String) {
    Manrope("Manrope"), Inter("Inter"), Roboto("Roboto"), Rubik("Rubik"),
    NunitoSans("Nunito Sans"), Montserrat("Montserrat"), System("System default")
}
enum class IconTone { Monochrome, Subtle, Accent }

enum class InterfaceStyle { Console, AuroraGlass, Standard }
enum class AppTheme {
    Dark, White, System;

    fun resolve(systemDark: Boolean): AppTheme =
        if (this != System) this else if (systemDark) Dark else White
}
enum class AppBackground { Default, Amoled, Graphite, Midnight, Carbon, Obsidian, Aurora, Custom }
enum class WallpaperKind { Default, Black, Solid, Gradient, Dots, Lines, Grid, Image }
enum class ComposerStyle { Adaptive, Message }
enum class ComposerPart { Attachment, Emoji, Text, Action, Keyboard }
val DefaultComposerOrder = listOf(ComposerPart.Attachment, ComposerPart.Emoji, ComposerPart.Text, ComposerPart.Action)
val DefaultMessageComposerOrder = listOf(ComposerPart.Attachment, ComposerPart.Keyboard, ComposerPart.Emoji, ComposerPart.Action)
fun validComposerOrder(values: List<ComposerPart>, style: ComposerStyle = ComposerStyle.Adaptive): List<ComposerPart> {
    val expected = if (style == ComposerStyle.Message) DefaultMessageComposerOrder else DefaultComposerOrder
    // The old Message layout stored Text where the new keyboard action belongs.
    val migrated = if (style == ComposerStyle.Message) values.map { if (it == ComposerPart.Text) ComposerPart.Keyboard else it } else values
    return if (migrated.size == expected.size && migrated.toSet() == expected.toSet()) migrated.toList() else expected
}
data class ComposerAppearance(val style: ComposerStyle = ComposerStyle.Adaptive,
    val adaptiveOrder: List<ComposerPart> = DefaultComposerOrder, val messageOrder: List<ComposerPart> = DefaultMessageComposerOrder,
    val draftBelow: Boolean = false, val background: Long? = null, val text: Long? = null, val placeholder: Long? = null,
    val buttons: Long? = null, val primary: Long? = null, val send: Long? = null,
    val buttonSize: Int = 1, val radius: Int? = null, val opacity: Int? = null,
    val attachmentColor: Long? = null, val emojiColor: Long? = null, val keyboardColor: Long? = null) {
    val order get() = if (style == ComposerStyle.Adaptive) adaptiveOrder else messageOrder
    fun withOrder(order: List<ComposerPart>) = if (style == ComposerStyle.Adaptive) copy(adaptiveOrder = validComposerOrder(order)) else copy(messageOrder = validComposerOrder(order, style))
    fun normalized() = copy(adaptiveOrder = validComposerOrder(adaptiveOrder), messageOrder = validComposerOrder(messageOrder, ComposerStyle.Message),
        buttonSize = buttonSize.coerceIn(0, 2), radius = radius?.coerceIn(6, 28), opacity = opacity?.coerceIn(70, 100),
        background = background?.or(0xFF000000), text = text?.or(0xFF000000), placeholder = placeholder?.or(0xFF000000),
        buttons = buttons?.or(0xFF000000), primary = primary?.or(0xFF000000), send = send?.or(0xFF000000),
        attachmentColor = attachmentColor?.or(0xFF000000), emojiColor = emojiColor?.or(0xFF000000),
        keyboardColor = keyboardColor?.or(0xFF000000))
}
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

data class MessageStyleOverrides(val corners: Int? = null, val opacity: Int? = null, val textSize: Int? = null) {
    fun normalized() = copy(corners = corners?.coerceIn(0, 4), opacity = opacity?.coerceIn(75, 100),
        textSize = textSize?.coerceIn(14, 20))
}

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
    val incomingBubble: Long? = null, val outgoingBubble: Long? = null, val incomingText: Long? = null, val outgoingText: Long? = null,
    val messageSp: Int? = null, val bubbleOpacity: Int? = null, val composer: ComposerAppearance = ComposerAppearance(),
    val theme: AppTheme = AppTheme.Dark,
    val incomingStyle: MessageStyleOverrides = MessageStyleOverrides(),
    val outgoingStyle: MessageStyleOverrides = MessageStyleOverrides(),
    val appFont: TypefaceChoice = TypefaceChoice.Manrope,
    val messageFont: TypefaceChoice = TypefaceChoice.Manrope,
    val messageWeight: Int = 400,
    val lineSpacing: Int = 100,
    val iconTone: IconTone = IconTone.Subtle,
)

/** Shared bounds for loading and live updates: malformed configuration cannot disable navigation. */
fun AppearanceSettings.normalized() = copy(
    messageWeight = messageWeight.coerceIn(300, 700) / 100 * 100,
    lineSpacing = lineSpacing.coerceIn(90, 130),
    distance = distance.coerceIn(20, 60), hold = hold.coerceIn(120, 400), zoom = zoom.coerceIn(0, 10),
    speed = speed.coerceIn(50, 150), pullDistance = pullDistance.coerceIn(48, 120),
    sensitivity = sensitivity.coerceIn(70, 140), accent = accent.coerceIn(0, AccentPalette.lastIndex),
    intensity = intensity.coerceIn(0, 100), typeScale = typeScale.coerceIn(85, 130),
    glassBlur = glassBlur.coerceIn(0, 3),
    interfaceStyle = if (interfaceStyle == InterfaceStyle.Console) InterfaceStyle.Standard else interfaceStyle,
    customAccent = customAccent?.let { it or 0xFF000000 }, customBackground = customBackground or 0xFF000000,
    wallpaper = wallpaper.normalized(), chatWallpapers = chatWallpapers.mapValues { it.value.normalized() },
    messageTextSize = messageTextSize.coerceIn(0, 2), bubbleCorners = bubbleCorners.coerceIn(0, 4),
    bubbleTint = bubbleTint.coerceIn(0, 1), chatDensity = chatDensity.coerceIn(0, 2),
    transparency = transparency.coerceIn(0, 2), hapticStrength = hapticStrength.coerceIn(0, 2),
    messageSp = messageSp?.coerceIn(14, 20), bubbleOpacity = bubbleOpacity?.coerceIn(75, 100), composer = composer.normalized(),
    incomingBubble = incomingBubble?.or(0xFF000000), outgoingBubble = outgoingBubble?.or(0xFF000000),
    incomingText = incomingText?.or(0xFF000000), outgoingText = outgoingText?.or(0xFF000000),
    incomingStyle = incomingStyle.normalized(), outgoingStyle = outgoingStyle.normalized(),
)

fun AppearanceSettings.styleFor(outgoing: Boolean) = if (outgoing) outgoingStyle else incomingStyle
fun AppearanceSettings.withMessageStyle(outgoing: Boolean, change: (MessageStyleOverrides) -> MessageStyleOverrides) =
    if (outgoing) copy(outgoingStyle = change(outgoingStyle)) else copy(incomingStyle = change(incomingStyle))
fun AppearanceSettings.messageCorners(outgoing: Boolean) = styleFor(outgoing).corners ?: bubbleCorners
fun AppearanceSettings.messageOpacity(outgoing: Boolean) = styleFor(outgoing).opacity ?: bubbleOpacity
fun AppearanceSettings.messageSize(outgoing: Boolean) = styleFor(outgoing).textSize ?: messageSp

fun AppearanceSettings.resetChatAppearance() = copy(wallpaper = ChatWallpaper(), bubbleCorners = 1, incomingBubble = null, outgoingBubble = null,
    incomingText = null, outgoingText = null, messageTextSize = 1, messageSp = null, bubbleOpacity = null, bubbleTint = 1, chatDensity = 1,
    incomingStyle = MessageStyleOverrides(), outgoingStyle = MessageStyleOverrides())

fun AppearanceSettings.wallpaperFor(qualifiedChat: String?) = qualifiedChat?.let(chatWallpapers::get) ?: wallpaper
/** Reset presentation only: gestures, Pressure Hold configuration and per-chat overrides are retained. */
fun AppearanceSettings.resetPersonalization() = copy(accent = 0, customAccent = null, appBackground = AppBackground.Default,
    customBackground = 0xFF121316, amoledBlack = false, interfaceStyle = InterfaceStyle.AuroraGlass, wallpaper = ChatWallpaper(), theme = AppTheme.Dark,
    messageTextSize = 1, bubbleCorners = 1, bubbleTint = 1, chatDensity = 1, transparency = 2, hapticStrength = 2,
    appFont = TypefaceChoice.Manrope, messageFont = TypefaceChoice.Manrope,
    messageWeight = 400, lineSpacing = 100, iconTone = IconTone.Subtle,
    typeScale = 100, compact = true, glassBlur = 2, reducedMotion = false, intensity = 100, haptics = true,
    incomingBubble = null, outgoingBubble = null, incomingText = null, outgoingText = null, messageSp = null, bubbleOpacity = null,
    composer = ComposerAppearance(), incomingStyle = MessageStyleOverrides(), outgoingStyle = MessageStyleOverrides())

fun AppearanceSettings.respectingSystemMotion(animationsEnabled: Boolean) =
    copy(reducedMotion = reducedMotion || !animationsEnabled)

// White has its own canvas. Retain the saved Dark background while White is selected.
val AppearanceSettings.canvasBackground: AppBackground
    get() = canvasBackground(theme)

fun AppearanceSettings.canvasBackground(effectiveTheme: AppTheme): AppBackground = when {
    effectiveTheme == AppTheme.White -> if (appBackground == AppBackground.Aurora) AppBackground.Aurora else AppBackground.Default
    amoledBlack -> AppBackground.Amoled
    else -> appBackground
}

val LocalAppearance = staticCompositionLocalOf { AppearanceSettings() }

interface AppearancePreferences {
    val state: StateFlow<AppearanceSettings>
    fun update(change: (AppearanceSettings) -> AppearanceSettings)
}

