package com.vector.messenger.feature

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.style.TextOverflow
import com.vector.messenger.design.*
import kotlinx.coroutines.launch

@Composable internal fun PersonalizationSettings(viewModel: PreferencesViewModel, onNavigate: (String) -> Unit, focus: String) {
    InteractivePersonalizationPage(viewModel, onNavigate, focus)
}

private fun hex(color: Long) = "#%06X".format(color and 0xFFFFFF)
@Composable internal fun ColorSwatch(label: String, color: Color, selected: Boolean, choose: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val enabled = LocalAppearance.current.haptics
    Box(Modifier.size(48.dp).selectable(selected, role = Role.RadioButton) { if (enabled) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); choose() }
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Box(Modifier.size(if (selected) 28.dp else 24.dp).background(color, CircleShape), contentAlignment = Alignment.Center) {
            if (selected) DesignIcon(VectorIcons.Check, null, Modifier.size(16.dp), tint = if (color.luminance() > .35f) Color.Black else Color.White)
        }
    }
}

@Composable internal fun ColorPickerDialog(title: String, initial: Long, dismiss: () -> Unit, apply: (Long) -> Unit) {
    var input by rememberSaveable { mutableStateOf(hex(initial)) }
    val parsed = input.removePrefix("#").takeIf { it.matches(Regex("[0-9a-fA-F]{6}")) }?.toLongOrNull(16)?.or(0xFF000000)
    val hsv = remember(parsed) { FloatArray(3).also { android.graphics.Color.colorToHSV((parsed ?: initial).toInt(), it) } }
    fun change(index: Int, value: Float) { val next = hsv.clone(); next[index] = value; input = hex(android.graphics.Color.HSVToColor(next).toLong()) }
    DefaultDialog(title, dismiss) {
        Box(Modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(12.dp)).background(Color(parsed ?: initial)))
        DefaultInput(input, { if (it.length <= 7) input = it }, "#RRGGBB", framed = false)
        listOf("Hue", "Saturation", "Brightness").forEachIndexed { index, label ->
            Text(label, color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelSmall)
            Slider(hsv[index], { change(index, it) }, valueRange = if (index == 0) 0f..360f else 0f..1f, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp))
        }
        SettingsNote("Control colors are adjusted for readable contrast when needed.")
        DefaultAction("Apply", { parsed?.let(apply) }, enabled = parsed != null)
    }
}

private val WallpaperSaver = listSaver<ChatWallpaper, Any>(save = { listOf(it.kind.name, it.color, it.secondColor, it.image.orEmpty(), it.dim, it.blur) },
    restore = { ChatWallpaper(WallpaperKind.valueOf(it[0] as String), it[1] as Long, it[2] as Long, (it[3] as String).takeIf(String::isNotEmpty), it[4] as Int, it[5] as Int) })

@Composable internal fun WallpaperEditor(viewModel: PreferencesViewModel, key: String?, allowTelegram: Boolean = true, onDismiss: () -> Unit) {
    val appearance = LocalAppearance.current
    var draft by rememberSaveable(key, stateSaver = WallpaperSaver) { mutableStateOf(appearance.wallpaperFor(key)) }
    var busy by remember { mutableStateOf(false) }
    var telegramBackground by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var color by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            busy = true; error = null
            try { val file = viewModel.wallpaperFiles.importImage(uri); draft = draft.copy(kind = WallpaperKind.Image, image = file) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { error = "Unable to read this image. Choose a smaller image or a supported format." }
            finally { busy = false }
        }
    }
    DefaultDialog(if (key == null) "Chat background" else "This chat’s background", onDismiss) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            AppearancePreview(draft)
            if (key != null) CompactSettingsRow("Use global background", icon = SettingsIcons.Palette, enabled = !busy) { viewModel.saveWallpaper(key, null); viewModel.personalization.flush(); onDismiss() }
            SettingsSegments("Background", listOf("Default", "Black", "Solid"), when (draft.kind) { WallpaperKind.Default -> 0; WallpaperKind.Black -> 1; WallpaperKind.Solid -> 2; else -> -1 }) { index -> draft = draft.copy(kind = listOf(WallpaperKind.Default, WallpaperKind.Black, WallpaperKind.Solid)[index]) }
            SettingsSegments("Patterns", listOf("Gradient", "Dots", "Lines", "Grid"), listOf(WallpaperKind.Gradient, WallpaperKind.Dots, WallpaperKind.Lines, WallpaperKind.Grid).indexOf(draft.kind)) { index -> draft = draft.copy(kind = listOf(WallpaperKind.Gradient, WallpaperKind.Dots, WallpaperKind.Lines, WallpaperKind.Grid)[index]) }
            CompactSettingsRow("Primary color", hex(draft.color), icon = SettingsIcons.Palette) { color = 0 }
            if (draft.kind == WallpaperKind.Gradient) CompactSettingsRow("Second color", hex(draft.secondColor), icon = SettingsIcons.Palette) { color = 1 }
            CompactSettingsRow("Choose photo", icon = SettingsIcons.User, enabled = !busy) { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
            if (allowTelegram) CompactSettingsRow("Use Telegram Background", icon = SettingsIcons.Palette, enabled = !busy) { telegramBackground = true }
            SettingsValueSlider("Brightness", "${100 - draft.dim}%", (90 - draft.dim) / 5, 19) { draft = draft.copy(dim = 90 - it * 5) }
            SettingsValueSlider("Blur", "${draft.blur}", draft.blur / 4, 5) { draft = draft.copy(blur = it * 4) }
            if (draft.kind != WallpaperKind.Image) SettingsNote("Blur softens built-in pattern contrast; solid colors stay flat.")
            error?.let { SettingsNote(it) }
            if (busy) SettingsNote("Preparing image…")
            CompactSettingsRow(if (key == null) "Reset to Default" else "Reset to global", icon = VectorIcons.Refresh, enabled = !busy) {
                viewModel.saveWallpaper(key, if (key == null) ChatWallpaper() else null); viewModel.personalization.flush(); onDismiss()
            }
        }
        DefaultAction("Apply", { viewModel.saveWallpaper(key, draft); viewModel.personalization.flush(); onDismiss() }, enabled = !busy, emphasized = true)
    }
    color?.let { index -> ColorPickerDialog("Wallpaper color", if (index == 0) draft.color else draft.secondColor, { color = null }) {
        draft = if (index == 0) draft.copy(color = it, kind = if (draft.kind == WallpaperKind.Default) WallpaperKind.Solid else draft.kind) else draft.copy(secondColor = it); color = null
    } }
    if (telegramBackground) TelegramBackgroundPicker(viewModel, key, { telegramBackground = false }) { draft = it; telegramBackground = false }
}

@Composable internal fun AppearancePreview(
    wallpaper: ChatWallpaper, height: Dp = 172.dp, selected: AppearanceTarget? = null,
    onSelect: ((AppearanceTarget) -> Unit)? = null,
) {
    val appearance = LocalAppearance.current
    val colors = DefaultDesign.colors
    val shape = RoundedCornerShape(18.dp)
    val motion = VectorMotionSpec.strength(appearance)
    val backdrop = animateFloatAsState(if (selected != null && selected != AppearanceTarget.Background) motion else 0f,
        VectorMotionSpec.menuTravel(selected != null, 1f, appearance), label = "Appearance backdrop blur")
    val foreground = animateFloatAsState(if (selected == AppearanceTarget.Background) motion else 0f,
        VectorMotionSpec.menuTravel(selected != null, 1f, appearance), label = "Appearance message blur")
    Box(Modifier.fillMaxWidth().heightIn(min = height).clip(shape).background(colors.base)
        .appearanceTarget(AppearanceTarget.Background, selected, onSelect, shape)) {
        Box(Modifier.matchParentSize().spatialBackdropBlur { backdrop.value }) {
            if (wallpaper.kind == WallpaperKind.Default && (appearance.appBackground == AppBackground.Aurora && !appearance.amoledBlack ||
                    !colors.isWhite && appearance.canvasBackground == AppBackground.Default)) {
                AuroraField(Modifier.matchParentSize(), static = true)
            }
            ChatWallpaperSurface(wallpaper, Modifier.matchParentSize())
        }
        Column(Modifier.fillMaxWidth().spatialBackdropBlur { foreground.value }.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(when (appearance.chatDensity) { 0 -> 4.dp; 2 -> 12.dp; else -> 8.dp })) {
            listOf(false to "Make yourself at home.", true to "Same Default, your style.").forEach { (outgoing, text) ->
                val bubble = if (outgoing) AppearanceTarget.Outgoing else AppearanceTarget.Incoming
                val body = if (outgoing) AppearanceTarget.OutgoingText else AppearanceTarget.IncomingText
                val bubbleShape = DefaultDesign.messageShape(MessageGroupPosition.SINGLE, outgoing) as RoundedCornerShape
                // The normal single-message corners are equal. Keep the same production geometry.
                val radius = with(LocalDensity.current) { bubbleShape.topStart.toPx(Size.Zero, this).toDp() }
                val animatedRadius by animateDpAsState(radius, VectorMotionSpec.transition(appearance), label = "Preview bubble corners")
                val animatedShape = RoundedCornerShape(animatedRadius)
                val fill by animateColorAsState(messageBackground(outgoing), VectorMotionSpec.transition(appearance), label = "Preview bubble color")
                val ink by animateColorAsState(messageForeground(outgoing), VectorMotionSpec.transition(appearance), label = "Preview message color")
                Column(Modifier.align(if (outgoing) Alignment.End else Alignment.Start).widthIn(max = 260.dp)
                    .clip(animatedShape).background(fill)
                    .appearanceSelection(bubble == selected || selected == AppearanceTarget.Both, animatedShape)
                    .then(if (onSelect == null) Modifier else Modifier.pointerInput(bubble, onSelect) {
                        detectTapGestures { onSelect(bubble) }
                    })
                    .padding(horizontal = 10.dp, vertical = 7.dp)) {
                    Text(text, style = messageTypography(outgoing),
                        color = accentForSurface(ink, fill.copy(alpha = 1f)),
                        modifier = Modifier.appearanceTarget(body, selected, onSelect, RoundedCornerShape(4.dp)))
                    Row(Modifier.align(Alignment.End).appearanceTarget(bubble, selected, onSelect, RoundedCornerShape(4.dp)),
                        horizontalArrangement = Arrangement.End) {
                        Text(if (outgoing) "10:42  ✓✓" else "10:41", style = MaterialTheme.typography.labelSmall,
                            color = accentForSurface(ink.copy(alpha = 1f), fill.copy(alpha = 1f)).copy(alpha = .8f))
                    }
                }
            }
        }
        if (selected == AppearanceTarget.Background) {
            Box(Modifier.matchParentSize().border(1.dp, colors.accent, shape))
        }
    }
}

@Composable
internal fun Modifier.appearanceTarget(
    target: AppearanceTarget, selected: AppearanceTarget?, action: ((AppearanceTarget) -> Unit)?, shape: Shape,
): Modifier {
    if (action == null) return this
    return appearanceSelection(target == selected, shape).selectable(target == selected, role = Role.Button) { action(target) }
        .semantics { contentDescription = "Customize ${target.label.lowercase()}" }
}

@Composable
private fun Modifier.appearanceSelection(selected: Boolean, shape: Shape): Modifier {
    val appearance = LocalAppearance.current
    val colors = DefaultDesign.colors
    val outline by animateColorAsState(if (selected) colors.accent else Color.Transparent,
        VectorMotionSpec.feedback(appearance), label = "Appearance selection")
    return border(1.dp, outline, shape)
}
