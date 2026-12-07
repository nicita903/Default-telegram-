package com.vector.messenger.feature

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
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
import androidx.compose.ui.unit.dp
import com.vector.messenger.design.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun PersonalizationSettings(viewModel: PreferencesViewModel, onNavigate: (String) -> Unit, focus: String) {
    val appearance = LocalAppearance.current
    val list = rememberLazyListState()
    var wallpaper by remember { mutableStateOf(false) }
    var custom by remember { mutableStateOf<String?>(null) }
    var backgrounds by remember { mutableStateOf(false) }
    var reset by remember { mutableStateOf(false) }
    LaunchedEffect(focus) {
        list.scrollToItem(when (focus) { "app_background", "amoled" -> 2; "chat_background" -> 3; "messages", "density" -> 4; "effects", "interface", "typography" -> 5; "reset_appearance" -> 6; else -> 0 })
    }
    LaunchedEffect(Unit) { viewModel.cleanupWallpapers() }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 20.dp), state = list, contentPadding = PaddingValues(bottom = 28.dp)) {
        item("preview") { AppearancePreview(appearance.wallpaper) }
        item("accent") {
            SettingsHeading("Accent Color")
            FlowRow(Modifier.fillMaxWidth().selectableGroup(), maxItemsInEachRow = 7) {
                AccentPalette.forEachIndexed { index, preset ->
                    ColorSwatch(preset.name, Color(preset.argb), appearance.customAccent == null && appearance.accent == index) {
                        viewModel.appearance { it.copy(accent = index, customAccent = null) }
                    }
                }
            }
            CompactSettingsRow("Custom color", appearance.customAccent?.let { hex(it) } ?: "Choose", icon = SettingsIcons.Palette) { custom = "accent" }
        }
        item("background") {
            SettingsHeading("Application Background")
            CompactSettingsRow("Background", if (appearance.amoledBlack) "AMOLED" else appearance.appBackground.name, icon = SettingsIcons.Palette) { backgrounds = true }
        }
        item("wallpaper") {
            SettingsHeading("Chat Background")
            CompactSettingsRow("Global chat background", appearance.wallpaper.kind.name, icon = SettingsIcons.User) { wallpaper = true }
        }
        item("messages") {
            SettingsHeading("Messages")
            SettingsSegments("Message text size", listOf("Small", "Default", "Large"), appearance.messageTextSize) { index -> viewModel.appearance { it.copy(messageTextSize = index) } }
            SettingsSegments("Bubble corners", listOf("Sharp", "Default", "Soft"), appearance.bubbleCorners) { index -> viewModel.appearance { it.copy(bubbleCorners = index) } }
            SettingsSegments("Bubble tint", listOf("Neutral", "Accent"), appearance.bubbleTint) { index -> viewModel.appearance { it.copy(bubbleTint = index) } }
            SettingsSegments("Chat density", listOf("Compact", "Default", "Spacious"), appearance.chatDensity) { index -> viewModel.appearance { it.copy(chatDensity = index) } }
        }
        item("effects") {
            SettingsHeading("Visual Effects")
            CompactSettingsRow("Aurora Glass", checked = appearance.interfaceStyle == InterfaceStyle.AuroraGlass, icon = SettingsIcons.Palette) {
                viewModel.appearance { it.copy(interfaceStyle = if (it.interfaceStyle == InterfaceStyle.AuroraGlass) InterfaceStyle.Standard else InterfaceStyle.AuroraGlass) }
            }
            SettingsSegments("Interface transparency", listOf("Off", "Subtle", "Standard"), appearance.transparency) { index -> viewModel.appearance { it.copy(transparency = index) } }
            SettingsSegments("Animation intensity", listOf("Reduced", "Default"), if (appearance.reducedMotion || appearance.intensity < 100) 0 else 1) { index ->
                viewModel.appearance { it.copy(reducedMotion = index == 0, intensity = if (index == 0) 35 else 100) }
            }
            SettingsSegments("Haptic feedback", listOf("Off", "Subtle", "Default"), if (!appearance.haptics) 0 else appearance.hapticStrength) { index -> viewModel.appearance { it.copy(haptics = index > 0, hapticStrength = index) } }
            SettingsValueSlider("Interface text size", "${appearance.typeScale}%", appearance.typeScale - 85, 46) { index -> viewModel.appearance { it.copy(typeScale = 85 + index) } }
            SettingsSegments("Interface density", listOf("Compact", "Comfortable"), if (appearance.compact) 0 else 1) { index -> viewModel.appearance { it.copy(compact = index == 0) } }
            CompactSettingsRow("Motion & Gestures", icon = SettingsIcons.Controls) { onNavigate(SettingsRoutes.category("motion")) }
        }
        item("reset") {
            SettingsHeading("Reset Appearance")
            CompactSettingsRow("Reset appearance", icon = VectorIcons.Refresh) { reset = true }
            SettingsNote("Local appearance only. Individual chat backgrounds and gesture settings are retained.")
        }
        item("about") { CompactSettingsRow("About Default", icon = SettingsIcons.Controls) { onNavigate(SettingsRoutes.category("about")) } }
    }
    if (backgrounds) DefaultDialog("Application background", { backgrounds = false }) {
        LazyColumn(Modifier.heightIn(max = 400.dp)) {
            items(AppBackground.entries, key = { it.name }) { preset ->
                SettingsRadioRow(if (preset == AppBackground.Amoled) "AMOLED" else preset.name,
                    (if (appearance.amoledBlack) AppBackground.Amoled else appearance.appBackground) == preset) {
                    if (preset == AppBackground.Custom) { backgrounds = false; custom = "background" }
                    else { viewModel.appearance { it.copy(appBackground = preset, amoledBlack = preset == AppBackground.Amoled) }; backgrounds = false }
                }
            }
        }
    }
    custom?.let { target -> ColorPickerDialog(if (target == "accent") "Custom accent" else "Custom background",
        if (target == "accent") appearance.customAccent ?: AccentPalette[appearance.accent].argb else appearance.customBackground,
        { custom = null }) { color ->
        viewModel.appearance { if (target == "accent") it.copy(customAccent = color) else it.copy(appBackground = AppBackground.Custom, customBackground = color, amoledBlack = false) }; custom = null
    } }
    if (wallpaper) WallpaperEditor(viewModel, null, onDismiss = { wallpaper = false })
    if (reset) ConfirmSettingsAction("Reset appearance?", "Reset colors, global background, message styling and visual effects. Individual chat backgrounds, gestures, accounts and messages stay intact.", { reset = false }) { viewModel.resetAppearance(); reset = false }
}

private fun hex(color: Long) = "#%06X".format(color and 0xFFFFFF)
@Composable private fun ColorSwatch(label: String, color: Color, selected: Boolean, choose: () -> Unit) {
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

@Composable internal fun WallpaperEditor(viewModel: PreferencesViewModel, key: String?, onDismiss: () -> Unit) {
    val appearance = LocalAppearance.current
    var draft by rememberSaveable(key, stateSaver = WallpaperSaver) { mutableStateOf(appearance.wallpaperFor(key)) }
    var busy by remember { mutableStateOf(false) }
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
            if (key != null) CompactSettingsRow("Use global background", icon = SettingsIcons.Palette, enabled = !busy) { viewModel.saveWallpaper(key, null); onDismiss() }
            SettingsSegments("Background", listOf("Default", "Black", "Solid"), when (draft.kind) { WallpaperKind.Default -> 0; WallpaperKind.Black -> 1; WallpaperKind.Solid -> 2; else -> -1 }) { index -> draft = draft.copy(kind = listOf(WallpaperKind.Default, WallpaperKind.Black, WallpaperKind.Solid)[index]) }
            SettingsSegments("Patterns", listOf("Gradient", "Dots", "Lines", "Grid"), listOf(WallpaperKind.Gradient, WallpaperKind.Dots, WallpaperKind.Lines, WallpaperKind.Grid).indexOf(draft.kind)) { index -> draft = draft.copy(kind = listOf(WallpaperKind.Gradient, WallpaperKind.Dots, WallpaperKind.Lines, WallpaperKind.Grid)[index]) }
            CompactSettingsRow("Primary color", hex(draft.color), icon = SettingsIcons.Palette) { color = 0 }
            if (draft.kind == WallpaperKind.Gradient) CompactSettingsRow("Second color", hex(draft.secondColor), icon = SettingsIcons.Palette) { color = 1 }
            CompactSettingsRow("Choose photo", icon = SettingsIcons.User, enabled = !busy) { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
            SettingsValueSlider("Brightness", "${100 - draft.dim}%", (90 - draft.dim) / 5, 19) { draft = draft.copy(dim = 90 - it * 5) }
            SettingsValueSlider("Blur", "${draft.blur}", draft.blur / 4, 5) { draft = draft.copy(blur = it * 4) }
            if (draft.kind != WallpaperKind.Image) SettingsNote("Blur softens built-in pattern contrast; solid colors stay flat.")
            error?.let { SettingsNote(it) }
            if (busy) SettingsNote("Preparing image…")
            CompactSettingsRow(if (key == null) "Reset to Default" else "Reset to global", icon = VectorIcons.Refresh, enabled = !busy) {
                viewModel.saveWallpaper(key, if (key == null) ChatWallpaper() else null); onDismiss()
            }
        }
        DefaultAction("Apply", { viewModel.saveWallpaper(key, draft); onDismiss() }, enabled = !busy, emphasized = true)
    }
    color?.let { index -> ColorPickerDialog("Wallpaper color", if (index == 0) draft.color else draft.secondColor, { color = null }) {
        draft = if (index == 0) draft.copy(color = it, kind = if (draft.kind == WallpaperKind.Default) WallpaperKind.Solid else draft.kind) else draft.copy(secondColor = it); color = null
    } }
}

@Composable private fun AppearancePreview(wallpaper: ChatWallpaper) {
    val appearance = LocalAppearance.current
    Box(Modifier.fillMaxWidth().height(146.dp).padding(top = 12.dp).clip(RoundedCornerShape(18.dp)).background(DefaultDesign.colors.base)) {
        ChatWallpaperSurface(wallpaper, Modifier.matchParentSize())
        Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("A little more you.", Modifier.clip(DefaultDesign.messageShape(MessageGroupPosition.SINGLE, false)).background(DefaultDesign.colors.panel).padding(10.dp),
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = MaterialTheme.typography.bodyLarge.fontSize * when (appearance.messageTextSize) { 0 -> .9f; 2 -> 1.125f; else -> 1f }), color = DefaultDesign.colors.text)
            Text("Same Default.", Modifier.align(Alignment.End).clip(DefaultDesign.messageShape(MessageGroupPosition.SINGLE, true)).background(DefaultDesign.colors.outgoing).padding(10.dp),
                style = MaterialTheme.typography.bodyLarge, color = DefaultDesign.colors.text)
        }
    }
}
