package com.vector.messenger.feature

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.clickable
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.core.Chat
import com.vector.messenger.design.*
import com.vector.messenger.navigation.gesture.excludeModuleGestures

@Composable fun ConversationOptions(chat: Chat, viewModel: ChatsViewModel, onProfile: (() -> Unit)? = null,
    ghostMenu: (@Composable (Boolean) -> Unit)? = null,
) {
    var open by remember(chat.id) { mutableStateOf(false) }
    var fromPull by remember(chat.id) { mutableStateOf(false) }
    LaunchedEffect(chat.id, viewModel) {
        viewModel.optionRequests.collect { if (it == chat.id && !open) { fromPull = true; open = true } }
    }
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val quick = buildList {
        add(ChatMenuEntry("Search", MaterialSymbols.Search) { viewModel.showChatTool(chat.id, "search") })
        if (messages.any { it.chatId == chat.id && it.media != null && !it.restricted })
            add(ChatMenuEntry("Media", MaterialSymbols.PhotoLibrary) { viewModel.showChatTool(chat.id, "media") })
    }
    val extras = buildList {
        add(ChatMenuEntry(if (chat.userId != null) "Profile" else "Info", SettingsIcons.User) {
            if (onProfile != null) onProfile() else viewModel.showChatTool(chat.id, "info")
        })
        if (messages.any { it.chatId == chat.id && !it.isService })
            add(ChatMenuEntry("Select messages", VectorIcons.Select) { viewModel.showChatTool(chat.id, "select") })
        if (LocalPersonalization.current != null)
            add(ChatMenuEntry("Chat background", MaterialSymbols.Wallpaper) { viewModel.showChatTool(chat.id, "wallpaper") })
        if (chat.userId != null)
            add(ChatMenuEntry("Call history", VectorIcons.Clock) { viewModel.showChatTool(chat.id, "calls") })
    }
    Box(Modifier.excludeModuleGestures()) { DefaultIconControl(MaterialSymbols.MoreVert,"Chat options",{ fromPull = false; open = true },quiet=true) }
    ChatActionOverlay(open,chat,viewModel,{open=false},extras, ghostMenu = ghostMenu, quickActions = quick, fromPull = fromPull)
}


@Composable
internal fun GhostMenuRow(
    active: Boolean, editable: Boolean, toggle: (Boolean) -> Unit, quickSettings: @Composable () -> Unit,
) {
    val colors = DefaultDesign.colors
    val appearance = LocalAppearance.current
    val duration = VectorMotionSpec.duration(210, appearance)
    val route = LocalOptionRoute.current
    var inlineExpanded by remember { mutableStateOf(false) }
    val expanded = route?.page == OptionPage.Ghost || (route == null && inlineExpanded)
    Row(Modifier.fillMaxWidth().padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).testTag("ghost_quick_expand")
                .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
                .clickable(role = Role.Button, onClickLabel = if (expanded) "Hide settings" else "Show settings") {
                    if (route != null) route.show(if (expanded) OptionPage.All else OptionPage.Ghost)
                    else inlineExpanded = !inlineExpanded
                }.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            GhostGlyph(active)
            Column(Modifier.weight(1f)) {
                Text("Ghost Mode", color = colors.text, style = MaterialTheme.typography.titleMedium)
                Text(if (active) "On · This contact only" else "Off · This contact only", color = colors.secondary, style = MaterialTheme.typography.bodySmall)
            }
        }
        Switch(
            checked = active, onCheckedChange = toggle, enabled = editable,
            modifier = Modifier.testTag("ghost_contact_switch").semantics { contentDescription = "Ghost Mode for this contact" },
            colors = SwitchDefaults.colors(checkedTrackColor = colors.accent, checkedThumbColor = colors.onAccent),
        )
    }
    if (route != null) {
        if (expanded) quickSettings()
        return
    }
    AnimatedVisibility(
        visible = expanded,
        enter = expandVertically(tween(duration), expandFrom = Alignment.Top) + fadeIn(tween(duration)),
        exit = shrinkVertically(tween(duration), shrinkTowards = Alignment.Top) + fadeOut(tween(duration)),
    ) { Column { quickSettings() } }
    ConversationDivider()
}

@Composable
internal fun ConversationDivider() {
    DefaultRule(Modifier.padding(horizontal = 16.dp))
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
                            DesignIcon(action.icon, null, Modifier.size(DefaultDesign.iconSize), tint = SettingsIcons.tint(action.icon))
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
