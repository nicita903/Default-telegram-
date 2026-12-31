package com.vector.messenger.feature

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.vector.core.Chat
import com.vector.messenger.design.*
import com.vector.messenger.telegram.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

internal data class ChatMenuEntry(val label: String, val icon: ImageVector, val click: () -> Unit)

internal val pendingNotificationAction = ChatMenuEntry("Notifications", SettingsIcons.Bell) {}

@Composable internal fun ChatActionOverlay(visible: Boolean, chat: Chat, vm: ChatsViewModel, dismiss: () -> Unit,
    extras: List<ChatMenuEntry> = emptyList(), preview: (@Composable () -> Unit)? = null, origin: androidx.compose.ui.geometry.Rect? = null, released: () -> Unit = {},
    quickActions: List<ChatMenuEntry> = emptyList(),
    ghostMenu: (@Composable (Boolean) -> Unit)? = null,
    fromProfile: Boolean = false,
    fromPull: Boolean = false,
) {
    val pinLimit = LocalChatPinLimit.current
    val conversation = quickActions.isNotEmpty()
    var data by remember(chat.id) { mutableStateOf<ChatContextActions?>(null) }
    var working by remember { mutableStateOf(false) }; var error by remember { mutableStateOf<String?>(null) }
    var notice by remember(chat.id) { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<String?>(null) }
    var report by remember { mutableStateOf<JSONObject?>(null) }; var reportText by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope(); val client = vm.expressions
    LaunchedEffect(visible,chat.id) {
        if (visible) { data = null; error = null; notice = null
            try { data = client?.chatContext(chat.id) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error = "Some Telegram actions are unavailable. Reopen to retry." }
        }
    }
    fun act(operation: String) {
        val d = data ?: return; val c = client ?: return
        if (working) return
        working = true; error = null
        scope.launch {
            try {
                val outcome = if (operation == "mute") {
                    vm.contactLibrary?.mute(chat.id,d.owner,!d.muted) ?: throw IllegalStateException("Unavailable")
                    null
                } else c.chatOperation(chat.id,d.owner,operation)
                if (outcome == null) dismiss() else notice = outcome
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error = "Telegram did not confirm this action. Check the conversation before retrying." }
            finally { working = false; confirm = null }
        }
    }
    fun reportStep(option: String = "", text: String = "") {
        val d = data ?: return; val c = client ?: return
        if (working || !d.canReport) return
        working = true; error = null
        scope.launch {
            try {
                val next = c.scopedMessageRequest(d.owner,"reportChat","chat_id" to chat.id,"option_id" to option,"message_ids" to JSONArray(),"text" to text.take(512))
                if (next.optString("@type") == "reportChatResultOk") { report = null; dismiss() } else report = next
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error = "Report was not confirmed. Please retry when connected." }
            finally { working = false; confirm = null }
        }
    }
    if (conversation) {
        val d = data
        val contactOptions = if (!fromProfile) emptyList() else (quickActions + extras).filter { it.label in setOf(
            "Message", "Share", "Copy profile link", "Call history", "Copy username", "Discussion group"
        ) }.ifEmpty { extras.filter { it.label == "Refresh profile" } }
        val pin = ChatMenuEntry(if (chat.pinned) "Unpin" else "Pin", VectorIcons.Pin) {
            if (pinLimit?.allow("t:${chat.id}", chat.pinned) != false) vm.pin(chat.id)
            dismiss()
        }
        val mute = if (d != null && vm.contactLibrary != null && chat.id != d.owner)
            ChatMenuEntry(if (d.muted) "Unmute" else "Mute",
                if (d.muted) SettingsIcons.Bell else MaterialSymbols.NotificationsOff) { act("mute") }
        else if (!fromProfile && client != null && vm.contactLibrary != null && d == null && error == null)
            pendingNotificationAction
        else null
        val primary = if (fromProfile) contactOptions.take(4) else quickActions.take(2)
        val buttons = primary.map { entry ->
            entry.copy(label = if (entry.label == "Copy profile link") "Copy link" else entry.label,
                click = { dismiss(); entry.click() })
        } + if (fromProfile) emptyList() else listOfNotNull(mute, pin)
        val remaining = if (fromProfile) contactOptions.drop(4) else (quickActions + extras).filterNot { it in primary }
        val status = when {
            working -> "Working…"
            error != null -> error
            notice != null -> notice
            else -> null
        }
        GroupedOptions(visible, chat.title, dismiss, buttons, working, status, fromPull = fromPull && !fromProfile,
            messageProgress = if (fromProfile) null else vm.optionProgress) { page, show ->
            when (page) {
                OptionPage.Ghost -> ghostMenu?.invoke(working)
                OptionPage.History -> {
                    OptionHeading("Chat history")
                    if (d?.deletable == true) {
                        EndOption("Clear history", MaterialSymbols.CleaningServices, true, !working) { confirm = "clear" }
                        EndOption("Delete conversation", MaterialSymbols.Delete, true, !working) { confirm = "delete" }
                    }
                }
                OptionPage.Safety -> {
                    OptionHeading("Safety")
                    if (d?.user != null) EndOption(if (d.blocked) "Unblock" else "Block",
                        SettingsIcons.Lock, !d.blocked, !working) {
                        if (d.blocked) act("unblock") else confirm = "block"
                    }
                    if (d?.canReport == true) EndOption("Report", VectorIcons.Report, true, !working) { confirm = "report" }
                }
                OptionPage.All -> {
                    val personal = remaining.filterNot { it.label == "Chat background" }
                    if (personal.isNotEmpty()) OptionHeading(if (fromProfile) "Profile" else "Conversation")
                    personal.forEach { entry ->
                        MenuAction(if (entry.label == "Profile") "View profile" else entry.label,
                            entry.icon, enabled = !working) { dismiss(); entry.click() }
                    }
                    if (fromProfile) {
                        if (mute != null) MenuAction(mute.label, mute.icon, enabled = !working, action = mute.click)
                    } else {
                        OptionHeading("Organize")
                        if (d != null) {
                            val read = d.unread > 0 || d.marked
                            MenuAction(if (read) "Mark as read" else "Mark as unread",
                                if (read) MaterialSymbols.DoneAll else VectorIcons.Chat, enabled = !working) { act("read") }
                        }
                        MenuAction(if (chat.archived) "Unarchive" else "Archive",
                            if (chat.archived) MaterialSymbols.Unarchive else MaterialSymbols.Archive, enabled = !working) {
                            vm.archive(chat.id)
                            dismiss()
                        }
                        remaining.filter { it.label == "Chat background" }.forEach { entry ->
                            MenuAction(entry.label, entry.icon, enabled = !working) { dismiss(); entry.click() }
                        }
                        if (d?.canJoin == true) MenuAction(if (chat.kind == com.vector.core.ChatKind.Channel)
                            "Join channel" else "Join group", VectorIcons.PersonPlus, enabled = !working && notice == null) { act("join") }
                    }
                    if ((!fromProfile && (ghostMenu != null || d?.deletable == true || d?.canLeave == true)) || d?.user != null || d?.canReport == true)
                        OptionHeading("Privacy & controls")
                    if (!fromProfile) ghostMenu?.invoke(working)
                    if (!fromProfile && d?.deletable == true) OptionBranch("Chat history", "Clear or delete",
                        ChatMenuEntry("Chat history", MaterialSymbols.CleaningServices) { show(OptionPage.History) }, !working)
                    if (d != null && (d.user != null || d.canReport)) {
                        val actions = listOfNotNull(if (d.user == null) null else if (d.blocked) "Unblock" else "Block",
                            if (d.canReport) "Report" else null)
                        OptionBranch("Safety", actions.joinToString(" or "),
                            ChatMenuEntry("Safety", SettingsIcons.Lock) { show(OptionPage.Safety) }, !working)
                    }
                    if (!fromProfile && d?.canLeave == true) MenuAction("Leave conversation", MaterialSymbols.ArrowBack,
                        true, !working) { confirm = "leave" }
                }
            }
        }
    } else if (!conversation) DefaultActionOverlay(visible, chat.title, { if (!working) dismiss() }, preview, origin, released) {
        val context = data
        val canMute = context != null && vm.contactLibrary != null && chat.id != context.owner
        ghostMenu?.invoke(working)
        extras.forEach { entry -> MenuAction(entry.label,entry.icon,enabled=!working) { dismiss();entry.click() } }
        MenuAction(if(chat.pinned)"Unpin" else "Pin",VectorIcons.Pin,enabled=!working) {
            if (pinLimit?.allow("t:${chat.id}", chat.pinned) != false) vm.pin(chat.id)
            dismiss()
        }
        data?.let { d ->
            if (canMute)
                MenuAction(if (d.muted) "Unmute notifications" else "Mute notifications", SettingsIcons.Bell, enabled = !working) { act("mute") }
            if (d.unread > 0 || d.marked) MenuAction("Mark as read", MaterialSymbols.DoneAll, enabled = !working) { act("read") }
            else MenuAction("Mark as unread", VectorIcons.Chat, enabled = !working) { act("unread") }
        }
        MenuAction(if (chat.archived) "Unarchive" else "Archive",
            if (chat.archived) MaterialSymbols.Unarchive else MaterialSymbols.Archive, enabled = !working) {
            vm.archive(chat.id)
            dismiss()
        }
        data?.let { d ->
            if (d.deletable) {
                MenuAction("Clear history", MaterialSymbols.CleaningServices, true, !working) { confirm = "clear" }
                MenuAction("Delete conversation", MaterialSymbols.Delete, true, !working) { confirm = "delete" }
            }
            if (d.canLeave) MenuAction("Leave conversation", MaterialSymbols.ArrowBack, true, !working) { confirm = "leave" }
            if (d.canJoin) MenuAction(if (chat.kind == com.vector.core.ChatKind.Channel) "Join channel" else "Join group",
                VectorIcons.PersonPlus, enabled = !working && notice == null) { act("join") }
            if (d.user != null) MenuAction(if (d.blocked) "Unblock" else "Block", SettingsIcons.Lock, enabled = !working) {
                if (d.blocked) act("unblock") else confirm = "block"
            }
            if (d.canReport) MenuAction("Report", VectorIcons.Report, true, !working) { confirm = "report" }
        }
        if(data==null && client!=null && error==null)Text("Checking Telegram actions…",color=DefaultDesign.colors.secondary)
        error?.let { Text(it,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall) }
        notice?.let { Text(it, color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.bodySmall) }
        if(working)Text("Working…",color=DefaultDesign.colors.secondary)
    }
    confirm?.let { operation -> ConfirmSettingsAction("${operation.replaceFirstChar { it.uppercase() }} ${chat.title}?",
        when(operation) { "clear" -> "Remove this conversation's history for your account."; "delete" -> "Remove history and this conversation from your chat list."; "leave" -> "Leave this group or channel."; "block" -> "Block this sender on Telegram."; else -> "Report this conversation to Telegram. Telegram may ask for a reason or specific messages." },
        { if(!working)confirm=null }) { if(operation=="report")reportStep() else act(operation) } }
    report?.let { result ->
        DefaultActionOverlay(true, result.optString("title","Report conversation"), { if(!working)report=null }) {
            when(result.optString("@type")) {
                "reportChatResultOptionRequired" -> result.optJSONArray("options")?.let { options -> for(i in 0 until options.length()) {
                    val option=options.getJSONObject(i);MenuAction(option.optString("text"),SettingsIcons.Controls,enabled=!working) { reportStep(option.optString("id")) }
                } }
                "reportChatResultTextRequired" -> { DefaultInput(reportText,{reportText=it},"Details");MenuAction("Send report",VectorIcons.Send,enabled=!working && (reportText.isNotBlank() || result.optBoolean("is_optional"))) {reportStep(result.optString("option_id"),reportText)} }
                else -> Text("Telegram requires specific messages. Long-press an offending incoming message and choose More → Report.",color=DefaultDesign.colors.text)
            }
            error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
        }
    }
}
