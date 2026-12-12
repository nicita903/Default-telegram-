package com.vector.messenger.feature

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import com.vector.messenger.design.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable internal fun InteractivePersonalizationPage(vm: PreferencesViewModel, onNavigate: (String) -> Unit, focus: String) {
    val a = LocalAppearance.current
    val list = rememberLazyListState()
    var chatColors by rememberSaveable { mutableStateOf(false) }
    var inputColors by rememberSaveable { mutableStateOf(false) }
    var general by rememberSaveable { mutableStateOf(false) }
    var colorKey by remember { mutableStateOf<String?>(null) }
    var customColor by remember { mutableStateOf<Pair<String, Long>?>(null) }
    var reset by remember { mutableStateOf<String?>(null) }
    var imageBusy by remember { mutableStateOf(false) }
    var telegramBackground by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            imageBusy = true; error = null
            try { val name = vm.wallpaperFiles.importImage(uri); vm.saveWallpaper(null, vm.personalization.state.value.wallpaper.copy(kind = WallpaperKind.Image, image = name)) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { error = "This image could not be opened. Try another photo." }
            finally { imageBusy = false }
        }
    }
    fun c(change: (ComposerAppearance) -> ComposerAppearance) = vm.appearance { it.copy(composer = change(it.composer)) }
    fun setColor(key: String, value: Long?) { vm.appearance { when (key) {
        "accent" -> it.copy(customAccent = value)
        "app" -> it.copy(appBackground = AppBackground.Custom, customBackground = value ?: 0xFF121316, amoledBlack = false)
        "wall" -> it.copy(wallpaper = it.wallpaper.copy(kind = WallpaperKind.Solid, color = value ?: 0xFF101722))
        "incoming" -> it.copy(incomingBubble = value); "outgoing" -> it.copy(outgoingBubble = value)
        "incomingText" -> it.copy(incomingText = value); "outgoingText" -> it.copy(outgoingText = value)
        "input" -> it.copy(composer = it.composer.copy(background = value)); "inputText" -> it.copy(composer = it.composer.copy(text = value))
        "placeholder" -> it.copy(composer = it.composer.copy(placeholder = value)); "buttons" -> it.copy(composer = it.composer.copy(buttons = value))
        "primary" -> it.copy(composer = it.composer.copy(primary = value)); else -> it.copy(composer = it.composer.copy(send = value))
    } } }
    fun currentColor(key: String): Long? = when (key) {
        "accent" -> a.customAccent; "app" -> a.customBackground; "wall" -> a.wallpaper.color
        "incoming" -> a.incomingBubble; "outgoing" -> a.outgoingBubble; "incomingText" -> a.incomingText; "outgoingText" -> a.outgoingText
        "input" -> a.composer.background; "inputText" -> a.composer.text; "placeholder" -> a.composer.placeholder
        "buttons" -> a.composer.buttons; "primary" -> a.composer.primary; else -> a.composer.send
    }
    LaunchedEffect(Unit) { vm.cleanupWallpapers() }
    DisposableEffect(vm) { onDispose { vm.personalization.flush() } }
    LaunchedEffect(focus) {
        val other = focus in listOf("app_background", "amoled", "effects", "interface", "typography", "density", "reset_appearance")
        if (other) general = true
        if (focus.isNotEmpty()) list.scrollToItem(when {
            focus == "motion" || focus in motionSettings -> 10
            focus.startsWith("composer") -> 7
            other -> 9
            focus == "chat_background" -> 1
            focus == "messages" -> 2
            focus == "accent" -> 3
            else -> 0
        })
    }
    AppearancePageBackdrop {
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), state = list, contentPadding = PaddingValues(bottom = 24.dp)) {
        stickyHeader(key = "chat-preview") {
            StickyAppearancePreview {
                SettingsHeading("01. Chat Appearance")
                AppearancePreview(a.wallpaper, height = 172.dp)
            }
        }
        item("chat-background") {
            AppearanceThemeSelector(a.theme) { theme ->
                vm.appearance { it.copy(theme = theme) }
                vm.personalization.flush()
            }
            SettingsHeading("Chat background")
            val presets = listOf("Default" to ChatWallpaper(), "AMOLED" to ChatWallpaper(WallpaperKind.Black, dim = 0),
                "Graphite" to ChatWallpaper(WallpaperKind.Solid, 0xFF121316), "Midnight" to ChatWallpaper(WallpaperKind.Solid, 0xFF0B1220),
                "Carbon" to ChatWallpaper(WallpaperKind.Solid, 0xFF15181C), "Obsidian" to ChatWallpaper(WallpaperKind.Solid, 0xFF171514),
                "Gradient" to ChatWallpaper(WallpaperKind.Gradient), "Dots" to ChatWallpaper(WallpaperKind.Dots),
                "Lines" to ChatWallpaper(WallpaperKind.Lines), "Grid" to ChatWallpaper(WallpaperKind.Grid))
            Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                presets.forEach { (name, wallpaper) -> Column(Modifier.width(68.dp).selectable(a.wallpaper.kind == wallpaper.kind && a.wallpaper.color == wallpaper.color, role = Role.RadioButton) { vm.saveWallpaper(null, wallpaper) }, horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(10.dp)).background(DefaultDesign.colors.panel)) {
                        ChatWallpaperSurface(wallpaper, Modifier.matchParentSize())
                        if (a.wallpaper.kind == wallpaper.kind && a.wallpaper.color == wallpaper.color) DesignIcon(VectorIcons.Check, null, Modifier.align(Alignment.BottomEnd).padding(4.dp).size(16.dp), tint = DefaultDesign.colors.accent)
                    }
                    Text(name, Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.labelSmall, color = DefaultDesign.colors.secondary)
                } }
            }
            CompactSettingsRow("Custom color", icon = SettingsIcons.Palette) { colorKey = "wall" }
            CompactSettingsRow(if (imageBusy) "Preparing photo…" else "Choose photo", icon = SettingsIcons.User, enabled = !imageBusy) { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
            CompactSettingsRow("Use Telegram Background", icon = SettingsIcons.Palette) { telegramBackground = true }
            SettingsValueSlider("Background dimming", "${a.wallpaper.dim}%", a.wallpaper.dim / 5, 19) { n -> vm.appearance { it.copy(wallpaper = it.wallpaper.copy(dim = n * 5)) } }
            if (a.wallpaper.kind == WallpaperKind.Image) SettingsValueSlider("Image blur", "${a.wallpaper.blur}", a.wallpaper.blur / 4, 5) { n -> vm.appearance { it.copy(wallpaper = it.wallpaper.copy(blur = n * 4)) } }
            error?.let { SettingsNote(it) }
        }
        item("message-shape") {
            SettingsHeading("Messages")
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup()) {
                listOf(0 to "Sharp", 3 to "Slight", 1 to "Default", 2 to "Soft", 4 to "Rounded").forEach { (index, label) ->
                    Column(Modifier.width(64.dp).heightIn(min = 70.dp).selectable(a.bubbleCorners == index, role = Role.RadioButton) { vm.appearance { it.copy(bubbleCorners = index) } }.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        CompositionLocalProvider(LocalAppearance provides a.copy(bubbleCorners = index)) {
                            Box(Modifier.size(42.dp, 28.dp).clip(DefaultDesign.messageShape(MessageGroupPosition.SINGLE, true)).background(if (a.bubbleCorners == index) DefaultDesign.colors.accent else DefaultDesign.colors.raised))
                        }
                        Text(label, Modifier.padding(top = 6.dp), color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            val size = a.messageSp ?: when (a.messageTextSize) { 0 -> 14; 2 -> 18; else -> 16 }
            SettingsValueSlider("Text size", "$size sp", size - 14, 7) { n -> vm.appearance { it.copy(messageSp = n + 14) } }
            SettingsValueSlider("Bubble transparency", "${100 - (a.bubbleOpacity ?: 100)}%", (100 - (a.bubbleOpacity ?: 100)) / 5, 6) { n -> vm.appearance { it.copy(bubbleOpacity = 100 - n * 5) } }
            CompactSettingsRow("Message colors", if (chatColors) "Hide" else "Customize", icon = SettingsIcons.Palette) { chatColors = !chatColors }
            if (chatColors) listOf("incoming" to "Incoming bubble", "outgoing" to "Outgoing bubble", "incomingText" to "Incoming text", "outgoingText" to "Outgoing text").forEach { (key, title) ->
                CompactSettingsRow(title, currentColor(key)?.let(::appearanceHex) ?: "Default", icon = SettingsIcons.Palette) { colorKey = key }
            }
            if (chatColors) SettingsNote("Text colors are adjusted for readable contrast when needed.")
        }
        item("accent") {
            SettingsHeading("Accent")
            Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup()) {
                AccentPalette.forEachIndexed { index, preset -> ColorSwatch(preset.name, Color(preset.argb), a.customAccent == null && a.accent == index) { vm.appearance { it.copy(accent = index, customAccent = null) } } }
            }
            CompactSettingsRow("Custom accent", a.customAccent?.let(::appearanceHex) ?: "Choose", icon = SettingsIcons.Palette) { colorKey = "accent" }
        }
        item("chat-reset") { CompactSettingsRow("Reset Chat Appearance", icon = VectorIcons.Refresh) { reset = "chat" } }
        item("chat-gap") { Spacer(Modifier.height(20.dp)) }
        stickyHeader(key = "composer-preview") {
            StickyAppearancePreview {
                SettingsHeading("02. Message Input")
                ComposerAppearancePreview(vm)
            }
        }
        item("composer-style") {
            SettingsHeading("Composer style")
            Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ComposerStyle.entries.forEach { style -> Column(Modifier.weight(1f).selectable(a.composer.style == style, role = Role.RadioButton) { c { it.copy(style = style) } }.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.fillMaxWidth().height(28.dp).clip(RoundedCornerShape(if (style == ComposerStyle.Adaptive) 16.dp else 10.dp)).background(if (style == a.composer.style) DefaultDesign.colors.accent.copy(alpha = .25f) else DefaultDesign.colors.raised))
                    Text(if (style == ComposerStyle.Adaptive) "Adaptive Composer" else "Message Composer", Modifier.padding(top = 8.dp), color = DefaultDesign.colors.text, style = MaterialTheme.typography.labelMedium)
                } }
            }
            if (a.composer.style == ComposerStyle.Message) SettingsSegments("Draft position", listOf("Above buttons", "Below buttons"), if (a.composer.draftBelow) 1 else 0) { n -> c { it.copy(draftBelow = n == 1) } }
            CompactSettingsRow("Restore original layout", icon = VectorIcons.Refresh) { c { it.withOrder(if (it.style == ComposerStyle.Message) DefaultMessageComposerOrder else DefaultComposerOrder).copy(draftBelow = false) } }
            SettingsSegments("Button size", listOf("Compact", "Default", "Large"), a.composer.buttonSize) { n -> c { it.copy(buttonSize = n) } }
            SettingsValueSlider("Corners", a.composer.radius?.toString() ?: "Default", ((a.composer.radius ?: 24) - 6) / 2, 12) { n -> c { it.copy(radius = 6 + n * 2) } }
            SettingsValueSlider("Background transparency", "${100 - (a.composer.opacity ?: 88)}%", (100 - (a.composer.opacity ?: 88)) / 2, 16) { n -> c { it.copy(opacity = 100 - n * 2) } }
            CompactSettingsRow("Composer colors", if (inputColors) "Hide" else "Customize", icon = SettingsIcons.Palette) { inputColors = !inputColors }
            if (inputColors) listOf("input" to "Input background", "inputText" to "Input text", "placeholder" to "Placeholder", "buttons" to "Attachment & emoji", "primary" to "Primary action", "send" to "Send button").forEach { (key, title) ->
                CompactSettingsRow(title, currentColor(key)?.let(::appearanceHex) ?: "Inherited", icon = SettingsIcons.Palette) { colorKey = key }
            }
        }
        item("composer-reset") { CompactSettingsRow("Reset Message Input", icon = VectorIcons.Refresh) { reset = "composer" } }
        item("general") {
            CompactSettingsRow("Other appearance settings", if (general) "Hide" else "Show", icon = SettingsIcons.Controls) { general = !general }
            if (general) {
                Row(Modifier.horizontalScroll(rememberScrollState())) { AppBackground.entries.forEach { preset -> DefaultAction(preset.name, { if (preset == AppBackground.Custom) colorKey = "app" else vm.appearance { it.copy(appBackground = preset, amoledBlack = preset == AppBackground.Amoled) } }, compact = true) } }
                if (a.theme == AppTheme.White) SettingsNote("White uses a white canvas. Aurora adds a subtle tint. Other application backgrounds apply in Dark.")
                SettingsSegments("Glass surfaces", listOf("Off", "Subtle", "Standard"), if (a.interfaceStyle != InterfaceStyle.AuroraGlass) 0 else a.transparency) { n -> vm.appearance { it.copy(interfaceStyle = if (n == 0) InterfaceStyle.Standard else InterfaceStyle.AuroraGlass, transparency = n) } }
                SettingsSegments("Animations", listOf("Reduced", "Default"), if (a.reducedMotion) 0 else 1) { n -> vm.appearance { it.copy(reducedMotion = n == 0, intensity = if (n == 0) 35 else 100) } }
                SettingsValueSlider("Interface text size", "${a.typeScale}%", a.typeScale - 85, 46) { n -> vm.appearance { it.copy(typeScale = 85 + n) } }
                SettingsSegments("Interface density", listOf("Compact", "Comfortable"), if (a.compact) 0 else 1) { n -> vm.appearance { it.copy(compact = n == 0) } }
                SettingsSegments("Message spacing", listOf("Compact", "Default", "Spacious"), a.chatDensity) { n -> vm.appearance { it.copy(chatDensity = n) } }
                CompactSettingsRow("Reset all appearance", icon = VectorIcons.Refresh) { reset = "all" }
            }
        }
        item("motion") { AppearanceMotion(vm, focus) }
        item("about") {
            CompactSettingsRow("About Default", icon = SettingsIcons.Controls) { onNavigate(SettingsRoutes.category("about")) }
        }
    }
    }
    colorKey?.let { key -> DefaultDialog("Choose color", { colorKey = null }) {
        Row(Modifier.horizontalScroll(rememberScrollState())) { (AccentPalette.map { it.argb } + listOf(0xFF121316L, 0xFFF0F3FFL)).forEach { color -> ColorSwatch(appearanceHex(color), Color(color), currentColor(key) == color) { setColor(key, color) } } }
        DefaultAction("Custom hex color", { customColor = key to (currentColor(key) ?: 0xFF7C8CFF); colorKey = null })
        DefaultAction("Reset this color", { setColor(key, null); colorKey = null })
        DefaultAction("Done", { colorKey = null })
    } }
    customColor?.let { (key, initial) -> ColorPickerDialog("Custom color", initial, { customColor = null }) { setColor(key, it); customColor = null } }
    if (telegramBackground) TelegramBackgroundPicker(vm, null, { telegramBackground = false }) { vm.saveWallpaper(null, it); vm.personalization.flush(); telegramBackground = false }
    reset?.let { target -> ConfirmSettingsAction("Reset ${if (target == "chat") "Chat Appearance" else if (target == "composer") "Message Input" else "Appearance"}?", "Only the selected appearance preferences will be reset.", { reset = null }) {
        if (target == "chat") vm.appearance { it.resetChatAppearance() } else if (target == "composer") c { ComposerAppearance() } else vm.resetAppearance()
        vm.personalization.flush(); vm.cleanupWallpapers(); reset = null
    } }
}

@Composable internal fun AppearanceThemeSelector(theme: AppTheme, select: (AppTheme) -> Unit) {
    SettingsSegments("Theme", AppTheme.entries.map { it.name }, theme.ordinal) { select(AppTheme.entries[it]) }
}

private val advancedMotionSettings = setOf("distance", "hold", "pull_distance", "sensitivity", "auto_lock", "lock_visible", "lock_feedback")
private val motionSettings = advancedMotionSettings + setOf("speed", "blur", "haptic", "modules", "pull", "dismiss", "fast")

@Composable
private fun AppearanceMotion(vm: PreferencesViewModel, focus: String) {
    val a = LocalAppearance.current
    var advanced by rememberSaveable { mutableStateOf(focus in advancedMotionSettings) }
    SettingsHeading("Motion & gestures")
    SettingsStepSlider("Animation speed", a.speed, listOf(50, 75, 100, 125, 150), "%") { value ->
        vm.appearance { it.copy(speed = value) }
    }
    SettingsStepSlider("Blur intensity", a.glassBlur, (0..3).toList(), names = listOf("Off", "Low", "Medium", "High")) { value ->
        vm.appearance { it.copy(glassBlur = value) }
    }
    SettingsSegments("Haptic feedback", listOf("Off", "Subtle", "Default"), if (a.haptics) a.hapticStrength else 0) { value ->
        vm.appearance { it.copy(haptics = value > 0, hapticStrength = value) }
    }
    SettingToggle("Module gestures", a.modules, vm::moduleGestures)
    SettingToggle("Pull-down search", a.pullSearch) { value -> vm.appearance { it.copy(pullSearch = value) } }
    SettingToggle("Swipe-down dismissal", a.dismissSearch) { value -> vm.appearance { it.copy(dismissSearch = value) } }
    SettingToggle("Fast Chat/Music switching", a.fastSearch) { value -> vm.appearance { it.copy(fastSearch = value) } }
    CompactSettingsRow("Advanced gestures", if (advanced) "Hide" else "Show", SettingsIcons.Controls) { advanced = !advanced }
    AnimatedVisibility(advanced, enter = expandVertically(VectorMotionSpec.transition(a)), exit = shrinkVertically(VectorMotionSpec.transition(a))) {
        Column {
            SettingsStepSlider("Swipe activation distance", a.distance, listOf(20, 28, 36, 48, 60), " dp") { value ->
                vm.appearance { it.copy(distance = value) }
            }
            SettingsStepSlider("Hold duration", a.hold, listOf(120, 180, 240, 320, 400), " ms") { value ->
                vm.appearance { it.copy(hold = value) }
            }
            SettingsStepSlider("Pull-down threshold", a.pullDistance, listOf(48, 60, 72, 96, 120), " dp") { value ->
                vm.appearance { it.copy(pullDistance = value) }
            }
            SettingsStepSlider("Horizontal swipe sensitivity", a.sensitivity, listOf(70, 85, 100, 120, 140), "%") { value ->
                vm.appearance { it.copy(sensitivity = value) }
            }
            SettingToggle("Automatic search locking", a.autoLock) { value -> vm.appearance { it.copy(autoLock = value) } }
            SettingToggle("Lock indicator visibility", a.lockVisible) { value -> vm.appearance { it.copy(lockVisible = value) } }
            SettingToggle("Lock feedback", a.elastic) { value -> vm.appearance { it.copy(elastic = value) } }
        }
    }
}
private fun appearanceHex(color: Long) = "#%06X".format(color and 0xFFFFFF)

private class AppearanceBackdrop(val layer: GraphicsLayer) { var origin by mutableStateOf(Offset.Zero) }
private val LocalAppearanceBackdrop = staticCompositionLocalOf<AppearanceBackdrop?> { null }
@Composable private fun AppearancePageBackdrop(content: @Composable () -> Unit) {
    val layer = rememberGraphicsLayer(); val backdrop = remember(layer) { AppearanceBackdrop(layer) }
    val a = LocalAppearance.current
    Box(Modifier.fillMaxSize().onGloballyPositioned { backdrop.origin = it.positionInRoot() }) {
        Box(Modifier.matchParentSize().drawWithContent { layer.record { this@drawWithContent.drawContent() }; drawLayer(layer) }.background(DefaultDesign.colors.base)) {
            if (a.canvasBackground == AppBackground.Aurora ||
                a.theme == AppTheme.Dark && a.canvasBackground == AppBackground.Default) {
                AuroraField(Modifier.matchParentSize(), static = true)
            }
        }
        CompositionLocalProvider(LocalAppearanceBackdrop provides backdrop, content = content)
    }
}
/** Pinned content paints the exact page-background pixels at its position, rather than a card
 * or a separate mini Aurora field. Scrolling settings are occluded with no surface boundary. */
@Composable private fun StickyAppearancePreview(content: @Composable ColumnScope.() -> Unit) {
    val backdrop = LocalAppearanceBackdrop.current
    var offset by remember { mutableStateOf(Offset.Zero) }
    Column(Modifier.fillMaxWidth().onGloballyPositioned { offset = it.positionInRoot() - (backdrop?.origin ?: Offset.Zero) }
        .drawWithContent { if (backdrop != null) clipRect { translate(left = -offset.x, top = -offset.y) { drawLayer(backdrop.layer) } }; drawContent() }
        .padding(bottom = 8.dp), content = content)
}
