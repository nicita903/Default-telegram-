package com.vector.messenger.feature

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.core.Chat
import com.vector.messenger.design.*
import com.vector.messenger.navigation.gesture.excludeModuleGestures

@Composable fun ConversationOptions(chat: Chat, viewModel: ChatsViewModel, onProfile: (() -> Unit)? = null) {
    var open by remember(chat.id) { mutableStateOf(false) }
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val extras = buildList {
        add(ChatMenuEntry("View profile / chat information",SettingsIcons.User) { if(onProfile!=null)onProfile() else viewModel.showChatTool(chat.id,"info") })
        add(ChatMenuEntry("Search messages",Icons.Default.Search) {viewModel.showChatTool(chat.id,"search")})
        if(messages.any {it.chatId==chat.id && it.media!=null && !it.restricted})add(ChatMenuEntry("Shared media",VectorIcons.Play) {viewModel.showChatTool(chat.id,"media")})
        if(LocalPersonalization.current!=null)add(ChatMenuEntry("Chat background",SettingsIcons.Palette) {viewModel.showChatTool(chat.id,"wallpaper")})
        if(messages.any {it.chatId==chat.id && !it.isService})add(ChatMenuEntry("Select messages",VectorIcons.Select) {viewModel.showChatTool(chat.id,"select")})
        if(chat.userId!=null)add(ChatMenuEntry("Telegram call history",VectorIcons.Clock) {viewModel.showChatTool(chat.id,"calls")})
    }
    Box(Modifier.excludeModuleGestures()) { DefaultIconControl(Icons.Default.MoreVert,"Chat options",{open=true},quiet=true) }
    ChatActionOverlay(open,chat,viewModel,{open=false},extras)
}
