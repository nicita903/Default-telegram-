package com.vector.messenger.feature

import androidx.compose.foundation.combinedClickable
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
    val extras = buildList {
        add(ChatMenuEntry(if (chat.userId != null) "View profile" else "Chat information",SettingsIcons.User) { if(onProfile!=null)onProfile() else viewModel.showChatTool(chat.id,"info") })
        add(ChatMenuEntry("Search messages",MaterialSymbols.Search) {viewModel.showChatTool(chat.id,"search")})
        if(messages.any {it.chatId==chat.id && it.media!=null && !it.restricted})add(ChatMenuEntry("Shared media",VectorIcons.Play) {viewModel.showChatTool(chat.id,"media")})
        if(LocalPersonalization.current!=null)add(ChatMenuEntry("Chat background",SettingsIcons.Palette) {viewModel.showChatTool(chat.id,"wallpaper")})
        if(messages.any {it.chatId==chat.id && !it.isService})add(ChatMenuEntry("Select messages",VectorIcons.Select) {viewModel.showChatTool(chat.id,"select")})
        if(chat.userId!=null)add(ChatMenuEntry("Call history",VectorIcons.Clock) {viewModel.showChatTool(chat.id,"calls")})
    }
    Box(Modifier.excludeModuleGestures()) { DefaultIconControl(MaterialSymbols.MoreVert,"Chat options",{open=true},quiet=true) }
    ChatActionOverlay(open,chat,viewModel,{open=false},extras, ghostMenu = ghostMenu)
}


@Composable
internal fun GhostMenuRow(active: Boolean, editable: Boolean, toggle: () -> Unit, settings: () -> Unit) {
    val colors = DefaultDesign.colors
    Row(
        Modifier.fillMaxWidth().semantics { toggleableState = ToggleableState(active) }
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() }, indication = null,
                role = Role.Switch,
                onClick = { if (editable) toggle() },
                onLongClickLabel = "Open Ghost Mode settings",
                onLongClick = settings,
                hapticFeedbackEnabled = LocalAppearance.current.haptics,
            ).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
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
    HorizontalDivider(color = colors.line)
}
