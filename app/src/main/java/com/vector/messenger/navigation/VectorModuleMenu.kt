package com.vector.messenger.navigation

import com.vector.messenger.design.DesignIcon as Icon

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vector.messenger.design.VectorIcons
import com.vector.messenger.design.*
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

/** Opaque in-window menu with overflow scrolling on short displays. */
@Composable
fun VectorModuleMenu(
    open: Boolean,
    active: AppModule,
    onDismiss: () -> Unit,
    onSelect: (AppModule) -> Unit,
    onAccount: () -> Unit = {},
    onSearch: () -> Unit = {},
    onProfile: () -> Unit = {},
    scrollPosition: MutableIntState = rememberSaveable { mutableIntStateOf(0) },
    onSettings: (String) -> Unit = {},
) {
    if (!open) return

    val colors = DefaultDesign.colors
    val scroll = remember { ScrollState(scrollPosition.intValue) }
    val dismiss by rememberUpdatedState({
        scrollPosition.intValue = scroll.value
        onDismiss()
    })
    val swipeDistance = with(LocalDensity.current) { 48.dp.toPx() }
    val account = LocalAvatarViewModel.current?.ownProfile?.collectAsStateWithLifecycle()?.value
    val identity = account?.profile?.takeIf { account.authenticated }
    val openIdentity = if (identity == null) onAccount else onProfile
    BoxWithConstraints(
        Modifier.fillMaxSize()
            .background(colors.base)
            .pointerInput(swipeDistance) {
                var displacement = 0f
                detectHorizontalDragGestures(
                    onDragStart = { displacement = 0f },
                    onHorizontalDrag = { change, amount -> change.consume(); displacement += amount },
                    onDragEnd = { if (displacement <= -swipeDistance) dismiss() },
                )
            }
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
                    com.vector.messenger.feature.avatar.OwnAccountAvatar(38.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(identity?.displayName ?: "Telegram account", style = MaterialTheme.typography.titleLarge,
                            color = colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        (identity?.username?.let { "@$it" } ?: if (identity == null) "Sign in" else null)?.let {
                            Text(it, style = MaterialTheme.typography.labelSmall, color = colors.secondary,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                DefaultIconControl(Icons.Default.Close, "Close navigation", dismiss, quiet = true)
            }

            AppModule.primary.forEach { module ->
                val selected = module == active
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .background(if (selected) colors.accent.copy(alpha = .09f) else Color.Transparent, DefaultDesign.controlShape)
                        .semantics { this.selected = selected }
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Tab) {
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
                    if (selected) Box(Modifier.size(6.dp).background(colors.active, CircleShape))
                }
            }

            HorizontalDivider(Modifier.padding(vertical = 10.dp), color = colors.line)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DefaultAction("Search", {
                    scrollPosition.intValue = scroll.value
                    onSearch()
                }, Modifier.weight(1f), Icons.Default.Search)
                DefaultAction("Account", {
                    scrollPosition.intValue = scroll.value
                    onAccount()
                }, Modifier.weight(1f), Icons.Default.Person)
            }
            settingsRows.forEach { sections ->
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    sections.forEach { section ->
                        SettingsModuleTile(SettingsRoutes.title(section), SettingsIcons.route(section),
                            Modifier.weight(1f).heightIn(min = tileHeight).testTag("menu_settings_$section")) {
                            scrollPosition.intValue = scroll.value
                            onSettings(section)
                        }
                    }
                }
            }
        }
    }
}
