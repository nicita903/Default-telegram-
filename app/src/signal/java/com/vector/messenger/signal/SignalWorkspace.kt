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
import androidx.compose.foundation.clickable
import androidx.compose.animation.core.*
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.lifecycle.repeatOnLifecycle
import com.vector.messenger.feature.*
import com.vector.messenger.feature.profile.nameScreenBounds
import com.vector.core.MessageReaction


private fun SignalRow.presentationId() = timestamp * 2 + if (outgoing) 1 else 0
private fun timerLabel(seconds: Int) = when {
    seconds == 0 -> "Off"
    seconds % 86400 == 0 -> "${seconds / 86400}d"
    seconds % 3600 == 0 -> "${seconds / 3600}h"
    seconds % 60 == 0 -> "${seconds / 60}m"
    else -> "${seconds}s"
}
private val clockFormat = DateTimeFormatter.ofPattern("HH:mm")

@Composable
internal fun SignalConversation(inbox: SignalInbox, engine: MessagingEngine, link: SignalLink, close: () -> Unit) {
    val peers by inbox.peers.collectAsStateWithLifecycle()
    val page by inbox.page.collectAsStateWithLifecycle()
    val peer = peers.firstOrNull { it.id.remoteId == page.peer } ?: return
    val state by link.provider.connection.collectAsStateWithLifecycle()
    val problem by inbox.error.collectAsStateWithLifecycle()
    val typing by inbox.typing.collectAsStateWithLifecycle()
    val listing = remember(peer) { SignalListing(peer.id, peer.stableKey, peer.name, "", peer.last, peer.pinned,
        peer.unread, peer.contact, peer.photo, peer.phone, peer.username) }
    key(inbox, peer.id) {
        CompositionLocalProvider(LocalExpressions provides null) {
            SignalThread(inbox, engine, peer, page, close, listing, link, state, typing == page.peer, problem)
        }
    }
}

@Composable
private fun SignalThread(inbox: SignalInbox, engine: MessagingEngine, peer: SignalPeer, page: SignalPage,
    close: () -> Unit, listing: SignalListing, link: SignalLink, state: ProviderConnectionState, typing: Boolean, problem: String?) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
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
    val delivered = rememberUpdatedState(remember(rows) {
        rows.filter { it.status == SignalStatus.Delivered }.mapTo(hashSetOf()) { it.presentationId() }
    })
    val transitions = remember {
        MessageStatusTransitions("Sent to Signal") { if (it in delivered.value) "Delivered" else "Sent to Signal" }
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
            } else if (row.files.isEmpty()) row.body.ifEmpty { row.preview } else row.body,
                if (row.seconds > 0) timerLabel(row.seconds) + " · " + time else time, delivery,
                replyTo = row.replyId?.let { 1L }, date = row.timestamp / 1000, outgoing = row.outgoing,
                canSave = !row.once && row.seconds == 0, editedAtEpochSeconds = row.revision.takeIf { it != row.timestamp }?.div(1000),
                reactions = listOf(row.mine, row.theirs).filter(String::isNotEmpty).groupingBy { it }.eachCount()
                    .map { (emoji, count) -> MessageReaction(emoji, count, row.mine == emoji) })
        }
    }
    val byId = remember(view) { rows.indices.associate { rows[it].id to view[it] } }
    val reads by inbox.readReceipts.collectAsStateWithLifecycle()
    val appearance = LocalAppearance.current
    val motion = LocalAvatarMotion.current
    val personalization = LocalPersonalization.current
    val nameBounds = remember { arrayOfNulls<Rect>(1) }
    var options by remember { mutableStateOf(false) }
    var profile by remember { mutableStateOf(false) }
    var wallpaper by remember { mutableStateOf(false) }
    var privacy by remember { mutableStateOf(false) }
    val indicators by inbox.typingIndicators.collectAsStateWithLifecycle()
    val subtitle = when {
        inbox.cached -> "Offline"
        typing -> "Typing…"
        state == ProviderConnectionState.Connected -> "Signal"
        else -> state.name
    }
    fun showSearch() {
        search = true
        query = ""
        replyId = null
    }
    if (profile) SignalContactProfile(listing, nameBounds[0], { profile = false }, { profile = false }, {
        profile = false
        showSearch()
    })
    if (wallpaper && personalization != null) WallpaperEditor(personalization, listing.key,
        onDismiss = { wallpaper = false }, allowTelegram = false)
    if (privacy) DefaultDialog("Message privacy", { privacy = false }) {
        Text("Ghosty suppresses both signals when active.")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Read receipts", Modifier.weight(1f))
            Switch(reads, { inbox.privacy(it, indicators) })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Typing indicators", Modifier.weight(1f))
            Switch(indicators, { inbox.privacy(reads, it) })
        }
    }
    if (timers) DefaultActionOverlay(true, "Disappearing messages", { timers = false }) {
        for (seconds in listOf(0, 30, 300, 3600, 86400, 604800, 2419200)) {
            MenuAction(timerLabel(seconds), if (peer.seconds == seconds) VectorIcons.Check else VectorIcons.Clock) {
                timers = false
                inbox.timer(peer.id, seconds)
            }
        }
    }
    DefaultActionOverlay(options, peer.name, { options = false }, showTitle = false) {
        ConversationQuickActions(listOf(
            ChatMenuEntry("Profile", SettingsIcons.User) { options = false; profile = true },
            ChatMenuEntry("Search", MaterialSymbols.Search) { options = false; showSearch() }
        ), enabled = true)
        if (personalization != null) MenuAction("Chat background", MaterialSymbols.Wallpaper) { options = false; wallpaper = true }
        MenuAction(if (peer.pinned) "Unpin" else "Pin", VectorIcons.Pin) { options = false; pinSignal(listing) }
        if (!inbox.cached && !peer.self) {
            MenuAction("Message privacy", SettingsIcons.User) { options = false; privacy = true }
            if (!phoneOnly) MenuAction(if (peer.verified) "Verified · View safety number" else "Verify safety number", VectorIcons.Check) {
                options = false
                compare = true
                inbox.safety(page.peer)
            }
        }
        if (!phoneOnly && !inbox.cached && !peer.changed && !peer.request && peer.action == null)
            MenuAction("Disappearing messages · " + timerLabel(peer.seconds), VectorIcons.Clock) { options = false; timers = true }
        if (inbox.cached || state == ProviderConnectionState.Disconnected) MenuAction("Reconnect", VectorIcons.Refresh) {
            options = false
            if (inbox.cached) link.restore() else inbox.reconnect()
        }
    }
    androidx.activity.compose.BackHandler(enabled = search) { search = false; query = "" }
    var composerHeight by remember { mutableIntStateOf(0) }
    var chromeHeight by remember { mutableIntStateOf(0) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val unread = remember { peer.unread }
    val head = remember { page.rows.firstOrNull()?.timestamp ?: Long.MAX_VALUE }
    val boundary = remember(page.rows, unread) {
        if (unread > 0) page.rows.asSequence().filter { !it.outgoing && it.timestamp <= head }.elementAtOrNull(unread - 1)?.id else null
    }
    val lightweight = useLightweightEffects()
    var anchor by remember { mutableStateOf<Rect?>(null) }
    val selection = remember { MessageSelection() }
    val entrance = { motion?.flight?.let { if (it.returning) it.openedFraction else it.progress.value } ?: 1f }
    val away by remember { derivedStateOf { list.firstVisibleItemIndex > 1 } }
    LaunchedEffect(rows.firstOrNull()?.id, search) {
        if (!search && !away && rows.isNotEmpty()) list.animateScrollToItem(0)
    }
    fun react(row: SignalRow, emoji: String) {
        if (!writable || phoneOnly || !row.accepted || search || row.once) return
        scope.launch {
            if (engine.react(CoreMessageRef(CoreMessageId(peer.id, row.id)), if (emoji == "❤") "❤️" else emoji) is CoreResult.Failure)
                error = "Could not queue reaction."
        }
    }
    LaunchedEffect(actions, rows) {
        if (actions != null && rows.none { it.id == actions }) actions = null
    }
    val obscured = profile || options || wallpaper || compare || privacy || actions != null || timers || deleting != null
    Scaffold(containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout),
        topBar = {
            Column {
                DefaultHeader(title = peer.name, subtitle = subtitle, compactConversation = true,
                    avatarName = peer.name, onContact = { profile = true },
                    conversationNameModifier = Modifier.graphicsLayer { alpha = if (motion?.profileMoving == true) 0f else 1f }
                        .onGloballyPositioned { nameBounds[0] = it.nameScreenBounds() },
                    conversationAvatar = {
                        Box(Modifier.clickable(onClickLabel = "Open contact profile") { profile = true }) { SignalAvatar(listing, 34) }
                    }, leading = {
                        DefaultIconControl(MaterialSymbols.ArrowBack, "Back to chats", { if (search) search = false else close() }, quiet = true)
                    }, trailing = {
                        DefaultIconControl(MaterialSymbols.MoreVert, "Chat options", { options = true }, quiet = true)
                    })
                if (peer.changed) TextButton(onClick = {
                    if (!phoneOnly) { compare = true; inbox.safety(page.peer) }
                }, enabled = !phoneOnly && !inbox.cached) {
                    Text(if (phoneOnly) "Phone identity changed · Sending paused" else "Identity changed · Compare safety number",
                        color = MaterialTheme.colorScheme.error)
                }
                problem?.let { Text(it, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall) }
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
            }
        }) { padding ->
        val direction = LocalLayoutDirection.current
        val top = padding.calculateTopPadding()
        val topPx = with(LocalDensity.current) { top.roundToPx() }
        LaunchedEffect(lifecycle, page.peer, page.rows.size, page.older, reads, search, peer.request, obscured, topPx) {
            if (search || obscured) return@LaunchedEffect
            lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
                var loading = false
                snapshotFlow {
                    val layout = list.layoutInfo
                    val oldest = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
                    val visible = layout.visibleItemsInfo.mapNotNull { item ->
                        val id = item.key as? String ?: return@mapNotNull null
                        val pixels = conversationVisiblePixels(item.offset, item.size, layout.viewportStartOffset,
                            layout.viewportEndOffset, topPx, composerHeight)
                        val available = layout.viewportEndOffset - layout.viewportStartOffset - topPx - composerHeight
                        id.takeIf { it.endsWith("r") && pixels > 0 && pixels >= minOf(item.size, available) * .65f }
                    }
                    shouldPrefetchHistory(oldest, rows.size, oldest >= 0, page.older, false, false) to visible
                }.distinctUntilChanged().collect { (prefetch, ids) ->
                    if (prefetch && !loading) {
                        loading = true
                        inbox.older()
                    }
                    if (!peer.request && ids.isNotEmpty()) inbox.visible(page.peer, ids)
                }
            }
        }
        CompositionLocalProvider(LocalConversationHeaderInset provides top) {
            Box(Modifier.fillMaxSize().padding(start = padding.calculateStartPadding(direction),
                end = padding.calculateEndPadding(direction), bottom = padding.calculateBottomPadding()).consumeWindowInsets(padding)) {
                ConversationTimeline(list, listing.key, { composerHeight }, { chromeHeight }, entrance) {
                    itemsIndexed(view, key = { i, _ -> rows[i].id }) { i, message ->
                        val row = rows[i]
                        val previous = view.getOrNull(i + 1)
                        val position = MessageGrouping.position(previous, message, view.getOrNull(i - 1))
                        val grouped = position == MessageGroupPosition.MIDDLE || position == MessageGroupPosition.LAST
                        ConversationMessageRow(message, previous, grouped, if (!search && row.id == boundary) unread else 0,
                            if (lightweight) Modifier else Modifier.animateItem(fadeInSpec = ChatMotion.fade(appearance),
                                placementSpec = null, fadeOutSpec = ChatMotion.fade(appearance))) {
                            val bounds = remember { arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1) }
                            val pressure = rememberMessagePressure(message.id)
                            val open: () -> Unit = {
                                anchor = bounds[0]?.takeIf { it.isAttached }?.boundsInWindow()
                                actions = row.id
                            }
                            Column {
                                Box(Modifier.onGloballyPositioned { bounds[0] = it }
                                    .graphicsLayer { alpha = if (actions == row.id) 0f else 1f }
                                    .messagePressGestures(message.id, selection, pressure,
                                        positionInWindow = { point -> bounds[0]?.takeIf { it.isAttached }?.localToWindow(point) ?: point },
                                        onControl = open, onSelect = { open(); true })) {
                                    Box(Modifier.messagePressureVisual(pressure, DefaultDesign.messageShape(position, row.outgoing))) {
                                        MessageBubble(message, row.replyId?.let(byId::get), position,
                                            onActions = open, onReply = {
                                                if (writable && row.accepted && !row.once && !search && editing == null && !once) replyId = row.id
                                            }, onReaction = { react(row, it) }, onCancelUpload = {}, onRetryUpload = {},
                                            onOpenAttachment = {}, mediaViewModel = null, mediaItem = null, onMedia = {},
                                            statusVisible = true, statusTransitions = transitions, statusSession = 0, pressHandled = true,
                                            reactionsEnabled = writable && !phoneOnly && row.accepted && !row.once && !search,
                                            visualAttachment = !row.once && row.files.singleOrNull()?.let { it.photo || it.video } == true,
                                            attachmentContent = { overlay ->
                                                if ((row.files.isNotEmpty() || row.once) && !(row.once && row.outgoing))
                                                    SignalAttachments(inbox, CoreMessageId(peer.id, row.id), row.files, row.once, row.seconds > 0, overlay)
                                            })
                                    }
                                }
                                row.failure?.let { Text(it, Modifier.padding(horizontal = 14.dp),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                            }
                        }
                    }
                }
                ConversationLatestButton(away && !search, peer.unread, { composerHeight }) {
                    scope.launch { list.animateScrollToItem(0) }
                }
                ConversationComposerDock({ composerHeight = it }, entrance) {
                    Column(Modifier.imePadding()) {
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
                            onBackdropHeight = { chromeHeight = it }, error = error, onAttach = { picking = true }, textOnly = true, allowFiles = !phoneOnly, onSubmit = {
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
                                                    if (appearance.haptics) haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                                                } else error = if (once) "View once requires one photo or video without a caption." else "Could not encrypt or queue the attachment."
                                                return@launch
                                            }
                                            val edit = editing
                                            if (edit != null) {
                                                if (engine.edit(CoreMessageRef(CoreMessageId(peer.id, edit)), text) is CoreResult.Success) {
                                                    editing = null
                                                    draft = TextFieldValue()
                                                    error = null
                                                    if (appearance.haptics) haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                                                } else error = "Cannot edit this message. Check its age and length."
                                                return@launch
                                            }
                                            when (val result = engine.sendText(peer.id, text, target)) {
                                                is CoreResult.Success -> {
                                                    if (draft.text == text) draft = TextFieldValue()
                                                    replyId = null
                                                    error = null
                                                    if (appearance.haptics) haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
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
                }
            }
        }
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
        val visibility = remember(selected) { MutableTransitionState(false) }
        visibility.targetState = visible
        val transition = updateTransition(visibility, label = "Message actions")
        val progress by transition.animateFloat({ tween(VectorMotionSpec.duration(220, appearance), easing = LinearOutSlowInEasing) },
            label = "Message lift") { if (it) 1f else 0f }
        LaunchedEffect(visibility.isIdle, visible) { if (!visible && visibility.isIdle) actions = null }
        val index = rows.indexOf(row)
        MessageLiftSurface(view[index], anchor, progress, false, false, { visible = false }, preview = { message ->
            MessageBubble(if (message.text.isEmpty()) message.copy(text = row.preview) else message,
                row.replyId?.let(byId::get), MessageGrouping.position(view.getOrNull(index + 1), message, view.getOrNull(index - 1)),
                {}, {}, {}, {}, {}, {}, null, null, {}, false, transitions, 0, preview = true, reactionsEnabled = false)
        }) {
            if (writable && row.retryable) MenuAction("Retry message", VectorIcons.Refresh) {
                inbox.retryMessage(CoreMessageId(peer.id, row.id))
                visible = false
            }
            if (writable && row.accepted && !search && editing == null) {
                if (!row.once && !phoneOnly) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    for (emoji in listOf("❤️", "👍", "😂", "😮", "😢", "👎")) {
                        TextButton(onClick = {
                            react(row, emoji)
                            if (appearance.haptics) haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                            visible = false
                        }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(0.dp)) {
                            Text(emoji, style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.background(if (row.mine == emoji) MaterialTheme.colorScheme.primaryContainer
                                    else androidx.compose.ui.graphics.Color.Transparent, DefaultDesign.avatarShape))
                        }
                    }
                }
                }
                if (!row.once && !once) MenuAction("Reply", VectorIcons.Reply) { replyId = row.id; visible = false }
                if (!phoneOnly && documents.isEmpty() && row.canEdit(System.currentTimeMillis(), peer.self) && draft.text.isEmpty()) {
                    MenuAction("Edit", MaterialSymbols.Edit) {
                        replyId = null
                        editing = row.id
                        draft = TextFieldValue(row.body, androidx.compose.ui.text.TextRange(row.body.length))
                        visible = false
                    }
                }
                MenuAction("Delete", MaterialSymbols.Delete, destructive = true) { deleting = row.id; visible = false }
            }
            if (!row.once && row.seconds == 0 && row.body.isNotEmpty()) MenuAction("Copy", VectorIcons.Copy) {
                val clip = ClipData.newPlainText("Signal", row.body)
                clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                visible = false
            }
        }
    }
}
