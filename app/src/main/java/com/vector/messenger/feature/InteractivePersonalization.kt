package com.vector.messenger.feature

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.vector.messenger.design.*
import kotlinx.coroutines.launch

internal enum class AppearanceTarget(val label: String) {
    Theme("Theme colors"), Background("Chat background"), Incoming("Incoming message"),
    Outgoing("Outgoing message"), IncomingText("Incoming text"), OutgoingText("Outgoing text"), Both("Both messages"),
    Composer("Composer background"), Attachment("Attachment button"), Emoji("Emoji button"),
    Action("Action button"), Keyboard("Keyboard button");

    val isConversation get() = this in Background..Both
    val isComposer get() = this >= Composer
}

@OptIn(ExperimentalFoundationApi::class)
@Composable internal fun InteractivePersonalizationPage(vm: PreferencesViewModel, onNavigate: (String) -> Unit, focus: String) {
    val a = LocalAppearance.current
    val list = rememberLazyListState()
    val haptic = LocalHapticFeedback.current
    val editorClearance = with(LocalDensity.current) { 72.dp.roundToPx() }
    var target by rememberSaveable { mutableStateOf<AppearanceTarget?>(null) }
    var colorKey by rememberSaveable { mutableStateOf<String?>(null) }
    var customColor by rememberSaveable { mutableStateOf<String?>(null) }
    var reset by rememberSaveable { mutableStateOf<String?>(null) }
    var imageBusy by remember { mutableStateOf(false) }
    var telegramBackground by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var previewDraft by rememberSaveable { mutableStateOf("") }
    var previewSendOverride by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val previewSend = previewSendOverride ?: previewDraft.isNotBlank()
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            imageBusy = true; error = null
            try {
                val name = vm.wallpaperFiles.importImage(uri)
                vm.saveWallpaper(null, vm.personalization.state.value.wallpaper.copy(kind = WallpaperKind.Image, image = name))
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { error = "This image could not be opened. Try another photo." }
            finally { imageBusy = false }
        }
    }
    fun select(next: AppearanceTarget?) {
        if (target == next) return
        if (a.haptics && next != null) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        target = next
        colorKey = null
        if (next == null) vm.personalization.flush()
    }

    fun c(change: (ComposerAppearance) -> ComposerAppearance) = vm.appearance { it.copy(composer = change(it.composer)) }
    fun setColor(key: String, value: Long?) { vm.appearance { when (key) {
        "accent" -> it.copy(customAccent = value)
        "app" -> it.copy(appBackground = if (value == null) AppBackground.Default else AppBackground.Custom,
            customBackground = value ?: it.customBackground, amoledBlack = false)
        "wall" -> {
            val wallpaper = it.wallpaper
            val kind = when (wallpaper.kind) {
                WallpaperKind.Gradient, WallpaperKind.Dots, WallpaperKind.Lines, WallpaperKind.Grid -> wallpaper.kind
                else -> WallpaperKind.Solid
            }
            it.copy(wallpaper = wallpaper.copy(kind = kind, color = value ?: ChatWallpaper().color))
        }
        "second" -> it.copy(wallpaper = it.wallpaper.copy(secondColor = value ?: ChatWallpaper().secondColor))
        "incoming" -> it.copy(incomingBubble = value); "outgoing" -> it.copy(outgoingBubble = value)
        "incomingText" -> it.copy(incomingText = value); "outgoingText" -> it.copy(outgoingText = value)
        "bothBubbles" -> it.copy(incomingBubble = value, outgoingBubble = value)
        "bothText" -> it.copy(incomingText = value, outgoingText = value)
        "input" -> it.copy(composer = it.composer.copy(background = value)); "inputText" -> it.copy(composer = it.composer.copy(text = value))
        "placeholder" -> it.copy(composer = it.composer.copy(placeholder = value))
        "buttons" -> it.copy(composer = it.composer.copy(buttons = value))
        "attachment" -> it.copy(composer = it.composer.copy(attachmentColor = value))
        "emoji" -> it.copy(composer = it.composer.copy(emojiColor = value))
        "keyboard" -> it.copy(composer = it.composer.copy(keyboardColor = value))
        "primary" -> it.copy(composer = it.composer.copy(primary = value))
        "send" -> it.copy(composer = it.composer.copy(send = value))
        else -> it
    } } }
    fun currentColor(key: String): Long? = when (key) {
        "accent" -> a.customAccent; "app" -> a.customBackground; "wall" -> a.wallpaper.color; "second" -> a.wallpaper.secondColor
        "incoming" -> a.incomingBubble; "outgoing" -> a.outgoingBubble; "incomingText" -> a.incomingText; "outgoingText" -> a.outgoingText
        "bothBubbles" -> a.incomingBubble.takeIf { it == a.outgoingBubble }
        "bothText" -> a.incomingText.takeIf { it == a.outgoingText }
        "input" -> a.composer.background; "inputText" -> a.composer.text; "placeholder" -> a.composer.placeholder
        "buttons" -> a.composer.buttons
        "attachment" -> a.composer.attachmentColor; "emoji" -> a.composer.emojiColor; "keyboard" -> a.composer.keyboardColor
        "primary" -> a.composer.primary; "send" -> a.composer.send
        else -> null
    }
    val colorRow: @Composable (String, String) -> Unit = { key, title ->
        val mixed = key == "bothBubbles" && a.incomingBubble != a.outgoingBubble ||
            key == "bothText" && a.incomingText != a.outgoingText
        CompactSettingsRow(title, currentColor(key)?.let(::appearanceHex) ?: if (mixed) "Mixed" else "Default", icon = SettingsIcons.Palette) {
            colorKey = if (colorKey == key) null else key
        }
        AnimatedVisibility(colorKey == key, enter = VectorMotionSpec.searchEnter(a), exit = VectorMotionSpec.contextExit(a)) {
            Column {
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    (AccentPalette.map { it.argb } + listOf(0xFF121316L, 0xFFF0F3FFL)).forEach { color ->
                        ColorSwatch(appearanceHex(color), Color(color), currentColor(key) == color) { setColor(key, color) }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DefaultAction("Custom color", { customColor = key }, compact = true)
                    DefaultAction("Reset color", { setColor(key, null) }, compact = true)
                }
            }
        }
    }

    LaunchedEffect(Unit) { vm.cleanupWallpapers() }
    DisposableEffect(vm) { onDispose { vm.personalization.flush() } }
    BackHandler(target != null) { select(null) }
    LaunchedEffect(focus) {
        if (focus.isEmpty()) return@LaunchedEffect
        target = when {
            focus in motionSettings || focus == "typography" || focus == "icons" -> null
            focus == "chat_background" -> AppearanceTarget.Background
            focus == "messages" || focus == "density" -> AppearanceTarget.Incoming
            focus.startsWith("composer") -> AppearanceTarget.Composer
            else -> AppearanceTarget.Theme
        }
        list.scrollToItem(when {
            focus in motionSettings -> 5
            target?.isConversation == true -> 1
            target?.isComposer == true -> 3
            else -> 0
        })
    }
    val previewIndex = when {
        target?.isConversation == true -> 1
        target?.isComposer == true -> 3
        else -> null
    }
    LaunchedEffect(previewIndex) {
        if (previewIndex == null) return@LaunchedEffect
        val layout = list.layoutInfo
        val preview = layout.visibleItemsInfo.firstOrNull { it.index == previewIndex } ?: return@LaunchedEffect
        if (preview.offset + preview.size > layout.viewportEndOffset - editorClearance) {
            if (a.reducedMotion) list.scrollToItem(previewIndex) else list.animateScrollToItem(previewIndex)
        }
    }

    val conversationSelected = target?.takeIf { it.isConversation }
    val composerSelected = target?.takeIf { it.isComposer }
    LazyColumn(Modifier.fillMaxSize().testTag("appearance_sections").padding(horizontal = 16.dp), state = list,
        contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item("theme") {
            AppearanceThemeSelector(a.theme) { theme ->
                vm.appearance { it.copy(theme = theme) }
                vm.personalization.flush()
            }
            SettingsGroup {
                CompactSettingsRow("Accent & display", icon = SettingsIcons.Palette) {
                    select(if (target == AppearanceTarget.Theme) null else AppearanceTarget.Theme)
                }
                FontPreferences(a, vm::appearance, focus == "typography")
                SettingsSegments("Icons", IconTone.entries.map { it.name }, a.iconTone.ordinal) { index ->
                    vm.appearance { it.copy(iconTone = IconTone.entries[index]) }
                }
            }
            AppearanceEditor(target?.takeIf { it == AppearanceTarget.Theme }, { select(null) }) {
                Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup()) {
                    AccentPalette.forEachIndexed { index, preset -> ColorSwatch(preset.name, Color(preset.argb), a.customAccent == null && a.accent == index) { vm.appearance { it.copy(accent = index, customAccent = null) } } }
                }
                colorRow("accent", "Custom accent")
                Row(Modifier.horizontalScroll(rememberScrollState())) { AppBackground.entries.forEach { preset -> DefaultAction(preset.name, { if (preset == AppBackground.Custom) colorKey = if (colorKey == "app") null else "app" else vm.appearance { it.copy(appBackground = preset, amoledBlack = preset == AppBackground.Amoled) } }, compact = true) } }
                if (colorKey == "app") colorRow("app", "Application background color")
                if (DefaultDesign.colors.isWhite) SettingsNote("White uses a white canvas. Aurora adds a subtle tint. Other application backgrounds apply in Dark.")
                SettingsSegments("Glass surfaces", listOf("Off", "Subtle", "Standard"), if (a.interfaceStyle != InterfaceStyle.AuroraGlass) 0 else a.transparency) { n -> vm.appearance { it.copy(interfaceStyle = if (n == 0) InterfaceStyle.Standard else InterfaceStyle.AuroraGlass, transparency = n) } }
                SettingsValueSlider("Interface text size", "${a.typeScale}%", a.typeScale - 85, 46) { n -> vm.appearance { it.copy(typeScale = 85 + n) } }
                SettingsSegments("Interface density", listOf("Compact", "Comfortable"), if (a.compact) 0 else 1) { n -> vm.appearance { it.copy(compact = n == 0) } }
                CompactSettingsRow("Reset all appearance", icon = VectorIcons.Refresh) { reset = "all" }
            }
        }
        val conversation: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth().background(DefaultDesign.colors.base).padding(bottom = 4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { SettingsHeading("Conversation") }
                    DefaultAction("Both", { select(if (target == AppearanceTarget.Both) null else AppearanceTarget.Both) },
                        compact = true, emphasized = target == AppearanceTarget.Both)
                }
                AppearancePreview(a.wallpaper, height = 154.dp, selected = conversationSelected, onSelect = ::select)
            }
        }
        if (conversationSelected != null) stickyHeader("conversation") { conversation() }
        else item("conversation") { conversation() }
        item("conversation-editor") {
            AppearanceEditor(conversationSelected, { select(null) }) { selected ->
                when (selected) {
                    AppearanceTarget.Background -> {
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
                        colorRow("wall", "Background color")
                        CompactSettingsRow(if (imageBusy) "Preparing photo…" else "Choose photo", icon = MaterialSymbols.PhotoLibrary, enabled = !imageBusy) { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                        CompactSettingsRow("Use Telegram Background", icon = MaterialSymbols.Wallpaper) { telegramBackground = true }
                        SettingsValueSlider("Background dimming", "${a.wallpaper.dim}%", a.wallpaper.dim / 5, 19) { n -> vm.appearance { it.copy(wallpaper = it.wallpaper.copy(dim = n * 5)) } }
                        SettingsValueSlider("Background blur", "${a.wallpaper.blur}", a.wallpaper.blur / 4, 5) { n -> vm.appearance { it.copy(wallpaper = it.wallpaper.copy(blur = n * 4)) } }
                        error?.let { SettingsNote(it) }
                        if (a.wallpaper.kind == WallpaperKind.Gradient) colorRow("second", "Second color")
                    }
                    AppearanceTarget.Incoming, AppearanceTarget.Outgoing, AppearanceTarget.Both -> {
                        val both = selected == AppearanceTarget.Both
                        val outgoing = selected == AppearanceTarget.Outgoing
                        val corners = if (both) a.messageCorners(false).takeIf { it == a.messageCorners(true) } else a.messageCorners(outgoing)
                        val opacity = a.messageOpacity(outgoing) ?: 100
                        val mixedOpacity = both && a.messageOpacity(false) != a.messageOpacity(true)
                        colorRow(if (both) "bothBubbles" else if (outgoing) "outgoing" else "incoming", "Bubble color")
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup()) {
                            listOf(0 to "Sharp", 3 to "Slight", 1 to "Default", 2 to "Soft", 4 to "Rounded").forEach { (index, label) ->
                                Column(Modifier.width(64.dp).heightIn(min = 70.dp).selectable(corners == index, role = Role.RadioButton) {
                                    vm.appearance {
                                        if (both) it.copy(bubbleCorners = index, incomingStyle = it.incomingStyle.copy(corners = null),
                                            outgoingStyle = it.outgoingStyle.copy(corners = null))
                                        else it.withMessageStyle(outgoing) { style -> style.copy(corners = index) }
                                    }
                                }.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    CompositionLocalProvider(LocalAppearance provides a.withMessageStyle(outgoing) { it.copy(corners = index) }) {
                                        Box(Modifier.size(42.dp, 28.dp).clip(DefaultDesign.messageShape(MessageGroupPosition.SINGLE, outgoing)).background(if (corners == index) DefaultDesign.colors.accent else DefaultDesign.colors.raised))
                                    }
                                    Text(label, Modifier.padding(top = 6.dp), color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                        SettingsValueSlider("Bubble transparency", if (mixedOpacity) "Mixed" else "${100 - opacity}%", (100 - opacity) / 5, 6) { n ->
                            val value = 100 - n * 5
                            vm.appearance {
                                if (both) it.copy(bubbleOpacity = value, incomingStyle = it.incomingStyle.copy(opacity = null),
                                    outgoingStyle = it.outgoingStyle.copy(opacity = null))
                                else it.withMessageStyle(outgoing) { style -> style.copy(opacity = value) }
                            }
                        }
                        if (both) {
                            colorRow("bothText", "Text color")
                            MessageSizeSetting(a, outgoing = null, update = vm::appearance)
                            SettingsSegments("Message spacing", listOf("Compact", "Default", "Spacious"), a.chatDensity) { n -> vm.appearance { it.copy(chatDensity = n) } }
                            CompactSettingsRow("Reset conversation appearance", icon = VectorIcons.Refresh) { reset = "chat" }
                        }
                    }
                    AppearanceTarget.IncomingText, AppearanceTarget.OutgoingText -> {
                        colorRow(if (selected == AppearanceTarget.IncomingText) "incomingText" else "outgoingText", "Text color")
                        MessageSizeSetting(a, outgoing = selected == AppearanceTarget.OutgoingText, update = vm::appearance)
                    }
                    else -> Unit
                }
            }
        }
        val composer: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth().background(DefaultDesign.colors.base)) {
                SettingsHeading("Message input")
                AppearanceInputStyleSelector(a.composer.style) { style -> c { it.copy(style = style) } }
                ComposerAppearancePreview(a, composerSelected, previewDraft, previewSend,
                    onOrderChange = { order ->
                        vm.appearance { it.copy(composer = it.composer.withOrder(order)) }
                        vm.personalization.flush()
                    }, onSelect = ::select)
            }
        }
        if (composerSelected != null) stickyHeader("composer") { composer() }
        else item("composer") { composer() }
        item("composer-editor") {
            AppearanceEditor(composerSelected, { select(null) }) { selected ->
                when (selected) {
                    AppearanceTarget.Composer -> {
                        if (a.composer.style == ComposerStyle.Message) SettingsSegments("Draft position", listOf("Above buttons", "Below buttons"), if (a.composer.draftBelow) 1 else 0) { n -> c { it.copy(draftBelow = n == 1) } }
                        colorRow("input", "Input background")
                        colorRow("inputText", "Input text")
                        colorRow("placeholder", "Placeholder")
                        colorRow("buttons", "Shared button color")
                        DefaultInput(previewDraft, { previewDraft = it.take(100) }, "Try typing")
                        SettingsValueSlider("Corners", a.composer.radius?.toString() ?: "Default", ((a.composer.radius ?: 24) - 6) / 2, 12) { n -> c { it.copy(radius = 6 + n * 2) } }
                        SettingsValueSlider("Background transparency", "${100 - (a.composer.opacity ?: 88)}%", (100 - (a.composer.opacity ?: 88)) / 2, 16) { n -> c { it.copy(opacity = 100 - n * 2) } }
                        CompactSettingsRow("Restore original layout", icon = VectorIcons.Refresh) {
                            c { it.withOrder(if (it.style == ComposerStyle.Message) DefaultMessageComposerOrder else DefaultComposerOrder).copy(draftBelow = false) }
                        }
                        CompactSettingsRow("Reset message input", icon = VectorIcons.Refresh) { reset = "composer" }
                    }
                    AppearanceTarget.Attachment -> colorRow("attachment", "Attachment color")
                    AppearanceTarget.Emoji -> colorRow("emoji", "Emoji color")
                    AppearanceTarget.Keyboard -> colorRow("keyboard", "Keyboard color")
                    AppearanceTarget.Action -> {
                        SettingsSegments("Preview action", listOf("Record", "Send"), if (previewSend) 1 else 0) { previewSendOverride = it == 1 }
                        colorRow("primary", "Recording action color")
                        colorRow("send", "Send button color")
                    }
                    else -> Unit
                }
                if (selected != AppearanceTarget.Composer) {
                    SettingsSegments("Button size", listOf("Compact", "Default", "Large"), a.composer.buttonSize) { n -> c { it.copy(buttonSize = n) } }
                }
            }
        }
        item("interaction") { AppearanceMotion(vm, focus) }
        item("about") { CompactSettingsRow("About Default", icon = MaterialSymbols.Info) { onNavigate(SettingsRoutes.category("about")) } }
    }
    customColor?.let { key -> ColorPickerDialog("Custom color", currentColor(key) ?: 0xFF7C8CFF, { customColor = null }) {
        setColor(key, it); customColor = null
    } }
    if (telegramBackground) TelegramBackgroundPicker(vm, null, { telegramBackground = false }) {
        vm.saveWallpaper(null, it); vm.personalization.flush(); telegramBackground = false
    }
    reset?.let { selected -> ConfirmSettingsAction("Reset appearance?", "The selected appearance preferences will return to their defaults.", { reset = null }) {
        when (selected) {
            "chat" -> vm.appearance { it.resetChatAppearance() }
            "composer" -> c { ComposerAppearance() }
            else -> vm.resetAppearance()
        }
        vm.personalization.flush(); vm.cleanupWallpapers(); reset = null
    } }
}

@Composable
private fun AppearanceEditor(target: AppearanceTarget?, close: () -> Unit, content: @Composable (AppearanceTarget) -> Unit) {
    val appearance = LocalAppearance.current
    val transition = updateTransition(target, label = "Appearance editor")
    transition.AnimatedVisibility(visible = { it != null },
        enter = VectorMotionSpec.searchEnter(appearance) + expandVertically(VectorMotionSpec.transition(appearance)),
        exit = VectorMotionSpec.contextExit(appearance) + shrinkVertically(VectorMotionSpec.transition(appearance))) {
        var previous by remember { mutableStateOf(target) }
        val shown = target ?: previous ?: return@AnimatedVisibility
        SideEffect { previous = shown }
        Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { SettingsHeading(shown.label) }
                DefaultAction("Done", close, compact = true)
            }
            content(shown)
        }
    }
}

@Composable internal fun AppearanceThemeSelector(theme: AppTheme, select: (AppTheme) -> Unit) {
    SettingsSegments("Theme", AppTheme.entries.map { it.name }, theme.ordinal) { select(AppTheme.entries[it]) }
}

@Composable internal fun AppearanceInputStyleSelector(style: ComposerStyle, select: (ComposerStyle) -> Unit) {
    SettingsSegments("", listOf("Adaptive Composer", "Message Composer"), style.ordinal) { select(ComposerStyle.entries[it]) }
}

@Composable private fun MessageSizeSetting(a: AppearanceSettings, outgoing: Boolean?, update: ((AppearanceSettings) -> AppearanceSettings) -> Unit) {
    val mixed = outgoing == null && a.messageSize(false) != a.messageSize(true)
    val current = if (outgoing == null) a.messageSize(false) else a.messageSize(outgoing)
    val size = current ?: when (a.messageTextSize) { 0 -> 14; 2 -> 18; else -> 16 }
    SettingsValueSlider("Text size", if (mixed) "Mixed" else "$size sp", size - 14, 7) { n ->
        val value = n + 14
        update {
            if (outgoing == null) it.copy(messageSp = value, incomingStyle = it.incomingStyle.copy(textSize = null),
                outgoingStyle = it.outgoingStyle.copy(textSize = null))
            else it.withMessageStyle(outgoing) { style -> style.copy(textSize = value) }
        }
    }
}

private val advancedMotionSettings = setOf("distance", "hold", "pull_distance", "sensitivity", "auto_lock", "lock_visible", "lock_feedback")
private val motionSettings = advancedMotionSettings + setOf("speed", "blur", "haptic", "modules", "pull", "dismiss", "fast")

@Composable
private fun AppearanceMotion(vm: PreferencesViewModel, focus: String) {
    val a by vm.appearance.collectAsState()
    var advanced by rememberSaveable(focus) { mutableStateOf(focus in advancedMotionSettings || focus in setOf("speed", "blur")) }
    SettingsHeading("Interaction")
    SettingsGroup {
        SettingsSegments("Haptic feedback", listOf("Off", "Subtle", "Default"), if (a.haptics) a.hapticStrength else 0) { value ->
            vm.appearance { it.copy(haptics = value > 0, hapticStrength = value) }
        }
        SettingToggle("Module gestures", a.modules, vm::moduleGestures)
        SettingToggle("Pull-down search", a.pullSearch) { value -> vm.appearance { it.copy(pullSearch = value) } }
        SettingToggle("Swipe-down dismissal", a.dismissSearch) { value -> vm.appearance { it.copy(dismissSearch = value) } }
        SettingToggle("Fast Chat/Music switching", a.fastSearch) { value -> vm.appearance { it.copy(fastSearch = value) } }
        CompactSettingsRow("Advanced interaction", if (advanced) "Hide" else "Show", SettingsIcons.Controls) { advanced = !advanced }
        AnimatedVisibility(advanced, enter = expandVertically(VectorMotionSpec.transition(LocalAppearance.current)), exit = shrinkVertically(VectorMotionSpec.transition(LocalAppearance.current))) {
            Column {
                SettingsStepSlider("Animation speed", a.speed, listOf(50, 75, 100, 125, 150), "%") { value ->
                    vm.appearance { it.copy(speed = value) }
                }
                SettingsSegments("Animations", listOf("Reduced", "Default"), if (a.reducedMotion) 0 else 1) { value ->
                    vm.appearance { it.copy(reducedMotion = value == 0, intensity = if (value == 0) 35 else 100) }
                }
                SettingsStepSlider("Blur intensity", a.glassBlur, (0..3).toList(), names = listOf("Off", "Low", "Medium", "High")) { value ->
                    vm.appearance { it.copy(glassBlur = value) }
                }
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
}
private fun appearanceHex(color: Long) = "#%06X".format(color and 0xFFFFFF)

@Composable
internal fun FontPreferences(a: AppearanceSettings, update: ((AppearanceSettings) -> AppearanceSettings) -> Unit, initiallyOpen: Boolean = false) {
    var open by rememberSaveable(initiallyOpen) { mutableStateOf(initiallyOpen) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    CompactSettingsRow("Typography", listOf(a.appFont.label, a.messageFont.label).distinct().joinToString(" / "),
        icon = MaterialSymbols.TextFields) { open = true }
    if (!open) return
    DefaultDialog("Typography", { open = false }) {
        BoxWithConstraints(Modifier.weight(1f, fill = false)) {
            val pin = maxHeight > 380.dp && LocalDensity.current.fontScale < 1.35f
            val preview: @Composable () -> Unit = {
                Column(Modifier.fillMaxWidth().background(DefaultDesign.colors.base, DefaultDesign.groupShape).padding(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Ana Popescu", style = MaterialTheme.typography.titleMedium, color = DefaultDesign.colors.text)
                    AppearancePreview(a.wallpaper, height = 0.dp)
                    Text("Message", Modifier.fillMaxWidth().background(composerControlSurface(), DefaultDesign.inputShape)
                        .padding(horizontal = 14.dp, vertical = 6.dp), style = composerTextStyle(), color = DefaultDesign.colors.secondary)
                }
            }
            Column {
                if (pin) preview()
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    if (!pin) preview()
                    SettingsSegments("", listOf("Application", "Messages"), tab) { tab = it }
                    val current = if (tab == 0) a.appFont else a.messageFont
                    Column(Modifier.selectableGroup()) {
                        TypefaceChoice.entries.forEach { face ->
                            ProvideTextStyle(MaterialTheme.typography.titleSmall.copy(fontFamily = face.family)) {
                                Row(Modifier.fillMaxWidth().heightIn(min = DefaultDesign.minimumTarget)
                                    .selectable(current == face, role = Role.RadioButton) {
                                        update { if (tab == 0) it.copy(appFont = face) else it.copy(messageFont = face) }
                                    }, verticalAlignment = Alignment.CenterVertically) {
                                    Text(face.label, Modifier.weight(1f), color = DefaultDesign.colors.text)
                                    RadioButton(current == face, onClick = null)
                                }
                            }
                        }
                    }
                    if (tab == 1) {
                        MessageSizeSetting(a, null, update)
                        SettingsValueSlider("Font weight", a.messageWeight.toString(), a.messageWeight / 100 - 3, 5) { n ->
                            update { it.copy(messageWeight = (n + 3) * 100) }
                        }
                        SettingsValueSlider("Line spacing", "${a.lineSpacing}%", (a.lineSpacing - 90) / 5, 9) { n ->
                            update { it.copy(lineSpacing = 90 + n * 5) }
                        }
                    }
                    CompactSettingsRow("Reset typography", icon = VectorIcons.Refresh) {
                        update { it.copy(appFont = TypefaceChoice.Manrope, messageFont = TypefaceChoice.Manrope,
                            messageWeight = 400, lineSpacing = 100, messageSp = null, messageTextSize = 1,
                            incomingStyle = it.incomingStyle.copy(textSize = null), outgoingStyle = it.outgoingStyle.copy(textSize = null)) }
                    }
                }
            }
        }
        DefaultAction("Done", { open = false }, compact = true)
    }
}
