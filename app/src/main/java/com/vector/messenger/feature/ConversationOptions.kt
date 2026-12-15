package com.vector.messenger.feature

import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.clickable
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.core.Chat
import com.vector.messenger.design.*
import com.vector.messenger.navigation.gesture.excludeModuleGestures

@Composable fun ConversationOptions(chat: Chat, viewModel: ChatsViewModel, onProfile: (() -> Unit)? = null,
    ghostMenu: (@Composable (Boolean, () -> Unit) -> Unit)? = null,
) {
    var open by remember(chat.id) { mutableStateOf(false) }
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val quick = buildList {
        add(ChatMenuEntry(if (chat.userId != null) "Profile" else "Info", SettingsIcons.User) {
            if (onProfile != null) onProfile() else viewModel.showChatTool(chat.id, "info")
        })
        add(ChatMenuEntry("Search", MaterialSymbols.Search) { viewModel.showChatTool(chat.id, "search") })
        if (messages.any { it.chatId == chat.id && it.media != null && !it.restricted })
            add(ChatMenuEntry("Media", MaterialSymbols.PhotoLibrary) { viewModel.showChatTool(chat.id, "media") })
    }
    val extras = buildList {
        if (messages.any { it.chatId == chat.id && !it.isService })
            add(ChatMenuEntry("Select messages", VectorIcons.Select) { viewModel.showChatTool(chat.id, "select") })
        if (LocalPersonalization.current != null)
            add(ChatMenuEntry("Chat background", SettingsIcons.Palette) { viewModel.showChatTool(chat.id, "wallpaper") })
        if (chat.userId != null)
            add(ChatMenuEntry("Call history", VectorIcons.Clock) { viewModel.showChatTool(chat.id, "calls") })
    }
    Box(Modifier.excludeModuleGestures()) { DefaultIconControl(MaterialSymbols.MoreVert,"Chat options",{open=true},quiet=true) }
    ChatActionOverlay(open,chat,viewModel,{open=false},extras, ghostMenu = ghostMenu, quickActions = quick)
}


@Composable
internal fun GhostMenuRow(
    active: Boolean, editable: Boolean, toggle: () -> Unit, settings: () -> Unit,
    quickSettings: (@Composable () -> Unit)? = null,
) {
    val colors = DefaultDesign.colors
    var expanded by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).semantics { toggleableState = ToggleableState(active) }
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() }, indication = null,
                    role = Role.Switch,
                    onClick = { if (editable) toggle() },
                    onLongClickLabel = "Open Ghost Mode settings",
                    onLongClick = settings,
                    hapticFeedbackEnabled = LocalAppearance.current.haptics,
                ).padding(start = 16.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            GhostGlyph(active)
            Column(Modifier.weight(1f)) {
                Text("Ghost Mode", color = colors.text, style = MaterialTheme.typography.titleMedium)
                Text("All chats", color = colors.secondary, style = MaterialTheme.typography.bodySmall)
            }
            Switch(
                checked = active, onCheckedChange = null, enabled = editable,
                colors = SwitchDefaults.colors(checkedTrackColor = colors.accent, checkedThumbColor = colors.onAccent),
            )
        }
        if (quickSettings != null) {
            IconButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("ghost_quick_expand")) {
                Icon(
                    if (expanded) MaterialSymbols.KeyboardArrowUp else MaterialSymbols.KeyboardArrowDown,
                    if (expanded) "Collapse Ghost Mode settings" else "Expand Ghost Mode settings",
                    tint = colors.secondary,
                )
            }
        }
    }
    if (expanded) quickSettings?.invoke()
    ConversationDivider()
}

@Composable
internal fun ConversationDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = DefaultDesign.colors.line)
}

@Composable
internal fun ConversationQuickActions(actions: List<ChatMenuEntry>, enabled: Boolean) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
        val cell = with(androidx.compose.ui.platform.LocalDensity.current) { 64.dp * fontScale.coerceAtLeast(1f) }
        val count = if (maxWidth < cell * actions.size) 2 else actions.size
        Column {
            actions.chunked(count.coerceAtLeast(1)).forEach { group ->
                Row(Modifier.fillMaxWidth()) {
                    group.forEach { action ->
                        Column(
                            Modifier.weight(1f).heightIn(min = 64.dp)
                                .clickable(enabled = enabled, role = Role.Button, onClick = action.click)
                                .padding(vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
                        ) {
                            DesignIcon(action.icon, null, Modifier.size(24.dp), tint = DefaultDesign.colors.text)
                            Text(action.label, color = DefaultDesign.colors.text,
                                style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
        }
    }
    ConversationDivider()
}
