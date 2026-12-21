package com.vector.messenger.signal

import android.content.ClipData
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.vector.messenger.feature.DocumentDraft
import com.vector.messenger.feature.DocumentDrafts
import com.vector.messenger.feature.readDocumentDraft
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.core.Delivery
import com.vector.core.Message
import com.vector.core.identity.CoreMessageId
import com.vector.core.model.CoreMessageRef
import com.vector.core.messaging.MessagingEngine
import com.vector.core.provider.*
import com.vector.messenger.design.*
import com.vector.messenger.feature.AdaptiveMessageInput
import com.vector.messenger.feature.ChatWallpaperSurface
import com.vector.messenger.feature.LocalAppearance
import com.vector.messenger.feature.MessageBubble
import com.vector.messenger.feature.MenuAction
import com.vector.messenger.feature.MessageStatusTransitions
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun SignalConversation(inbox: SignalInbox, engine: MessagingEngine, link: SignalLink, close: () -> Unit) {
    val peers by inbox.peers.collectAsStateWithLifecycle()
    val page by inbox.page.collectAsStateWithLifecycle()
    val peer = peers.firstOrNull { it.id.remoteId == page.peer } ?: return
    val state by link.provider.connection.collectAsStateWithLifecycle()
    val error by inbox.error.collectAsStateWithLifecycle()
    val typing by inbox.typing.collectAsStateWithLifecycle()
    val listing = remember(peer) { SignalListing(peer.id, peer.stableKey, peer.name, "", peer.last, peer.pinned,
        peer.unread, peer.contact, peer.photo) }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DefaultIconControl(MaterialSymbols.ArrowBack, "Back to chats", close)
            Box {
                SignalContactPortrait(listing)
                Box(Modifier.align(Alignment.BottomEnd).background(MaterialTheme.colorScheme.surface,
                    DefaultDesign.avatarShape)) { com.vector.messenger.feature.ProviderMark() }
            }
            Column(Modifier.weight(1f)) {
                Text(peer.name, style = MaterialTheme.typography.titleMedium, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text(when {
                    inbox.cached -> "Offline"
                    typing == page.peer -> "Typing…"
                    state == ProviderConnectionState.Connected -> "Signal"
                    else -> state.name
                }, style = MaterialTheme.typography.labelMedium, color = DefaultDesign.colors.secondary)
            }
            if (inbox.cached) TextButton(onClick = link::restore) { Text("Reconnect") }
            else if (state == ProviderConnectionState.Disconnected) TextButton(onClick = inbox::reconnect) { Text("Reconnect") }
        }
        error?.let { Text(it, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        key(peer.id) { ConversationScreen(inbox, engine, peer, page, close) }
    }
}

private fun SignalRow.presentationId() = timestamp * 2 + if (outgoing) 1 else 0
private fun timerLabel(seconds: Int) = when {
    seconds == 0 -> "Off"
    seconds % 86400 == 0 -> "${seconds / 86400}d"
    seconds % 3600 == 0 -> "${seconds / 3600}h"
    seconds % 60 == 0 -> "${seconds / 60}m"
    else -> "${seconds}s"
}
private val clockFormat = DateTimeFormatter.ofPattern("HH:mm")

/** Only create numeric presentation keys inside this composition. All commands use scoped IDs. */
@Composable
private fun ConversationScreen(inbox: SignalInbox, engine: MessagingEngine, peer: SignalPeer, page: SignalPage, close: () -> Unit) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    val transitions = remember { MessageStatusTransitions("Sent to Signal") }
    var replyId by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<String?>(null) }
    var search by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var timers by remember { mutableStateOf(false) }
    var matches by remember { mutableStateOf<List<SignalRow>>(emptyList()) }
    LaunchedEffect(query, page, search) {
        matches = emptyList()
        if (search && query.isNotBlank()) {
            kotlinx.coroutines.delay(220)
            matches = inbox.search(peer.id, query.trim())
        }
    }
    var actions by remember { mutableStateOf<String?>(null) }
    var draft by remember { mutableStateOf(TextFieldValue()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var documents by remember { mutableStateOf<List<DocumentDraft>>(emptyList()) }
    var once by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var gallery by remember { mutableStateOf(false) }
    fun selectFiles(uris: List<android.net.Uri>) {
        if (uris.isNotEmpty()) scope.launch {
            busy = true
            try {
                documents = withContext(Dispatchers.IO) {
                    require(uris.size <= 10)
                    uris.distinct().map { context.contentResolver.readDocumentDraft(it, false).also { d ->
                        require(d.size in 1..104857600L)
                    } }
                }
                once = false
                error = null
            } catch (_: Exception) { error = "Choose up to 10 readable files, each 1 byte to 100 MiB." }
            finally { busy = false }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { selectFiles(it) }
    if (gallery) {
        var selected by remember { mutableStateOf<List<String>>(emptyList()) }
        val library = remember(context) { com.vector.messenger.feature.media.LocalPhotoGallery(context.applicationContext) }
        com.vector.messenger.feature.media.PhotoGalleryPanel(library, selected, com.vector.core.media.PhotoQuality.FILE,
            busy, false, error, { selected = it }, null, {
                gallery = false
                selectFiles(selected.map { android.net.Uri.parse(it) })
            }, { gallery = false }, maxSelection = 10, confirmLabel = "Attach",
            onDocument = { gallery = false; picker.launch(arrayOf("*/*")) })
    }
    if (picking) DefaultActionOverlay(true, "Attach", { picking = false }, onClosed = { picking = false }) {
        MenuAction("Photo gallery", VectorIcons.Views) { picking = false; gallery = true }
        MenuAction("Photos and videos", VectorIcons.VideoCamera) {
            picking = false
            picker.launch(arrayOf("image/*", "video/*"))
        }
        MenuAction("Documents", VectorIcons.Attach) {
            picking = false
            picker.launch(arrayOf("*/*"))
        }
    }
    var compare by remember { mutableStateOf(false) }
    val number by inbox.safetyNumber.collectAsStateWithLifecycle()
    val accounts by engine.accounts.accounts.collectAsStateWithLifecycle()
    val phoneOnly = page.peer.startsWith("PNI:")
    val writable = !peer.request && !inbox.cached && peer.action == null && !peer.expires && !peer.changed && accounts.any { it.id == peer.id.accountId } &&
        engine.supports(peer.id.accountId, CoreCapability.Text)
    val rows = if (search && query.isNotBlank()) matches else page.rows
    val reply = rows.firstOrNull { it.id == replyId }
    val editRow = rows.firstOrNull { it.id == editing }
    LaunchedEffect(editing, editRow?.id, peer.changed) {
        if (editing != null && (editRow == null || peer.changed)) {
            editing = null
            draft = TextFieldValue()
        }
    }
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
            Message(row.presentationId(), 0, if (row.once) {
                if (row.viewed || (row.opened && !row.outgoing)) "View once · Opened" else "View once"
            } else row.body.ifEmpty { row.preview }, time, delivery, replyTo = row.replyId?.let { 1L },
                date = row.timestamp / 1000, outgoing = row.outgoing)
        }
    }
    val byId = remember(view) { rows.indices.associate { rows[it].id to view[it] } }
    LaunchedEffect(page.peer, rows.firstOrNull()?.id) {
        if (peer.unread == 0 && rows.firstOrNull()?.outgoing == true && list.firstVisibleItemIndex == 0) list.animateScrollToItem(0)
    }
    val reads by inbox.readReceipts.collectAsStateWithLifecycle()
    LaunchedEffect(page.peer, reads, search, peer.request) {
        if (search || peer.request) return@LaunchedEffect
        snapshotFlow { list.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }.filter { it.endsWith("r") } }
            .distinctUntilChanged().collect { if (it.isNotEmpty()) inbox.visible(page.peer, it) }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        DefaultIconControl(MaterialSymbols.Search, "Search conversation", {
            search = !search
            query = ""
            replyId = null
            haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
        })
        if (phoneOnly) {
            Text(if (peer.changed) "Phone identity changed · Sending paused" else "Safety number available after an authenticated reply",
                style = MaterialTheme.typography.labelSmall)
        } else if (!peer.self && !inbox.cached) TextButton(onClick = { compare = true; inbox.safety(page.peer) }) {
            Text(when {
                peer.changed -> "Identity changed · Compare safety number"
                peer.verified -> "Verified · View safety number"
                else -> "Verify safety number"
            })
        }
        Spacer(Modifier.weight(1f))
        if (!phoneOnly && !inbox.cached && !peer.changed && peer.action == null) Box {
            TextButton(onClick = { timers = true }) {
                Text(if (peer.seconds > 0) timerLabel(peer.seconds) else "Timer")
            }
            DropdownMenu(expanded = timers, onDismissRequest = { timers = false }) {
                Text("Disappearing messages", Modifier.padding(12.dp), style = MaterialTheme.typography.labelLarge)
                for (seconds in listOf(0, 30, 300, 3600, 86400, 604800, 2419200)) {
                    DropdownMenuItem(text = { Text(timerLabel(seconds)) }, onClick = {
                        timers = false
                        haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                        inbox.timer(peer.id, seconds)
                    })
                }
            }
        }
        }
        if (peer.expires) Text("Choose a timer to resume sending.")
        peer.action?.let { status ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(status, Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.bodySmall)
                if (status != "Update pending" && !peer.changed && !inbox.cached) {
                    TextButton(onClick = { inbox.retryUpdate(peer.id, false) }) { Text("Retry") }
                    TextButton(onClick = { inbox.retryUpdate(peer.id, true) }) { Text("Dismiss") }
                }
            }
        }
        androidx.compose.animation.AnimatedVisibility(visible = search) {
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(8.dp), singleLine = true,
                label = { Text("Search messages") }, trailingIcon = {
                    TextButton(onClick = { search = false; query = "" }) { Text("Done") }
                }, supportingText = { Text("Up to 100 latest matches") })
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            ChatWallpaperSurface(LocalAppearance.current.wallpaper, Modifier.matchParentSize())
            LazyColumn(Modifier.fillMaxSize(), state = list, reverseLayout = true,
            verticalArrangement = Arrangement.spacedBy(5.dp)) {
            itemsIndexed(view, key = { i, _ -> rows[i].id }) { i, message ->
                val row = rows[i]
                Column(Modifier.fillMaxWidth().animateItem(), horizontalAlignment = if (row.outgoing) Alignment.End else Alignment.Start) {
                    if ((row.files.isNotEmpty() || row.once) && !(row.once && row.outgoing)) {
                        SignalAttachments(inbox, CoreMessageId(peer.id, row.id), row.files, row.once, row.seconds > 0)
                    }
                    MessageBubble(message, row.replyId?.let(byId::get),
                        MessageGrouping.position(view.getOrNull(i+1), message, view.getOrNull(i-1)),
                        onActions = { actions = row.id }, onReply = { if (writable && row.accepted && !row.once && !search && editing == null && !once) replyId = row.id },
                        onReaction = {}, onCancelUpload = {}, onRetryUpload = {}, onOpenAttachment = {},
                        mediaViewModel = null, mediaItem = null, onMedia = {}, statusVisible = true,
                        statusTransitions = transitions, statusSession = 0, reactionsEnabled = false)
                    val detail = listOfNotNull(row.mine.ifEmpty { null }, row.theirs.ifEmpty { null },
                        if (row.timestamp != row.revision) "Edited" else null,
                        if (row.seconds > 0) timerLabel(row.seconds) else null).joinToString("  ")
                    if (detail.isNotEmpty()) Text(detail, Modifier.padding(horizontal = 14.dp), style = MaterialTheme.typography.labelMedium)
                    if (row.outgoing) Row(Modifier.padding(end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (row.status == SignalStatus.Sending) "Pending" else row.status.name,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (row.status == SignalStatus.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                        if (writable && row.retryable) TextButton(onClick = { inbox.retryMessage(CoreMessageId(peer.id, row.id)) }) {
                            Text("Retry")
                        }
                    }
                    row.failure?.let { Text(it, Modifier.padding(horizontal = 14.dp), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error) }
                }
            }
            if (page.older && !search) item { TextButton(onClick = inbox::older) { Text("Load earlier messages") } }
            }
        }
        if (peer.request && !inbox.cached) {
            Text("Message request · Decisions apply on this device", Modifier.padding(horizontal = 16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                SignalInbox.RequestDecision.entries.forEach { choice ->
                    TextButton(onClick = {
                        inbox.respond(page.peer, choice)
                        if (choice != SignalInbox.RequestDecision.Accept) close()
                    }) { Text(choice.name) }
                }
            }
        }
        if (writable && !search) AdaptiveMessageInput(0, (editRow ?: reply)?.presentationId(), draft, {
            if (draft.text != it.text) inbox.composing(page.peer, it.text.isNotBlank())
            if (it.text.isNotEmpty()) once = false
            draft = it
        }, live = true, enabled = true, busy = busy, recording = false, editing = editing != null,
            contextTitle = if (editing != null) "Edit message" else reply?.let { "Reply" },
            contextText = (editRow ?: reply)?.body.orEmpty(), onCancelContext = {
                replyId = null
                if (editing != null) draft = TextFieldValue()
                editing = null
            },
            attachmentName = documents.firstOrNull()?.name, onRemoveAttachment = { documents = emptyList(); once = false },
            attachmentContent = {
                Column {
                    DocumentDrafts(documents, !busy) { documents = documents - it; once = false }
                    if (!peer.self && documents.size == 1 && reply == null && draft.text.isEmpty() &&
                        (documents[0].mime.startsWith("image/") || documents[0].mime.startsWith("video/"))) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(once, { once = it }, enabled = !busy)
                            Text("View once")
                        }
                    }
                }
            },
            error = error, onAttach = { picking = true }, textOnly = true, allowFiles = !phoneOnly, onSubmit = {
                if (!busy && (draft.text.isNotBlank() || documents.isNotEmpty())) {
                    busy = true
                    val text = draft.text
                    val target = reply?.let { CoreMessageId(peer.id, it.id) }
                    scope.launch {
                        try {
                            if (documents.isNotEmpty()) {
                                val sources = documents.map { doc ->
                                    SignalSource(doc.name, doc.mime, doc.size) {
                                        checkNotNull(context.contentResolver.openInputStream(android.net.Uri.parse(doc.uri)))
                                    }
                                }
                                if (inbox.sendMedia(peer.id, text, target, sources, once)) {
                                    documents = emptyList()
                                    once = false
                                    replyId = null
                                    draft = TextFieldValue()
                                    error = null
                                    haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                                } else error = if (once) "View once requires one photo or video without a caption." else "Could not encrypt or queue the attachment."
                                return@launch
                            }
                            val edit = editing
                            if (edit != null) {
                                if (engine.edit(CoreMessageRef(CoreMessageId(peer.id, edit)), text) is CoreResult.Success) {
                                    editing = null
                                    draft = TextFieldValue()
                                    error = null
                                    haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                                } else error = "Cannot edit this message. Check its age and length."
                                return@launch
                            }
                            when (val result = engine.sendText(peer.id, text, target)) {
                                is CoreResult.Success -> {
                                    if (draft.text == text) draft = TextFieldValue()
                                    replyId = null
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
    rows.firstOrNull { it.id == deleting }?.let { row ->
        DefaultDialog("Delete message?", { deleting = null }) {
            Text("Deleting for everyone is best effort. Other people may have saved a copy.")
            if (!phoneOnly && row.canDelete(System.currentTimeMillis())) DefaultAction("Delete for everyone", {
                inbox.delete(CoreMessageId(peer.id, row.id), true)
                deleting = null
            })
            DefaultAction("Delete on this device", {
                inbox.delete(CoreMessageId(peer.id, row.id), false)
                deleting = null
            })
            DefaultAction("Cancel", { deleting = null })
        }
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
    actions?.let { selected ->
        var visible by remember(selected) { mutableStateOf(true) }
        val row = rows.firstOrNull { it.id == selected } ?: return@let
        DefaultActionOverlay(visible, "Message", { visible = false }, onClosed = { actions = null }) {
            if (writable && row.retryable) MenuAction("Retry message", VectorIcons.Refresh) {
                inbox.retryMessage(CoreMessageId(peer.id, row.id))
                visible = false
            }
            if (!phoneOnly && writable && row.accepted && !search && editing == null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    for (emoji in listOf("❤️", "👍", "😂", "😮", "😢", "👎")) {
                        TextButton(onClick = {
                            scope.launch {
                                if (engine.react(CoreMessageRef(CoreMessageId(peer.id, row.id)), emoji) is CoreResult.Failure)
                                    error = "Could not queue reaction."
                            }
                            haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                            visible = false
                        }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(0.dp)) {
                            Text(emoji, style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.background(if (row.mine == emoji) MaterialTheme.colorScheme.primaryContainer
                                    else androidx.compose.ui.graphics.Color.Transparent, DefaultDesign.avatarShape))
                        }
                    }
                }
                if (!row.once && !once) MenuAction("Reply", VectorIcons.Reply) { replyId = row.id; visible = false }
                if (documents.isEmpty() && row.canEdit(System.currentTimeMillis(), peer.self) && draft.text.isEmpty()) {
                    MenuAction("Edit", MaterialSymbols.Edit) {
                        replyId = null
                        editing = row.id
                        draft = TextFieldValue(row.body, androidx.compose.ui.text.TextRange(row.body.length))
                        visible = false
                    }
                }
                MenuAction("Delete", MaterialSymbols.Delete, destructive = true) { deleting = row.id; visible = false }
            }
            if (!row.once && row.body.isNotEmpty()) MenuAction("Copy", VectorIcons.Copy) {
                val clip = ClipData.newPlainText("Signal", row.body)
                clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                visible = false
            }
        }
    }
}
