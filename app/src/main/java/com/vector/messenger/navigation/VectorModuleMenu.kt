package com.vector.messenger.navigation

import android.os.SystemClock
import com.vector.messenger.design.DesignIcon as Icon

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.vector.messenger.design.VectorIcons
import com.vector.messenger.design.*
import com.vector.messenger.feature.SettingsIcons
import com.vector.messenger.feature.SettingsModuleTile
import com.vector.messenger.feature.SettingsRoutes
import com.vector.messenger.feature.LocalAppearance
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.messenger.feature.avatar.LocalAvatarViewModel

private val AppModule.icon: ImageVector get() = when (this) {
    AppModule.Chats -> VectorIcons.Chat
    AppModule.Contacts -> MaterialSymbols.Person
    AppModule.Music -> VectorIcons.Music
    AppModule.Downloads -> VectorIcons.Download
    AppModule.Settings -> MaterialSymbols.Settings
}

/** Opaque menu under the foreground module, with scrolling on short displays. */
@Composable
internal fun VectorModuleMenu(
    open: Boolean,
    active: AppModule,
    onDismiss: () -> Unit,
    onSelect: (AppModule) -> Unit,
    onAccount: () -> Unit = {},
    onSearch: () -> Unit = {},
    onProfile: () -> Unit = {},
    scrollPosition: MutableIntState = rememberSaveable { mutableIntStateOf(0) },
    motion: MenuMotion = rememberMenuMotion(open),
    modifier: Modifier = Modifier,
    onTileBounds: (String, Rect?) -> Unit = { _, _ -> },
    onTilePositioned: ((String, Rect?) -> Unit)? = null,
    onSettings: (String) -> Unit = {},
    onAddAccount: () -> Unit = onAccount,
) {
    val strength = VectorMotionSpec.strength(LocalAppearance.current)
    if (!open && !motion.visible && !motion.moving) return
    val scroll = remember { ScrollState(scrollPosition.intValue) }
    LaunchedEffect(scroll, scrollPosition) {
        snapshotFlow { scroll.value }.collect { scrollPosition.intValue = it }
    }
    val dismiss by rememberUpdatedState({
        scrollPosition.intValue = scroll.value
        onDismiss()
    })

    Box(modifier.fillMaxSize().clipToBounds().pointerInput(open, strength) {
        if (!open) return@pointerInput
        val tracker = VelocityTracker()
        val travel = size.width.coerceAtLeast(1).toFloat()
        var lastSample = 0L
        try {
            detectHorizontalDragGestures(
                onDragStart = {
                    tracker.resetTracking()
                    lastSample = 0L
                    motion.startDrag()
                },
                onHorizontalDrag = { change, amount ->
                    change.consume()
                    lastSample = change.uptimeMillis
                    tracker.addPosition(change.uptimeMillis, change.position)
                    motion.drag(amount / travel)
                },
                onDragCancel = motion::cancelDrag,
                onDragEnd = {
                    val velocity = if (SystemClock.uptimeMillis() - lastSample <= 80L) tracker.calculateVelocity().x / travel else 0f
                    if (motion.finishDrag(velocity)) dismiss()
                },
            )
        } finally {
            motion.cancelDrag()
        }
    }) {
        // The uncovered area must not pass taps to the screen behind during either slide.
        Box(Modifier.matchParentSize().zIndex(if (open) 0f else 1f).pointerInput(open) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    if (!open) event.changes.forEach { it.consume() }
                }
            }
        })
        ModuleMenuContent(active, dismiss, onSelect, onAccount, onAddAccount, onSearch, onProfile, scroll, scrollPosition, onSettings,
            motion, strength, onTileBounds, onTilePositioned,
            Modifier.then(if (open) Modifier.testTag("module_menu_panel")
                else Modifier.clearAndSetSemantics { testTag = "module_menu_panel" }))
    }
}

@Composable
private fun ModuleMenuContent(
    active: AppModule,
    onDismiss: () -> Unit,
    onSelect: (AppModule) -> Unit,
    onAccount: () -> Unit,
    onAddAccount: () -> Unit,
    onSearch: () -> Unit,
    onProfile: () -> Unit,
    scroll: ScrollState,
    scrollPosition: MutableIntState,
    onSettings: (String) -> Unit,
    motion: MenuMotion,
    strength: Float,
    onTileBounds: (String, Rect?) -> Unit,
    onTilePositioned: ((String, Rect?) -> Unit)?,
    modifier: Modifier,
) {
    val colors = DefaultDesign.colors
    val appearance = LocalAppearance.current
    val haptic = LocalHapticFeedback.current
    val account = LocalAvatarViewModel.current?.ownProfile?.collectAsStateWithLifecycle()?.value
    val identity = account?.profile?.takeIf { account.authenticated }
    val openIdentity = if (identity == null) onAccount else onProfile
    BoxWithConstraints(
        modifier.fillMaxSize()
            .background(colors.base)
            .windowInsetsPadding(WindowInsets.safeDrawing)
    ) {
        val settingsRows = SettingsRoutes.menuCategories.chunked(2)
        // Header, module rows, actions, and vertical spacing at their default sizes.
        val chromeHeight = 60.dp + 48.dp * AppModule.primary.size + 21.dp + 48.dp + 24.dp + 8.dp * settingsRows.size
        val tileHeight = ((maxHeight - chromeHeight) / settingsRows.size).coerceAtLeast(104.dp)
        Column(
            Modifier.fillMaxSize()
                .testTag("module_menu")
                .semantics { paneTitle = "Module navigation" }
                .verticalScroll(scroll)
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f).heightIn(min = 52.dp)
                        .clickable(onClickLabel = if (identity == null) "Open account" else "Open profile", onClick = openIdentity),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.menuItemReveal(motion, strength, 30, 170, scaleFrom = .94f)) {
                        com.vector.messenger.feature.avatar.OwnAccountAvatar(38.dp)
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f).menuItemReveal(motion, strength, 36, 170), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(identity?.displayName ?: "Telegram account", style = MaterialTheme.typography.titleLarge,
                            color = colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        (identity?.username?.let { "@$it" } ?: if (identity == null) "Sign in" else null)?.let {
                            Text(it, style = MaterialTheme.typography.labelSmall, color = colors.secondary,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (com.vector.messenger.signal.signalAvailable) {
                    DefaultAction("Add account", {
                        if (appearance.haptics) haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                        scrollPosition.intValue = scroll.value
                        onAddAccount()
                    }, Modifier.menuItemReveal(motion, strength, 38, 170), compact = true, animateTone = true)
                }
                DefaultIconControl(MaterialSymbols.Close, "Close navigation", onDismiss,
                    Modifier.menuItemReveal(motion, strength, 40, 170, scaleFrom = .96f), quiet = true)
            }

            AppModule.primary.forEachIndexed { index, module ->
                val selected = module == active
                val interaction = remember { MutableInteractionSource() }
                val pressed by interaction.collectIsPressedAsState()
                val press = animateFloatAsState(
                    if (pressed) VectorMotionSpec.pressScale(.98f, appearance) else 1f,
                    VectorMotionSpec.press(pressed, appearance), label = "Module row press",
                )
                val tone by animateColorAsState(
                    if (pressed || selected) colors.accent.copy(alpha = if (pressed) .16f else .09f) else Color.Transparent,
                    VectorMotionSpec.feedback(appearance),
                    label = "Module row tone",
                )
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .menuItemReveal(motion, strength, 50 + index * 12, 184 + index * 12, horizontal = -20, press = press)
                        .background(tone, DefaultDesign.controlShape)
                        .semantics { this.selected = selected }
                        .clickable(interactionSource = interaction, indication = null, role = Role.Tab) {
                            if (appearance.haptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            scrollPosition.intValue = scroll.value
                            onSelect(module)
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(32.dp)
                            .background(if (selected) colors.accent.copy(alpha = .12f) else Color.Transparent, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(module.icon, null, tint = if (selected) colors.active else colors.secondary, modifier = Modifier.size(19.dp))
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(module.label, style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f), color = if (selected) colors.active else colors.text)
                    val indicator = animateFloatAsState(
                        if (selected) 1f else 0f, VectorMotionSpec.feedback(appearance), label = "Active module indicator")
                    Box(Modifier.size(6.dp).graphicsLayer {
                        alpha = indicator.value
                        scaleX = .76f + .24f * indicator.value
                        scaleY = scaleX
                    }.background(colors.active, CircleShape))
                }
            }

            HorizontalDivider(Modifier.padding(vertical = 10.dp).menuItemReveal(motion, strength, 100, 260), color = colors.line)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DefaultAction("Search", {
                    if (appearance.haptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    scrollPosition.intValue = scroll.value
                    onSearch()
                }, Modifier.weight(1f).menuItemReveal(motion, strength, 100, 260, horizontal = 0, vertical = 7, scaleFrom = .96f), MaterialSymbols.Search, animateTone = true)
                DefaultAction("Account", {
                    if (appearance.haptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    scrollPosition.intValue = scroll.value
                    onAccount()
                }, Modifier.weight(1f).menuItemReveal(motion, strength, 100, 260, horizontal = 0, vertical = 7, scaleFrom = .96f), MaterialSymbols.Person, animateTone = true)
            }
            settingsRows.forEachIndexed { row, sections ->
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    sections.forEach { section ->
                        val geometry = remember { TileGeometry() }
                        SettingsModuleTile(SettingsRoutes.title(section), SettingsIcons.route(section),
                            Modifier.weight(1f).heightIn(min = tileHeight)
                                .menuItemReveal(motion, strength, 140 + row * 20, 300 + row * 20, horizontal = 0, vertical = 16, tile = true)
                                .onGloballyPositioned { geometry.bounds = it.boundsInRoot().takeIf { bounds ->
                                    bounds.width >= it.size.width * .96f && bounds.height >= it.size.height * .96f
                                }
                                    onTilePositioned?.invoke(section, geometry.bounds)
                                }
                                .testTag("menu_settings_$section")) {
                            scrollPosition.intValue = scroll.value
                            onTileBounds(section, geometry.bounds)
                            onSettings(section)
                        }
                    }
                }
            }
        }
    }
}

private class TileGeometry(var bounds: Rect? = null)

internal fun Modifier.menuItemReveal(
    motion: MenuMotion, strength: Float, start: Int, end: Int,
    horizontal: Int = -12, vertical: Int = 6, scaleFrom: Float = 1f,
    press: State<Float>? = null, tile: Boolean = false,
): Modifier {
    if (strength == 0f) return this
    return graphicsLayer {
        val remaining = 1f - VectorMotionSpec.menuCascadePhase(motion.progress, start, end)
        val retract = motion.retraction * strength
        compositingStrategy = CompositingStrategy.ModulateAlpha
        alpha = 1f - remaining * strength
        translationX = horizontal.dp.toPx() * remaining * strength
        translationY = vertical.dp.toPx() * remaining * strength - (if (tile) 7.dp else 3.dp).toPx() * retract
        val compression = if (tile) .018f * retract else 0f
        scaleX = (1f - (1f - scaleFrom) * remaining * strength - compression) * (press?.value ?: 1f)
        scaleY = scaleX
    }
}
