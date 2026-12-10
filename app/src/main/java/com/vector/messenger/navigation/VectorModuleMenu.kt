package com.vector.messenger.navigation

import com.vector.messenger.design.DesignIcon as Icon

import androidx.compose.animation.*
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.vector.messenger.design.VectorMotionSpec
import com.vector.messenger.design.VectorIcons
import com.vector.messenger.design.*
import com.vector.messenger.feature.LocalAppearance
import com.vector.messenger.feature.SettingsIcons
import com.vector.messenger.feature.SettingsModuleTile
import com.vector.messenger.feature.SettingsRoutes
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.messenger.feature.avatar.LocalAvatarViewModel

private val AppModule.icon: ImageVector get() = when (this) {
    AppModule.Chats -> VectorIcons.Chat
    AppModule.Contacts -> Icons.Default.Person
    AppModule.Music -> VectorIcons.Music
    AppModule.Downloads -> VectorIcons.Download
    AppModule.Settings -> Icons.Default.Settings
}

/**
 * Full-screen module navigation. It is an in-window surface rather than a dialog, so it covers the
 * whole display, keeps the Aurora field visible behind it, and does not open a second window.
 * The screen it covers is blurred by the caller (see `backdropBlur`); the scrim here stays
 * translucent only while that blur actually renders, so the list is never sharp behind the rows.
 * A dismissible scrim surrounds the content; the caller owns the single visibility state.
 */
@Composable
fun VectorModuleMenu(open: Boolean, active: AppModule, onDismiss: () -> Unit, onSelect: (AppModule) -> Unit,
    onAccount: () -> Unit = {}, onSearch: () -> Unit = {}, onProfile: () -> Unit = {},
    scrollPosition: MutableIntState = rememberSaveable { mutableIntStateOf(0) },
    onSettings: (String) -> Unit = {}) {
    var menuPosition by scrollPosition
    val appearance = LocalAppearance.current
    val colors = DefaultDesign.colors
    val scrim = backdropScrim()
    val swipeDistance = with(LocalDensity.current) { 48.dp.toPx() }
    val transition = remember { MutableTransitionState(false) }.apply { targetState = open }
    if (transition.currentState || transition.targetState) {
        AnimatedVisibility(
            visibleState = transition,
            enter = VectorMotionSpec.menuEnter(appearance),
            exit = VectorMotionSpec.menuExit(appearance),
        ) {
            val scroll = remember { ScrollState(menuPosition) }
            LaunchedEffect(open) {
                if (open && scroll.value != menuPosition) {
                    withFrameNanos { }
                    scroll.scrollTo(menuPosition)
                }
            }
            val dismissMenu by rememberUpdatedState({
                if (open) {
                    menuPosition = scroll.value
                    onDismiss()
                }
            })
            val account = LocalAvatarViewModel.current?.ownProfile?.collectAsStateWithLifecycle()?.value
            val identity = account?.profile?.takeIf { account.authenticated }
            Box(Modifier.fillMaxSize().background(colors.base.copy(alpha = scrim))
                .pointerInput(swipeDistance) {
                    var displacement = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { displacement = 0f },
                        onHorizontalDrag = { change, amount -> change.consume(); displacement += amount },
                        onDragCancel = { displacement = 0f },
                        onDragEnd = { if (displacement <= -swipeDistance) dismissMenu(); displacement = 0f },
                    )
                }) {
                // Keep this shield through the existing exit animation, so rapid taps cannot
                // reach application controls while the menu is fading out.
                Box(Modifier.matchParentSize().testTag("module_menu_scrim")
                    .semantics { onClick("Close navigation") { dismissMenu(); true } }
                    .pointerInput(Unit) { detectTapGestures(onTap = { dismissMenu() }) })
                Column(
                    Modifier.fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .testTag("module_menu")
                        .semantics { paneTitle = "Module navigation" }
                        // This content-sized sibling shields empty space INSIDE the menu.
                        .pointerInput(Unit) { detectTapGestures(onTap = {}) }
                        .verticalScroll(scroll),
                ) {
                Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 12.dp, top = 14.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).heightIn(min = 48.dp).clickable(onClickLabel = "Open profile") {
                        if (identity != null) onProfile() else onAccount()
                    }, verticalAlignment = Alignment.CenterVertically) {
                        com.vector.messenger.feature.avatar.OwnAccountAvatar(44.dp, onClick = onProfile)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(identity?.displayName ?: "Telegram account", style = MaterialTheme.typography.headlineSmall, color = colors.text, maxLines = 2)
                            (identity?.username?.let { "@$it" } ?: if (identity == null) "Sign in" else null)?.let {
                                Text(it, style = MaterialTheme.typography.labelSmall, color = colors.secondary)
                            }
                        }
                    }
                    DefaultIconControl(Icons.Default.Close, "Close navigation", dismissMenu, quiet = true)
                }
                Spacer(Modifier.height(10.dp))
                AppModule.primary.forEach { module ->
                    val selected = module == active
                    val background by animateColorAsState(
                        if (selected) colors.accent.copy(alpha = .09f) else Color.Transparent,
                        VectorMotionSpec.feedback(appearance), label = "Active module",
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)
                            .background(background, androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                            .semantics { this.selected = selected }
                            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Tab) { onSelect(module) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(36.dp)
                                .background(if (selected) colors.accent.copy(alpha = .12f) else Color.Transparent, DefaultDesign.avatarShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(module.icon, null, tint = if (selected) colors.active else colors.secondary, modifier = Modifier.size(20.dp))
                        }
                        Spacer(Modifier.width(16.dp))
                        Text(module.label, style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f), color = if (selected) colors.active else colors.text)
                        if (selected) Box(Modifier.size(6.dp).background(colors.active, CircleShape))
                    }
                }
                HorizontalDivider(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), color = colors.line)
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DefaultAction("Search", onSearch, Modifier.weight(1f), Icons.Default.Search)
                    DefaultAction("Account", onAccount, Modifier.weight(1f), Icons.Default.Person)
                }
                SettingsRoutes.menuCategories.chunked(2).forEach { sections ->
                    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        sections.forEach { section ->
                            SettingsModuleTile(SettingsRoutes.title(section), SettingsIcons.route(section), Modifier.weight(1f)
                                .testTag("menu_settings_$section")) {
                                if (open) {
                                    menuPosition = scroll.value
                                    onSettings(section)
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))
                }
            }
        }
    }
}
