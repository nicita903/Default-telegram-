package com.vector.messenger.design

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import com.vector.messenger.feature.LocalAppearance
import com.vector.messenger.feature.InterfaceStyle
import com.vector.messenger.feature.*
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontVariation
import com.vector.messenger.R
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat

object Spacing { val small = 8.dp; val medium = 16.dp; val large = 24.dp }

@Immutable
data class DefaultColors(
    val base: Color, val panel: Color, val raised: Color, val accent: Color,
    val text: Color, val secondary: Color, val line: Color, val outgoing: Color, val canvas: Color,
    val active: Color = accent, val secondaryAccent: Color = secondary,
    val important: Color = Color(0xFFFFAA00), val onAccent: Color = Color(0xFF07182B),
    val mediaCanvas: Color = Color.Black, val mediaChrome: Color = panel,
    val scrim: Color = Color.Black.copy(alpha = .5f),
    val pressedAccent: Color = accent, val grid: Color = Color(0xFF06202D),
    val online: Color = Color(0xFF00E65C),
    val incoming: Color = panel,
    val lavender: Color = Color(0xFFB3A0EF), val blue: Color = Color(0xFF8BAFFF),
    val mint: Color = Color(0xFF7ECBB1), val amber: Color = Color(0xFFE8B678),
    val cyan: Color = Color(0xFF79C5D8), val coral: Color = Color(0xFFEF898F),
    val isWhite: Boolean = false,
)

// Aurora: a near-black canvas lit by three slow colour fields; surfaces are hairline glass, never cards.
private val Aurora = DefaultColors(
    base = Color(0xFF090B12), panel = Color(0xFF151822), raised = Color(0xFF1C202C),
    accent = Color(0xFF7C8CFF), text = Color(0xFFF1F3F8), secondary = Color(0xFF9DA6BA),
    line = Color(0xFF303442), outgoing = Color(0xFF1B2A52), canvas = Color.Transparent,
    active = Color(0xFFA6B0FF), secondaryAccent = Color(0xFF48E3C0),
    onAccent = Color(0xFF06121A), mediaCanvas = Color(0xFF04060C), mediaChrome = Color(0xFF0B0F1A),
    scrim = Color.Black.copy(alpha = .62f), grid = Color(0xFF1A2240), online = Color(0xFF48E3C0),
)
private val LocalDefaultColors = staticCompositionLocalOf { Aurora }
@Composable fun MediaOverlayPalette(content: @Composable () -> Unit) {
    val colors = DefaultDesign.colors
    val media = colors.copy(text = Color.White, secondary = Color(0xFFE0E4EC),
        accent = accentForSurface(colors.accent, Color(0xFF151820)), panel = Color(0xFF151820), raised = Color(0xFF202530),
        isWhite = false)
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    SideEffect {
        if (colors.isWhite && window != null) WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
    }
    val scheme = if (colors.isWhite) darkColorScheme(
        primary = media.accent, onPrimary = Color.Black, surface = media.panel, onSurface = media.text,
        onSurfaceVariant = media.secondary, background = media.mediaCanvas, onBackground = media.text,
    ) else MaterialTheme.colorScheme
    CompositionLocalProvider(LocalDefaultColors provides media) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
internal val LocalFlatSurfaces = staticCompositionLocalOf { false }

/** Anti-Delete retains its dark semantic highlight even over a light custom app background. */
@Composable
fun ArchiveMessagePalette(enabled: Boolean, content: @Composable () -> Unit) {
    val parent = DefaultDesign.colors
    val colors = remember(parent, enabled) { if (enabled) parent.copy(text = Aurora.text, secondary = Aurora.secondary) else parent }
    CompositionLocalProvider(LocalDefaultColors provides colors, content = content)
}

/** Custom light bubbles need readable captions and timestamps as well as body text. */
@Composable
fun MessageBodyPalette(background: Color, content: @Composable () -> Unit) {
    val parent = DefaultDesign.colors
    val colors = remember(parent, background) { parent.copy(
        text = accentForSurface(parent.text, background),
        secondary = accentForSurface(parent.secondary, background),
        accent = accentForSurface(parent.accent, background),
    ) }
    CompositionLocalProvider(LocalDefaultColors provides colors, content = content)
}

/** Scoped to the music workspace; playback, artwork and the account accent are unchanged. */
@Composable
fun MusicPalette(enabled: Boolean = true, content: @Composable () -> Unit) {
    if (!enabled) { content(); return }
    val parent = DefaultDesign.colors
    val amoled = LocalAppearance.current.amoledBlack
    val colors = remember(parent, amoled) { if (parent.isWhite) parent.copy(
        base = parent.panel, panel = parent.raised, canvas = parent.panel,
    ) else parent.copy(
        base = if (amoled) Color.Black else Color(0xFF252525),
        panel = if (amoled) Color.Black else Color(0xFF303030),
        raised = if (amoled) Color.Black else Color(0xFF393939),
        text = Color(0xFFF0F0F0), secondary = Color(0xFFA8A8A8),
        line = Color(0xFF474747), canvas = if (amoled) Color.Black else Color(0xFF252525),
    ) }
    val scheme = MaterialTheme.colorScheme.copy(background = colors.base, surface = colors.panel,
        surfaceVariant = colors.raised, surfaceContainer = colors.raised,
        onBackground = colors.text, onSurface = colors.text, onSurfaceVariant = colors.secondary)
    CompositionLocalProvider(LocalDefaultColors provides colors, LocalFlatSurfaces provides true) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

object DefaultDesign {
    val colors: DefaultColors @Composable get() = LocalDefaultColors.current
    val controlShape: Shape get() = CircleShape
    val panelShape: Shape = RoundedCornerShape(24.dp)
    val inputShape: Shape = RoundedCornerShape(28.dp)
    val menuShape: Shape = RoundedCornerShape(28.dp)
    val selectionShape: Shape = RoundedCornerShape(20.dp)
    val avatarShape: Shape get() = CircleShape
    val composerShape: Shape = RoundedCornerShape(28.dp)
    val groupShape = RoundedCornerShape(22.dp)
    val rowShape = RoundedCornerShape(14.dp)
    val rowHeight = 56.dp
    val iconSize = 22.dp
    val secondaryIcon = 18.dp
    val rowGap = 12.dp
    val inputHeight = 52.dp
    val separator = .5.dp
    val horizontalPadding = 20.dp
    val minimumTarget = 48.dp
    @Composable fun messageShape(position: MessageGroupPosition, outgoing: Boolean): Shape {
        val mode = LocalAppearance.current.messageCorners(outgoing)
        if (mode == 1) return MessageGrouping.shape(position, outgoing)
        val normal = when (mode) { 0 -> 7.dp; 3 -> 12.dp; 4 -> 26.dp; else -> 22.dp }
        val connected = if (mode == 0) 3.dp else 7.dp
        val top = if (position in listOf(MessageGroupPosition.MIDDLE, MessageGroupPosition.LAST)) connected else normal
        val bottom = if (position in listOf(MessageGroupPosition.MIDDLE, MessageGroupPosition.FIRST)) connected else normal
        return RoundedCornerShape(if (outgoing) normal else top, if (outgoing) top else normal,
            if (outgoing) bottom else normal, if (outgoing) normal else bottom)
    }
}

/** The accent index selects the field's primary and secondary light. */
private val AuroraAccents = listOf(Color(0xFF7C8CFF), Color(0xFFA78BFA), Color(0xFF48E3C0))
private val AuroraSecondary = listOf(Color(0xFF48E3C0), Color(0xFFF0A6CA), Color(0xFF7C8CFF))

internal fun personalizationColors(appearance: AppearanceSettings): DefaultColors {
    val requested = appearance.customAccent?.let { Color(it) } ?: Color(AccentPalette[appearance.accent.coerceIn(0, AccentPalette.lastIndex)].argb)
    if (appearance.theme == AppTheme.White) return whiteColors(appearance, requested)
    val base = when (if (appearance.amoledBlack) AppBackground.Amoled else appearance.appBackground) {
        AppBackground.Amoled -> Color.Black; AppBackground.Graphite -> Color(0xFF121316)
        AppBackground.Midnight -> Color(0xFF0B1220); AppBackground.Carbon -> Color(0xFF15181C)
        AppBackground.Obsidian -> Color(0xFF171514); AppBackground.Custom -> Color(appearance.customBackground)
        else -> Aurora.base
    }
    val default = appearance.appBackground in listOf(AppBackground.Default, AppBackground.Aurora) && !appearance.amoledBlack
    val light = appearanceContrast(Color.Black, base) >= appearanceContrast(Color.White, base)
    val text = accentForSurface(if (light) Color(0xFF16181D) else Aurora.text, base)
    val surfaceDirection = if (light || base.luminance() < .1f) Color.White else Color.Black
    val panel = if (default) Aurora.panel else lerp(base, surfaceDirection, if (light) .045f else .035f)
    val raised = if (default) Aurora.raised else lerp(base, surfaceDirection, if (light) .09f else .075f)
    val accent = accentForSurface(requested, panel)
    val secondary = accentForSurface(if (light) Color(0xFF515761) else Aurora.secondary, base)
    val onAccent = if (appearanceContrast(Color.Black, accent) > appearanceContrast(Color.White, accent)) Color.Black else Color.White
    val bubble = if (appearance.bubbleTint == 0) raised else if (default && appearance.accent == 0 && appearance.customAccent == null) Aurora.outgoing else
        (16 downTo 0).map { lerp(panel, accent, it / 100f) }.firstOrNull { appearanceContrast(text, it) >= 4.5f } ?: panel
    return Aurora.copy(base = base, panel = panel, raised = raised, text = text, secondary = secondary,
        line = lerp(base, text, .16f), accent = accent, active = accent, onAccent = onAccent,
        secondaryAccent = accentForSurface(if (default && appearance.customAccent == null && appearance.accent < 3) AuroraSecondary[appearance.accent] else accent, panel),
        incoming = panel, outgoing = bubble,
        mediaChrome = panel, pressedAccent = lerp(accent, base, .16f))
}

private fun whiteColors(appearance: AppearanceSettings, requested: Color): DefaultColors {
    val surface = Color(0xFFF5F6F8)
    val text = Color(0xFF141519)
    val incoming = Color(0xFFF0F1F4)
    val accent = accentForSurface(requested, surface)
    val defaultAccent = appearance.accent == 0 && appearance.customAccent == null
    return DefaultColors(
        base = Color.White, panel = surface, raised = Color.White, canvas = Color.Transparent,
        text = text, secondary = accentForSurface(Color(0xFF737780), surface),
        line = Color(0xFFE9EBEF), grid = Color(0xFFE9EBEF),
        accent = accent, active = requested, secondaryAccent = accent,
        important = Color(0xFF854B09), online = Color(0xFF147953),
        onAccent = if (appearanceContrast(Color.White, accent) >= appearanceContrast(text, accent)) Color.White else text,
        pressedAccent = lerp(accent, Color.Black, .12f),
        lavender = Color(0xFF7054AB), blue = Color(0xFF365DAC), cyan = Color(0xFF14667A),
        mint = Color(0xFF147953), amber = Color(0xFF854B09), coral = Color(0xFF9D2838),
        incoming = incoming,
        outgoing = when {
            appearance.bubbleTint == 0 -> incoming
            defaultAccent -> Color(0xFFE8EBFF)
            else -> lerp(Color.White, requested, .18f)
        },
        scrim = Color.Black.copy(alpha = .24f), mediaCanvas = Color.Black, mediaChrome = Aurora.mediaChrome, isWhite = true,
    )
}

internal fun auroraColors(accentIndex: Int, amoled: Boolean = false): DefaultColors {
    val index = accentIndex.coerceIn(0, 2)
    val accent = AuroraAccents[index]
    val palette = Aurora.copy(accent = accent, active = accent, secondaryAccent = AuroraSecondary[index],
        pressedAccent = lerp(accent, Color.Black, .16f))
    return if (amoled) palette.copy(base = Color.Black, panel = Color.Black,
        mediaCanvas = Color.Black, mediaChrome = Color.Black) else palette
}

@Composable
fun DefaultTheme(content: @Composable () -> Unit) {
    val appearance = LocalAppearance.current
    val effectiveTheme = appearance.theme.resolve(isSystemInDarkTheme())
    val density = LocalDensity.current
    val flat = appearance.transparency == 0 || appearance.interfaceStyle != InterfaceStyle.AuroraGlass
    val colors = remember(effectiveTheme, appearance.accent, appearance.customAccent, appearance.appBackground, appearance.customBackground, appearance.amoledBlack, appearance.bubbleTint) { personalizationColors(appearance.copy(theme = effectiveTheme)) }
    val scheme = remember(colors) {
        (if (colors.isWhite) lightColorScheme(error = colors.coral, errorContainer = Color(0xFFFFE9EC),
            onErrorContainer = Color(0xFF591723)) else darkColorScheme(error = colors.coral)).copy(
            // The root canvas stays transparent so the Aurora field is visible through every screen.
            background = Color.Transparent,
            surface = colors.panel, surfaceContainer = colors.raised,
            surfaceContainerLow = colors.panel, surfaceContainerHigh = colors.raised,
            surfaceContainerLowest = colors.base, surfaceContainerHighest = colors.raised,
            surfaceVariant = colors.raised, surfaceDim = colors.base, surfaceBright = colors.raised,
            primary = colors.accent, onPrimary = colors.onAccent,
            primaryContainer = colors.outgoing, onPrimaryContainer = colors.text,
            secondary = colors.secondaryAccent, onSecondary = colors.base,
            secondaryContainer = colors.raised, onSecondaryContainer = colors.text,
            tertiary = colors.important, onTertiary = colors.base,
            onBackground = colors.text, onSurface = colors.text, onSurfaceVariant = colors.secondary,
            outline = colors.secondaryAccent, outlineVariant = colors.line,
            surfaceTint = colors.accent, inverseSurface = colors.text, inverseOnSurface = colors.base,
            inversePrimary = colors.accent, scrim = colors.scrim,
        )
    }
    val typography = remember(appearance.appFont) { appTypography(appearance.appFont) }
    val messages = remember(appearance.messageFont, appearance.messageWeight, appearance.lineSpacing,
        appearance.messageSp, appearance.messageTextSize, appearance.incomingStyle.textSize, appearance.outgoingStyle.textSize) {
        messageStyles(appearance)
    }
    CompositionLocalProvider(LocalMessageStyles provides messages, LocalDefaultColors provides colors, LocalFlatSurfaces provides flat,
        LocalDensity provides Density(density.density, density.fontScale * appearance.typeScale / 100f)) {
        MaterialTheme(colorScheme = scheme, typography = typography, shapes = AuroraShapes) {
            GraphicsBudgetHost(enableSampling = appearance.glassBlur > 0) {
            FloatingBackdropHost {
                DefaultCanvas(content)
            }
            }
        }
    }
}

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private fun variableFamily(resource: Int) = FontFamily(
    (200..800 step 100).map { weight ->
        Font(
            resId = resource,
            weight = FontWeight(weight),
            variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
        )
    }
)

private val families = TypefaceChoice.entries.associateWith { face ->
    when (face) {
        TypefaceChoice.System -> FontFamily.Default
        TypefaceChoice.Manrope -> variableFamily(R.font.manrope)
        TypefaceChoice.Inter -> variableFamily(R.font.inter)
        TypefaceChoice.Roboto -> variableFamily(R.font.roboto)
        TypefaceChoice.Rubik -> variableFamily(R.font.rubik)
        TypefaceChoice.NunitoSans -> variableFamily(R.font.nunitosans)
        TypefaceChoice.Montserrat -> variableFamily(R.font.montserrat)
    }
}
internal val TypefaceChoice.family get() = families.getValue(this)

// Compensate for smaller x-heights without widening headings excessively.
internal val TypefaceChoice.opticalScale get() = when (this) {
    TypefaceChoice.NunitoSans -> 1.055f
    TypefaceChoice.Rubik -> 1.02f
    TypefaceChoice.Roboto -> 1.01f
    else -> 1f
}
internal val TypefaceChoice.leading get() = when (this) {
    TypefaceChoice.Inter -> 1.40f
    TypefaceChoice.Roboto -> 1.42f
    TypefaceChoice.NunitoSans, TypefaceChoice.Montserrat -> 1.48f
    else -> 23f / 16f
}

private fun appTypography(face: TypefaceChoice): Typography {
    val base = Typography()
    fun style(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) =
        androidx.compose.ui.text.TextStyle(fontFamily = face.family, fontWeight = weight,
            fontSize = (size * face.opticalScale).sp, lineHeight = (line * face.leading * 16f / 23f * face.opticalScale).sp)
    return base.copy(
        displayLarge = base.displayLarge.copy(fontFamily = face.family),
        displayMedium = base.displayMedium.copy(fontFamily = face.family),
        displaySmall = base.displaySmall.copy(fontFamily = face.family),
        headlineLarge = base.headlineLarge.copy(fontFamily = face.family),
        headlineMedium = base.headlineMedium.copy(fontFamily = face.family),
        headlineSmall = style(24, 30, FontWeight.SemiBold),
        titleLarge = style(21, 27, FontWeight.SemiBold),
        titleMedium = style(16, 22, FontWeight.SemiBold),
        titleSmall = style(15, 21, FontWeight.Medium),
        bodyLarge = style(16, 23), bodyMedium = style(14, 20), bodySmall = style(13, 18),
        labelLarge = style(14, 20, FontWeight.Medium), labelMedium = style(12, 17, FontWeight.Medium),
        labelSmall = style(11, 16, FontWeight.Medium),
    )
}
private val AuroraShapes = Shapes(extraSmall = RoundedCornerShape(10.dp), small = RoundedCornerShape(16.dp),
    medium = RoundedCornerShape(20.dp), large = RoundedCornerShape(24.dp), extraLarge = RoundedCornerShape(28.dp))

@Composable
internal fun DefaultCanvas(content: @Composable () -> Unit) {
    val appearance = LocalAppearance.current
    val effectiveTheme = appearance.theme.resolve(isSystemInDarkTheme())
    val colors = DefaultDesign.colors
    val auroraActivity = remember { AuroraActivity() }
    val background = appearance.canvasBackground(effectiveTheme)
    val showAurora = !colors.isWhite || background == AppBackground.Aurora
    val interactiveAurora = showAurora && background == AppBackground.Default &&
        !appearance.reducedMotion && appearance.intensity > 0 && !useLightweightEffects()
    Box(Modifier.fillMaxSize().designCanvas().then(if (interactiveAurora) Modifier.trackAuroraInput(auroraActivity) else Modifier)) {
        if (showAurora && background in listOf(AppBackground.Default, AppBackground.Aurora)) {
            AuroraField(Modifier.matchParentSize(), static = background == AppBackground.Aurora, activity = auroraActivity)
        }
        content()
    }
}
