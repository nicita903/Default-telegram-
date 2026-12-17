package com.vector.messenger.signal

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.core.Delivery
import com.vector.core.Message
import com.vector.core.identity.CoreMessageId
import com.vector.core.messaging.MessagingEngine
import com.vector.core.provider.*
import com.vector.messenger.design.*
import com.vector.messenger.feature.AdaptiveMessageInput
import com.vector.messenger.feature.ChatWallpaperSurface
import com.vector.messenger.feature.LocalAppearance
import com.vector.messenger.feature.MessageBubble
import com.vector.messenger.feature.MessageStatusTransitions
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun SignalWorkspace(inbox: SignalInbox, engine: MessagingEngine, link: SignalLink, close: () -> Unit, direct: Boolean = false) {
    val peers by inbox.peers.collectAsStateWithLifecycle()
    val page by inbox.page.collectAsStateWithLifecycle()
    val state by link.provider.connection.collectAsStateWithLifecycle()
    val error by inbox.error.collectAsStateWithLifecycle()
    val typing by inbox.typing.collectAsStateWithLifecycle()
    val peer = peers.firstOrNull { it.id.remoteId == page.peer }
    val accent = MaterialTheme.colorScheme.primary
    BackHandler(peer != null) { if (direct) close() else inbox.open("") }
    Column(Modifier.fillMaxSize().designCanvas().safeDrawingPadding().imePadding().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Canvas(Modifier.size(24.dp)) {
                drawCircle(accent, size.minDimension * .34f)
                drawCircle(accent, size.minDimension * .46f, style = Stroke(1.5.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 2.dp.toPx()))))
            }
            Column(Modifier.weight(1f)) {
                Text(peer?.name ?: "Signal", style = MaterialTheme.typography.titleLarge, maxLines = 1)
                Text(if (peer != null && typing == page.peer) "Typing…" else "Signal · " + state.name,
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!direct && peer != null) TextButton(onClick = { inbox.open("") }) { Text("Chats") }
            DefaultIconControl(MaterialSymbols.Close, "Close Signal", close, quiet = true)
        }
        if (inbox.cached) TextButton(onClick = link::restore) { Text("Offline · Reconnect to Signal") }
        else if (state == ProviderConnectionState.Disconnected) TextButton(onClick = inbox::reconnect) { Text("Reconnect") }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        AnimatedContent(page.peer, modifier = Modifier.weight(1f), label = "Signal chat") { id ->
            if (id.isEmpty()) {
                var username by remember { mutableStateOf("") }
                val reads by inbox.readReceipts.collectAsStateWithLifecycle()
                val indicators by inbox.typingIndicators.collectAsStateWithLifecycle()
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val progress by inbox.syncState.collectAsStateWithLifecycle()
                    Text(progress, style = MaterialTheme.typography.bodyMedium)
                    val history by inbox.history.collectAsStateWithLifecycle()
                    Text(history,
                        style = MaterialTheme.typography.bodySmall)
                    if (!inbox.primary || inbox.discoverContacts) TextButton(onClick = inbox::requestSync, enabled = state == ProviderConnectionState.Connected &&
                        progress != "Requesting contacts" && progress != "Downloading contacts") { Text("Refresh contacts") }
                    OutlinedTextField(username, { username = it }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("Exact Signal username") }, placeholder = { Text("username.12") })
                    DefaultAction("Open conversation", { inbox.lookup(username) }, emphasized = true,
                        enabled = username.isNotBlank() && state == ProviderConnectionState.Connected)
                    if (!inbox.cached && peers.none { it.self }) DefaultAction("Note to Self", inbox::openNotes)
                    peers.forEach { entry ->
                        DefaultAction(entry.name + if (entry.changed) " · Check safety number" else "",
                            { inbox.open(entry.id.remoteId) })
                    }
                    HorizontalDivider()
                    Text("Privacy", style = MaterialTheme.typography.titleMedium)
                    Text("Ghosty suppresses outgoing typing indicators and read receipts when active.",
                        style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Typing indicators", Modifier.weight(1f))
                        Switch(indicators, { inbox.privacy(reads, it) })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Read receipts", Modifier.weight(1f))
                        Switch(reads, { inbox.privacy(it, indicators) })
                    }
                    if (inbox.primary || inbox.cached || state == ProviderConnectionState.Unavailable) RemoveAction(link, true)
                    else RemoveAction(link, false)
                }
            } else if (peer != null && peer.id.remoteId == id) {
                ConversationScreen(inbox, engine, peer, page)
            }
        }
    }
}

private fun SignalRow.presentationId() = timestamp * 2 + if (outgoing) 1 else 0
private val clockFormat = DateTimeFormatter.ofPattern("HH:mm")

/** Only create numeric presentation keys inside this composition. All commands use scoped IDs. */
@Composable
private fun ConversationScreen(inbox: SignalInbox, engine: MessagingEngine, peer: SignalPeer, page: SignalPage) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    val transitions = remember { MessageStatusTransitions() }
    var reply by remember { mutableStateOf<SignalRow?>(null) }
    var actions by remember { mutableStateOf<SignalRow?>(null) }
    var draft by remember { mutableStateOf(TextFieldValue()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var compare by remember { mutableStateOf(false) }
    val number by inbox.safetyNumber.collectAsStateWithLifecycle()
    val accounts by engine.accounts.accounts.collectAsStateWithLifecycle()
    val writable = !peer.expires && !peer.changed && accounts.any { it.id == peer.id.accountId } &&
        engine.supports(peer.id.accountId, CoreCapability.Text)
    val rows = page.rows
    val view = remember(rows) {
        rows.map { row ->
            val delivery = when (row.status) {
                SignalStatus.Received -> Delivery.Received
                SignalStatus.Sending -> Delivery.Sending
                SignalStatus.Failed -> Delivery.Failed
                SignalStatus.Read -> Delivery.Read
                else -> Delivery.Sent
            }
            val time = clockFormat.format(Instant.ofEpochMilli(row.timestamp).atZone(ZoneId.systemDefault()))
            Message(row.presentationId(), 0, row.body, time, delivery, replyTo = row.replyId?.let { 1L },
                date = row.timestamp / 1000, outgoing = row.outgoing)
        }
    }
    val byId = remember(view) { rows.indices.associate { rows[it].id to view[it] } }
    LaunchedEffect(page.peer, rows.firstOrNull()?.id) {
        if (peer.unread == 0 && rows.firstOrNull()?.outgoing == true && list.firstVisibleItemIndex == 0) list.animateScrollToItem(0)
    }
    val reads by inbox.readReceipts.collectAsStateWithLifecycle()
    LaunchedEffect(page.peer, reads) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }.filter { it.endsWith("r") } }
            .distinctUntilChanged().collect { if (it.isNotEmpty()) inbox.visible(page.peer, it) }
    }
    Column(Modifier.fillMaxSize()) {
        if (peer.expires) Text("Sending is unavailable for disappearing messages.")
        if (!peer.self && !inbox.cached) TextButton(onClick = { compare = true; inbox.safety(page.peer) }) {
            Text(when {
                peer.changed -> "Identity changed · Compare safety number"
                peer.verified -> "Verified · View safety number"
                else -> "Verify safety number"
            })
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            ChatWallpaperSurface(LocalAppearance.current.wallpaper, Modifier.matchParentSize())
            LazyColumn(Modifier.fillMaxSize(), state = list, reverseLayout = true,
            verticalArrangement = Arrangement.spacedBy(5.dp)) {
            itemsIndexed(view, key = { i, _ -> rows[i].id }) { i, message ->
                val row = rows[i]
                Column(Modifier.fillMaxWidth().animateItem(), horizontalAlignment = if (row.outgoing) Alignment.End else Alignment.Start) {
                    MessageBubble(message, row.replyId?.let(byId::get),
                        MessageGrouping.position(view.getOrNull(i+1), message, view.getOrNull(i-1)),
                        onActions = { actions = row }, onReply = { if (writable) reply = row },
                        onReaction = {}, onCancelUpload = {}, onRetryUpload = {}, onOpenAttachment = {},
                        mediaViewModel = null, mediaItem = null, onMedia = {}, statusVisible = true,
                        statusTransitions = transitions, statusSession = 0, reactionsEnabled = false)
                    if (row.outgoing) Text(row.status.name, style = MaterialTheme.typography.labelSmall,
                        color = if (row.status == SignalStatus.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (page.older) item { TextButton(onClick = inbox::older) { Text("Load earlier messages") } }
            }
        }
        if (writable) AdaptiveMessageInput(0, reply?.presentationId(), draft, {
            if (draft.text != it.text) inbox.composing(page.peer, it.text.isNotBlank())
            draft = it
        }, live = true, enabled = true, busy = busy, recording = false, editing = false,
            contextTitle = reply?.let { "Reply" }, contextText = reply?.body.orEmpty(), onCancelContext = { reply = null },
            attachmentName = null, onRemoveAttachment = {}, error = error, onAttach = {}, textOnly = true, onSubmit = {
                if (!busy && draft.text.isNotBlank()) {
                    busy = true
                    val text = draft.text
                    val target = reply?.let { CoreMessageId(peer.id, it.id) }
                    scope.launch {
                        try {
                            when (val result = engine.sendText(peer.id, text, target)) {
                                is CoreResult.Success -> {
                                    if (draft.text == text) draft = TextFieldValue()
                                    reply = null
                                    error = null
                                    haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                                    inbox.composing(page.peer, false)
                                }
                                is CoreResult.Failure -> error = if (result.error == ProviderError.TextTooLong)
                                    "Text exceeds the 2,000-byte limit." else "Message could not be queued."
                            }
                        } finally { busy = false }
                    }
                }
            })
    }
    val displayed = number
    if (compare && displayed != null) DefaultDialog("Compare safety numbers", { compare = false }) {
        Text("Compare all digits with your contact through a trusted channel before confirming.")
        Text(displayed.chunked(5).chunked(4).joinToString("\n") { it.joinToString(" ") },
            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
        if (peer.changed) Text("Confirming replaces the old identity and cancels its pending messages.")
        DefaultAction("Numbers match", { inbox.verify(page.peer, displayed); compare = false })
        DefaultAction("Cancel", { compare = false })
    }
    actions?.let { row ->
        DefaultDialog("Message", { actions = null }) {
            if (writable) DefaultAction("Reply", { reply = row; actions = null })
            DefaultAction("Copy", {
                val clip = ClipData.newPlainText("Signal", row.body)
                clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                actions = null
            })
        }
    }
}
