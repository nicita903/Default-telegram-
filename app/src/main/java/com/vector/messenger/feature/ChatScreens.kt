package com.vector.messenger.feature

import com.vector.messenger.feature.profile.nameScreenBounds
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.zIndex
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListState
import com.vector.messenger.design.DesignIcon as Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.core.*
import com.vector.messenger.signal.*
import com.vector.messenger.design.*
import com.vector.messenger.feature.media.LocalMediaViewModel
import com.vector.messenger.feature.media.MediaImages
import com.vector.messenger.feature.media.MediaPresentation
import com.vector.core.media.MediaItem
import com.vector.core.media.TelegramMedia
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.positionInRoot
import kotlin.math.floor
import com.vector.messenger.navigation.gesture.excludeModuleGestures
import com.vector.messenger.navigation.gesture.PullSearchState
import com.vector.messenger.navigation.gesture.pullToSearch
import kotlin.math.roundToInt

@Composable
fun ChatsScreen(viewModel: ChatsViewModel, onSelect: (Long) -> Unit, onSearch: () -> Unit = {},
    listState: LazyListState = rememberLazyListState(), spatialPull: PullSearchState? = null) {
    val chats by viewModel.filteredChats.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val filter by viewModel.selectedFilter.collectAsStateWithLifecycle()
    var actionChat by remember(status.session) { mutableStateOf<Chat?>(null) }
    var actionsOpen by remember(status.session) { mutableStateOf(false) }
    var actionOrigin by remember(status.session) { mutableStateOf<Rect?>(null) }
    val haptic = LocalHapticFeedback.current
    val colors = DefaultDesign.colors
    val appearance = LocalAppearance.current
    val pull = spatialPull ?: remember { PullSearchState() }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val strength = VectorMotionSpec.strength(appearance)
    val signal = signalListings()
    val source = if (signal != null) LocalProviderFilter.current else AccountFilter.All
    val slide = remember { androidx.compose.animation.core.Animatable(0f) }
    var previousSource by remember { mutableStateOf(source) }
    LaunchedEffect(source, strength) {
        if (source != previousSource) {
            val direction = if (source.ordinal > previousSource.ordinal) 1f else -1f
            previousSource = source
            slide.snapTo(direction * strength)
            slide.animateTo(0f, VectorMotionSpec.transition(appearance))
        }
    }
    val directory = remember(chats, signal, source, filter) { directoryRows(chats, signal.orEmpty(), source, filter) }
    val (pins, orderedChats) = remember(directory) {
        val (allPins, regular) = directory.partition { it.pinned }
        allPins.take(MAX_CHAT_PINS) to (allPins.drop(MAX_CHAT_PINS) + regular)
    }
    // Signal may populate before Telegram. At the top, follow the newest row,
    // not the first Signal key as Telegram inserts rows above it.
    val entry = com.vector.messenger.ChatLauncher.entry
    var seenEntry by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(entry) }
    val firstKey = when (val row = orderedChats.firstOrNull()) {
        is DirectoryRow.Telegram -> "${status.session}:${row.chat.id}"
        is DirectoryRow.Signal -> row.entry.key
        null -> null
    }
    var dragged by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(listState, entry) {
        listState.interactionSource.interactions.collect {
            if (it is androidx.compose.foundation.interaction.DragInteraction.Start) dragged = true
        }
    }
    LaunchedEffect(entry, firstKey, listState) {
        if (seenEntry != entry) {
            seenEntry = entry
            dragged = false
        }
        if (!dragged && firstKey != null && !listState.isScrollInProgress) listState.scrollToItem(0)
    }
    val telegram = source != AccountFilter.Signal
    val offset = rememberInteractiveOffset({ pull.distance * .45f * strength }, { pull.tracking })
    val showingPull by remember { derivedStateOf { pull.distance > 0 } }
    LaunchedEffect(listState, filter, status.session, status.loading, telegram) {
        if (!telegram) return@LaunchedEffect
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .collect { last -> if (status.live && !status.loading && status.error == null && last >= 0 && last >= listState.layoutInfo.totalItemsCount - 5) viewModel.moreChats() }
    }
    Column(Modifier.fillMaxSize().onGloballyPositioned { coordinates ->
        // The list owns the header inset. The outer navigation host starts at the status bar.
        spatialPull?.anchorBelowHeader(coordinates.positionInRoot().y)
    }) {
        if (spatialPull != null) {
            Spacer(Modifier.layout { measurable, constraints ->
                val gap = (60.dp.toPx() * spatialPull.inputGap()).roundToInt()
                val placeable = measurable.measure(constraints.copy(minHeight = gap, maxHeight = gap))
                layout(placeable.width, gap) { placeable.place(0, 0) }
            })
        }

        if (pins.isNotEmpty()) key(status.session, source, filter) {
            val account by viewModel.conversationAccount.collectAsStateWithLifecycle()
            val owner = account?.accountKey ?: status.session.toString()
            PinnedChats(pins, "$owner/$source/$filter", onSelect) { chat, bounds ->
                actionOrigin = bounds
                actionChat = chat
                actionsOpen = true
            }
        }
        if (telegram) status.error?.let { DefaultAction(it, viewModel::moreChats, Modifier.padding(horizontal = 20.dp)) }
        if (directory.isEmpty() && !telegram) EmptyState("No conversations", "No Signal conversations in this folder.")
        if (directory.isEmpty() && telegram) {
            EmptyState(if (status.live && status.loading) "Loading Telegram chats…" else "No conversations", if (status.live) "Your Telegram chats appear here." else "Try a different search or folder.")
            if (status.live && !status.loading) DefaultAction("Load chats", viewModel::moreChats)
        }
        Box(Modifier.weight(1f).fillMaxWidth().pullToSearch(listState, pull, appearance.pullSearch, appearance.pullDistance, appearance.haptics, onSearch)
            .semantics { customActions = listOf(CustomAccessibilityAction("Open Chat Search") { onSearch(); true }) }) {
        if (spatialPull == null && showingPull) Icon(MaterialSymbols.Search, "Release to search", Modifier.align(Alignment.TopCenter).padding(top = 8.dp).size(22.dp)
            .graphicsLayer { alpha = (pull.distance / with(density) { appearance.pullDistance.dp.toPx() }).coerceIn(0f, 1f) }, tint = colors.accent)
        LazyColumn(Modifier.fillMaxSize().graphicsLayer { translationX = 14.dp.toPx() * slide.value }.then(if (spatialPull == null) Modifier.graphicsLayer {
            translationY = if (pull.distance > 0) pull.distance * .45f * strength else offset.value
        } else Modifier).testTag("chat_list"), state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
            items(orderedChats, key = { when (it) {
                is DirectoryRow.Telegram -> "${status.session}:${it.chat.id}"
                is DirectoryRow.Signal -> it.entry.key
            } }, contentType = { if (it is DirectoryRow.Signal) "signal" else "chat" }) { row ->
                if (row is DirectoryRow.Signal) {
                    SignalChatRow(row.entry, Modifier.animateItem(placementSpec = VectorMotionSpec.transition(appearance)))
                    return@items
                }
                val chat = (row as DirectoryRow.Telegram).chat
                val origin = remember(chat.id) { arrayOfNulls<Rect>(1) }
                if (com.vector.messenger.feature.avatar.LocalAvatarViewModel.current == null) LaunchedEffect(chat.id, chat.photo?.fileId) { viewModel.avatar(chat.id) }
                ChatRow(chat, { onSelect(chat.id) }, {
                        actionOrigin = origin[0]; actionChat = chat; actionsOpen = true
                        if(appearance.haptics)haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    }, Modifier.animateItem(
                        fadeInSpec = VectorMotionSpec.menuTravel(true, 1f, appearance),
                        placementSpec = VectorMotionSpec.transition(appearance),
                        fadeOutSpec = VectorMotionSpec.menuTravel(false, 1f, appearance),
                    ).onGloballyPositioned { origin[0] = it.boundsInWindow() }
                        .graphicsLayer { alpha = if (actionChat?.id == chat.id) 0f else 1f })
            }
            if (telegram && status.live && !status.loading && (if (filter == ChatFilter.Archived) status.archiveMore else status.mainMore))
                item(key = "more_chats") { DefaultAction("Load more chats", viewModel::moreChats, Modifier.padding(16.dp)) }
        }
        }
    }
    actionChat?.let { snapshot ->
        val chat = chats.firstOrNull { it.id == snapshot.id } ?: snapshot
        ChatActionOverlay(actionsOpen,chat,viewModel,{actionsOpen=false},
        preview={ChatRow(chat,{},null,enabled=false)},origin=actionOrigin,released={actionChat=null}) }

}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatRow(chat: Chat, onClick: () -> Unit, onLongClick: (() -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val appearance = LocalAppearance.current
    val motion = LocalAvatarMotion.current
    val anchor = remember(chat.id) { AvatarAnchor() }
    ConversationRow(chat.title, chat.time, chat.unread, chat.pinned, {
            if (motion != null && VectorMotionSpec.strength(appearance) > 0f) {
                motion.flight = anchor.frame()?.let { AvatarFlight(chat.id, it) }
            }
        onClick()
    }, onLongClick, modifier, enabled, avatar = {
        MovingAvatar(if (enabled) anchor else null, chat.id, header = false) {
            TelegramAvatar(chat.title, chat.photo, if (appearance.compact) 48.dp else 54.dp, chat.userId ?: chat.id, user = chat.userId != null, allowGallery = enabled)
        }
    }, preview = { ChatPreview(chat, it) })
}

@Composable
internal fun ProviderMark() {
    val accent = DefaultDesign.colors.accent
    Canvas(Modifier.size(16.dp).semantics { contentDescription = "Signal" }) {
        drawCircle(accent, size.minDimension * .32f)
        drawCircle(accent, size.minDimension * .46f, style = androidx.compose.ui.graphics.drawscope.Stroke(
            1.dp.toPx(), pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(3f, 3f))))
    }
}

@Composable
internal fun SignalChatRow(entry: SignalListing, modifier: Modifier, onOpen: () -> Unit = { openSignal(entry) }) {
    var menu by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val enabled = LocalAppearance.current.haptics
    val time = remember(entry.time) { java.time.Instant.ofEpochMilli(entry.time).atZone(java.time.ZoneId.systemDefault())
        .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm")) }
    Box(modifier) {
        ConversationRow(entry.title, if (entry.time > 0) time else "", entry.unread, entry.pinned, onOpen, {
            if (enabled) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            menu = true
        }, Modifier, true, avatar = {
            SignalAvatarOrigin(entry) {
                CompositionLocalProvider(LocalDirectoryEdge provides (if (LocalAppearance.current.compact) 48 else 54)) { SignalAvatar(entry) }
                Box(Modifier.align(Alignment.BottomEnd).background(
                MaterialTheme.colorScheme.surface, DefaultDesign.avatarShape)) { ProviderMark() } }
        }, preview = {
            Text(entry.preview, it, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium, color = DefaultDesign.colors.secondary)
        })
        DefaultActionOverlay(menu, entry.title, { menu = false }) {
            MenuAction(if (entry.pinned) "Unpin" else "Pin", VectorIcons.Pin) {
                pinSignal(entry)
                menu = false
            }
        }
    }
}

@Composable
private fun ConversationRow(title: String, time: String, unread: Int, pinned: Boolean, onClick: () -> Unit,
    onLongClick: (() -> Unit)?, modifier: Modifier, enabled: Boolean, avatar: @Composable () -> Unit,
    preview: @Composable (Modifier) -> Unit) {
    val colors = DefaultDesign.colors
    val appearance = LocalAppearance.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val fill = animateColorAsState(if (pressed) colors.text.copy(alpha = .14f) else Color.Transparent,
        VectorMotionSpec.feedback(appearance), label = "Conversation press")
    val scale = animateFloatAsState(if (pressed) VectorMotionSpec.pressScale(VectorMotionSpec.RowPress) else 1f,
        VectorMotionSpec.press(pressed, appearance), label = "Conversation compression")
    val rowShape = composerControlShape()
    val divider = colors.line.copy(alpha = .4f)
    Row(modifier.fillMaxWidth().graphicsLayer { scaleX = scale.value; scaleY = scale.value }
        .drawBehind {
            if (fill.value.alpha > 0f) {
                val inset = 9.dp.toPx()
                translate(left = inset) {
                    drawOutline(rowShape.createOutline(Size((size.width - inset * 2).coerceAtLeast(0f), size.height),
                        layoutDirection, this), fill.value)
                }
            }
            if (enabled) drawLine(divider, Offset((if (appearance.compact) 78.dp else 84.dp).toPx(), size.height - .5f),
                Offset(size.width - 18.dp.toPx(), size.height - .5f), strokeWidth = 1f)
        }
        .combinedClickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = {
            onClick()
        }, onLongClick = onLongClick, hapticFeedbackEnabled = false)
        .heightIn(min = if (appearance.compact) 70.dp else 82.dp), verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.width(18.dp))
        avatar()
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontWeight = if (unread > 0) FontWeight.SemiBold else FontWeight.Medium,
                    color = colors.text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(time, style = MaterialTheme.typography.labelSmall, color = if (unread > 0) colors.active else colors.secondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                preview(Modifier.weight(1f))
                if (pinned) Icon(VectorIcons.Pin, "Pinned conversation", Modifier.size(13.dp), tint = colors.secondary)
                if (unread > 0) Box(Modifier.background(colors.accent, DefaultDesign.avatarShape).defaultMinSize(24.dp, 22.dp)
                    .semantics { contentDescription = "${unread} unread messages" }.padding(horizontal = 5.dp), contentAlignment = Alignment.Center) {
                    Text(if (unread > 999) "999+" else unread.toString(),
                        style = MaterialTheme.typography.labelSmall, color = colors.onAccent, maxLines = 1)
                }
            }
        }
        Spacer(Modifier.width(18.dp))
    }
}

@Composable
private fun ChatPreview(chat: Chat, modifier: Modifier) {
    val colors = DefaultDesign.colors
    val draft = chat.draft
    val prefix = if (draft != null) "Draft: " else when (chat.kind) {
        ChatKind.Contact -> ""
        ChatKind.Group -> "Group · "
        ChatKind.Channel -> "Channel · "
    }
    val text = draft ?: chat.preview
    // Replace line breaks one code unit at a time so Telegram's custom-emoji offsets stay valid.
    val singleLine = text.replace('\n', ' ').replace('\r', ' ')
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (draft == null) chat.previewThumbnail?.let {
            ChatPreviewThumbnail(it, Modifier.size(20.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(5.dp)), chat.id)
        }
        val style = MaterialTheme.typography.bodyMedium
        if (draft == null && chat.previewEmoji.isNotEmpty()) {
            val emoji = remember(prefix, chat.previewEmoji) { chat.previewEmoji.map { it.copy(offset = it.offset + prefix.length) } }
            CustomEmojiText(prefix + singleLine, emoji, color = colors.secondary, style = style, thumbnailOnly = true)
        } else {
            val label = if (draft == null) androidx.compose.ui.text.AnnotatedString(prefix + singleLine)
                else androidx.compose.ui.text.buildAnnotatedString {
                    pushStyle(androidx.compose.ui.text.SpanStyle(color = colors.accent))
                    append(prefix)
                    pop()
                    append(singleLine)
                }
            Text(label, color = colors.secondary, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun ChatPreviewThumbnail(media: TelegramMedia, modifier: Modifier, chatId: Long = 0,
    fallback: @Composable () -> Unit = {}) {
    val vm = LocalMediaViewModel.current
    if (vm == null) { fallback(); return }
    val item = remember(media, chatId) { MediaItem(chatId, 0, media, exportAllowed = false) }
    val presentation by remember(vm, item) { vm.observe(item) }
        .collectAsStateWithLifecycle(initialValue = MediaPresentation())
    LaunchedEffect(vm, media.file.id, presentation.session) { vm.preview(item) }
    val path = presentation.file?.takeIf { it.complete }?.path
    key(presentation.session, path) {
        val thumbnail by produceState<com.vector.messenger.feature.media.DecodedMediaImage?>(null) {
            value = path?.let { MediaImages.load(it, 64, presentation.session) }
        }
        val image = thumbnail?.image
        if (image != null) Image(image, null, modifier, contentScale = ContentScale.Fit)
        else fallback()
    }
}

@Composable
fun ContactsScreen(contacts: List<Chat>, unified: Boolean = false, onSelect: (Long) -> Unit) {
    val entries = if (unified) signalListings() else null
    val signal = remember(entries) { entries.orEmpty().signalContacts() }
    val haptic = LocalHapticFeedback.current
    val haptics = LocalAppearance.current.haptics
    var manage by remember(entries != null) { mutableStateOf(false) }
    LazyColumn {
        if (entries != null) item(key = "signal/controls") {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                androidx.compose.material3.TextButton(onClick = {
                    if (haptics) haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                    manage = !manage
                }) {
                    ProviderMark()
                    Spacer(Modifier.width(8.dp))
                    Text(if (manage) "Hide discovery settings" else "Signal contacts · ${signal.size} · Manage")
                }
                if (manage) SignalSearchAction("", true) { manage = false }
            }
        }
        items(signal, key = { it.key }, contentType = { "signalContact" }) { entry ->
            SignalContactRow(entry, Modifier.padding(horizontal = 20.dp)) {
                if (haptics) haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                openSignal(entry)
            }
            DefaultRule(Modifier.padding(start = 76.dp))
        }
        items(contacts, key = { it.id }, contentType = { "contact" }) { contact ->
            ContactDirectoryRow(contact.title, contact.photo, contact.userId ?: contact.id, contact.userId != null,
                status = if (contact.userId != null) "Telegram contact" else if (!contact.isContact) "Group members" else "Contact",
                modifier = Modifier.padding(horizontal = 20.dp), openAvatar = false, onClick = { onSelect(contact.id) })
            DefaultRule(Modifier.padding(start = 76.dp))
        }
    }
}

@Composable
internal fun SignalContactRow(entry: SignalListing, modifier: Modifier, onClick: () -> Unit) {
    ContactDirectoryRow(entry.title, null, 0, false, status = entry.phone.ifBlank { "Signal" },
        modifier = modifier, avatar = { SignalAvatarOrigin(entry) { SignalContactPortrait(entry) } }, trailing = { ProviderMark() }, onClick = onClick)
}

@Composable
internal fun ContactDirectoryRow(
    name: String, photo: com.vector.core.profile.ProfilePhoto?, id: Long, user: Boolean,
    status: String = if (user) "Telegram contact" else "Contact",
    modifier: Modifier = Modifier, compact: Boolean = false, enabled: Boolean = true,
    openAvatar: Boolean = true, avatar: @Composable (() -> Unit)? = null, trailing: @Composable (() -> Unit)? = null, onClick: () -> Unit,
) {
    val colors = DefaultDesign.colors
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick)
        .heightIn(min = if (compact) 54.dp else 76.dp).then(modifier)
        .padding(vertical = if (compact) 6.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        if (avatar != null) avatar() else TelegramAvatar(name, photo, if (compact) 36.dp else 44.dp, id, user, allowGallery = openAvatar && trailing == null)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(name, style = MaterialTheme.typography.titleMedium, color = colors.text,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Text(status, style = MaterialTheme.typography.bodySmall, color = colors.secondary, maxLines = 1)
        }
        trailing?.invoke()
    }
}

@Composable
fun EmptyState(title: String, description: String) {
    Column(Modifier.fillMaxWidth().padding(DefaultDesign.horizontalPadding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = DefaultDesign.colors.text)
        Text(description, style = MaterialTheme.typography.bodyMedium, color = DefaultDesign.colors.secondary)
    }
}

// Keep dialog flights separate from Telegram's numeric navigation IDs.
internal val signalAvatarOrigins = mutableMapOf<com.vector.core.identity.CoreChatId, AvatarAnchor>()

@Composable
private fun SignalAvatarOrigin(entry: SignalListing, content: @Composable BoxScope.() -> Unit) {
    val anchor = remember(entry.id) { AvatarAnchor() }
    DisposableEffect(entry.id, anchor) {
        signalAvatarOrigins[entry.id] = anchor
        onDispose { if (signalAvatarOrigins[entry.id] === anchor) signalAvatarOrigins.remove(entry.id) }
    }
    CompositionLocalProvider(LocalAvatarAnchor provides anchor) {
        Box(Modifier.onGloballyPositioned { anchor.bounds = it.nameScreenBounds() }, content = content)
    }
}

internal const val MAX_CHAT_PINS = 5

// Count the unfiltered inboxes and reserve requests while providers acknowledge them.
internal class ChatPinReservations {
    private val pending = mutableMapOf<String, Long>()
    fun allow(key: String, removing: Boolean, confirmed: Set<String>, now: Long): Boolean {
        pending.entries.removeAll { it.key in confirmed || now - it.value >= 5000L }
        if (removing) {
            pending.remove(key)
            return true
        }
        if (key in confirmed || key in pending || confirmed.size + pending.size >= MAX_CHAT_PINS) return false
        pending[key] = now
        return true
    }
}

internal class ChatPinLimit(private val context: android.content.Context, private val chats: ChatsViewModel) {
    private val reservations = ChatPinReservations()
    var signalKeys: (() -> List<String>)? = null
    private var warning: android.widget.Toast? = null

    fun allow(key: String, removing: Boolean): Boolean {
        val confirmed = chats.chats.value.filter { it.pinned }.mapTo(mutableSetOf()) { "t:${it.id}" }
        confirmed.addAll(signalKeys?.invoke().orEmpty())
        if (reservations.allow(key, removing, confirmed, android.os.SystemClock.elapsedRealtime())) return true
        warning?.cancel()
        warning = android.widget.Toast.makeText(context,
            "You can pin up to 5 chats. Unpin one to add another.", android.widget.Toast.LENGTH_SHORT)
        warning?.show()
        return false
    }
}

internal val LocalChatPinLimit = staticCompositionLocalOf<ChatPinLimit?> { null }

private val DirectoryRow.pinKey: String get() = when(this) {
    is DirectoryRow.Telegram -> "t:${chat.id}"
    is DirectoryRow.Signal -> "s:${entry.key}"
}

private data class PinSlot(val left: Int, val top: Int, val width: Int, val height: Int) {
    val center get() = Offset(left + width / 2f, top + height / 2f)
    fun contains(p: Offset, margin: Float = 0f) =
        p.x >= left + margin && p.x < left + width - margin &&
        p.y >= top + margin && p.y < top + height - margin
}

private fun pinSlots(count: Int, width: Int, height: Int, gap: Int): List<PinSlot> {
    val half = (width - gap).coerceAtLeast(0) / 2
    return List(count) { i ->
        val full = count % 2 == 1 && i == count - 1
        val x = if (i % 2 == 0) 0 else half + gap
        PinSlot(x, (i / 2) * (height + gap), if (full) width else half, height)
    }
}

private fun List<String>.movePin(from: Int, to: Int): List<String> {
    if (from !in indices || to !in indices || from == to) return this
    return toMutableList().apply { add(to, removeAt(from)) }
}

private suspend fun AwaitPointerEventScope.waitForPinRelease(down: PointerInputChange, claim: Boolean): Boolean {
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val c = event.changes.singleOrNull() ?: return false
        if (c.id != down.id || c.isConsumed || (c.position - down.position).getDistance() > viewConfiguration.touchSlop) return false
        if (claim) c.consume()
        if (!c.pressed) return true
        if (!claim && awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) return false
    }
}

private class PinDrag {
    var held by mutableStateOf<String?>(null)
    var lifted by mutableStateOf(false)
    var pointer by mutableStateOf(Offset.Zero)
    var grab by mutableStateOf(Offset.Zero)
    var working by mutableStateOf<List<String>?>(null)
    fun clear() {
        held = null
        lifted = false
        working = null
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PinnedChats(pins: List<DirectoryRow>, scope: String, onSelect: (Long) -> Unit, actions: (Chat, Rect?) -> Unit) {
    val appearance = LocalAppearance.current
    val rows = (pins.size + 1) / 2
    val config = androidx.compose.ui.platform.LocalConfiguration.current
    val height = (if (config.screenHeightDp < 500 || appearance.compact) 60.dp else 68.dp) +
        32.dp * (config.fontScale - 1f).coerceIn(0f, 1f)
    val view = androidx.compose.ui.platform.LocalView.current
    val prefs = remember(view) { view.context.getSharedPreferences("default_pin_order", 0) }
    val preference = remember(scope) { java.util.UUID.nameUUIDFromBytes(scope.toByteArray()).toString() }
    val byId = remember(pins) { pins.associateBy { it.pinKey } }
    val ids = remember(byId) { byId.keys.toList() }
    var stored by remember(preference) { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(preference) {
        val loaded = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val array = runCatching { org.json.JSONArray(prefs.getString(preference, "[]") ?: "[]") }.getOrNull()
            List(array?.length() ?: 0) { array!!.optString(it) }
        }
        if (stored == null) stored = loaded
    }
    val order = remember(ids, stored) { (stored.orEmpty().filter { it in byId } + ids).distinct() }
    val drag = remember(preference, byId.keys) { PinDrag() }
    val visible = drag.working ?: order
    val haptics by rememberUpdatedState(appearance.haptics)
    val latestOrder by rememberUpdatedState(order)
    fun tick(confirm: Boolean = false) {
        if (haptics) view.performHapticFeedback(when {
            !confirm -> HapticFeedbackConstants.CLOCK_TICK
            android.os.Build.VERSION.SDK_INT >= 30 -> HapticFeedbackConstants.CONFIRM
            else -> HapticFeedbackConstants.LONG_PRESS
        })
    }
    fun save(next: List<String>) {
        if (next == latestOrder) return
        stored = next
        prefs.edit().putString(preference, org.json.JSONArray(next).toString()).apply()
    }
    var menuRequest by remember(drag) { mutableStateOf<String?>(null) }
    val rowPx = with(androidx.compose.ui.platform.LocalDensity.current) { height.roundToPx() }
    val gapPx = with(androidx.compose.ui.platform.LocalDensity.current) { 7.dp.roundToPx() }
    var widthPx by remember { mutableIntStateOf(0) }
    val cells = remember(ids.size, widthPx, rowPx, gapPx) { pinSlots(ids.size, widthPx, rowPx, gapPx) }
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    fun logical(p: Offset) = if (rtl) Offset(widthPx - p.x, p.y) else p
    val tray = Modifier.fillMaxWidth().height(height * rows + 7.dp * (rows - 1))
        .onSizeChanged { widthPx = it.width }
        .excludeModuleGestures()
        .pointerInput(drag, widthPx, rowPx, gapPx, rtl) {
            if (widthPx == 0) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val index = cells.indexOfFirst { it.contains(logical(down.position)) }
                if (index < 0) return@awaitEachGesture
                val start = index
                val id = latestOrder.getOrNull(start) ?: return@awaitEachGesture
                val period = viewConfiguration.longPressTimeoutMillis.let { if (it <= 500L) 450L else it }
                if (withTimeoutOrNull(period) { waitForPinRelease(down, false) } != null) return@awaitEachGesture
                try {
                    drag.held = id
                    tick()
                    val up = withTimeoutOrNull(period) { waitForPinRelease(down, true) }
                    if (up != null) {
                        if (up) menuRequest = id
                        return@awaitEachGesture
                    }
                    if (ids.size == 1) {
                        if (waitForPinRelease(down, true)) menuRequest = id
                        return@awaitEachGesture
                    }
                    drag.pointer = logical(down.position)
                    val delta = logical(down.position) - cells[index].center
                    drag.grab = Offset(delta.x / cells[index].width.coerceAtLeast(1), delta.y)
                    drag.working = latestOrder
                    drag.lifted = true
                    tick(true)
                    val inset = 6.dp.toPx()
                    var lastTick = 0L
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val c = event.changes.singleOrNull() ?: break
                        if (c.id != down.id || c.isConsumed) break
                        c.consume()
                        if (!c.pressed) {
                            if (c.position.x in -inset..(size.width + inset) && c.position.y in -inset..(size.height + inset)) {
                                save(drag.working ?: latestOrder)
                            }
                            break
                        }
                        drag.pointer = logical(c.position)
                        val target = cells.indexOfFirst { it.contains(logical(c.position), inset) }
                        if (target < 0) continue
                        val next = target
                        val active = drag.working ?: continue
                        val from = active.indexOf(id)
                        if (from != next && from >= 0) {
                            drag.working = active.movePin(from, next)
                            if (c.uptimeMillis - lastTick > 85L) { tick(); lastTick = c.uptimeMillis }
                        }
                    }
                } finally { drag.clear() }
            }
        }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp)
        .semantics { isTraversalGroup = true }.testTag("pinned_chats")) {
        Box(tray) {
            if (widthPx > 0) {
                cells.forEachIndexed { index, cell ->
                    val pos = index
                    val id = visible[pos]
                    val item = byId.getValue(id)
                    key(id) {
                        val held = drag.held == id
                        val floating = held && drag.lifted
                        val strength = VectorMotionSpec.strength(appearance)
                        val width = with(androidx.compose.ui.platform.LocalDensity.current) { cell.width.toDp() }
                        val animatedWidth by androidx.compose.animation.core.animateDpAsState(width,
                            VectorMotionSpec.transition(appearance), label = "Pin width")
                        val location = remember { androidx.compose.animation.core.Animatable(
                            Offset(cell.left.toFloat(), cell.top.toFloat()), Offset.VectorConverter) }
                        val drawnWidth = with(androidx.compose.ui.platform.LocalDensity.current) { animatedWidth.toPx() }
                        val target = if (floating) {
                            val center = drag.pointer - Offset(drag.grab.x * drawnWidth, drag.grab.y)
                            Offset((center.x - drawnWidth / 2f).coerceIn(0f, (widthPx - drawnWidth).coerceAtLeast(0f)),
                                (center.y - rowPx / 2f).coerceIn(0f, ((rows - 1) * (rowPx + gapPx)).toFloat()))
                        } else Offset(cell.left.toFloat(), cell.top.toFloat())
                        LaunchedEffect(target, floating) {
                            if (floating || strength == 0f) location.snapTo(target)
                            else location.animateTo(target, androidx.compose.animation.core.tween(VectorMotionSpec.duration(205, appearance),
                                easing = androidx.compose.animation.core.LinearOutSlowInEasing))
                        }
                        val lift by animateFloatAsState(1f + strength * when {
                            floating -> .042f
                            held -> -.033f
                            drag.lifted -> -.018f
                            else -> 0f
                        }, VectorMotionSpec.press(held && !floating, appearance), label = "Pin pickup")
                        val commands = buildList<CustomAccessibilityAction> {
                            fun move(to: Int): Boolean {
                                save(order.movePin(pos, to))
                                tick()
                                return true
                            }
                            if (pos > 0) add(CustomAccessibilityAction("Move earlier") { move(pos - 1) })
                            if (pos < order.lastIndex) add(CustomAccessibilityAction("Move later") { move(pos + 1) })
                        }
                        PinnedChatCard(item, Modifier.zIndex(if (floating) 2f else 0f)
                            .offset {
                                val locationPx = if (floating) target else location.value
                                IntOffset(locationPx.x.roundToInt(), locationPx.y.roundToInt())
                            }.width(animatedWidth).height(height).graphicsLayer {
                                scaleX = lift
                                scaleY = lift
                                shadowElevation = ((lift - 1f).coerceAtLeast(0f) * 160f).dp.toPx()
                                shape = RoundedCornerShape(18.dp)
                            }.semantics { customActions = commands }, index, onSelect, actions,
                            floating, menuRequest == id) { menuRequest = null }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PinnedChatCard(item: DirectoryRow, modifier: Modifier, order: Int, onSelect: (Long) -> Unit, actions: (Chat, Rect?) -> Unit,
    pickedUp: Boolean, requestMenu: Boolean, clearMenu: () -> Unit) {
    val chat = (item as? DirectoryRow.Telegram)?.chat
    val signal = (item as? DirectoryRow.Signal)?.entry
    val title = chat?.title ?: signal!!.title
    val unread = chat?.unread ?: signal!!.unread
    val preview = chat?.draft?.let { "Draft: " + it.replace('\n', ' ') } ?: chat?.preview ?: signal!!.preview
    val anchor = remember { AvatarAnchor() }
    val motion = LocalAvatarMotion.current
    val appearance = LocalAppearance.current
    val haptic = LocalHapticFeedback.current
    val strength = VectorMotionSpec.strength(appearance)
    val enter = remember { androidx.compose.animation.core.Animatable(if (strength == 0f) 1f else 0f) }
    LaunchedEffect(strength) {
        enter.animateTo(1f, androidx.compose.animation.core.tween(VectorMotionSpec.duration(290, appearance),
            delayMillis = VectorMotionSpec.duration(24 * order, appearance)))
    }
    val origin = remember { arrayOfNulls<Rect>(1) }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale = animateFloatAsState(if (pressed && !pickedUp) 1f - .032f * strength else 1f,
        VectorMotionSpec.press(pressed, appearance), label = "Pin press")
    var menu by remember { mutableStateOf(false) }
    val colors = DefaultDesign.colors
    val tint = remember { mutableStateOf<Color?>(null) }
    val hue by animateColorAsState(tint.value ?: colors.accent, VectorMotionSpec.feedback(appearance), label = "Avatar tint")
    val small = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 375 || appearance.compact
    val edge = if (small) 38 else 46
    fun showActions() {
        if (chat != null) actions(chat, origin[0]) else menu = true
    }
    LaunchedEffect(requestMenu) {
        if (requestMenu) {
            clearMenu()
            showActions()
        }
    }
    val shape = RoundedCornerShape(18.dp)
    val wash = remember(hue) { Brush.horizontalGradient(listOf(hue.copy(alpha = .25f), hue.copy(alpha = .10f))) }
    Box(modifier.graphicsLayer {
        alpha = enter.value
        translationY = (1f - enter.value) * 14.dp.toPx() * strength
        scaleX = scale.value
        scaleY = scale.value
    }.clip(shape).background(composerControlSurface()).background(wash)
        .border(1.dp, colors.text.copy(alpha = .055f), shape)
        .onGloballyPositioned { origin[0] = it.boundsInWindow() }
        .semantics { onLongClick("Chat actions") { showActions(); true } }
        .clickable(interactionSource = interaction, indication = null,
            onClick = {
                if (appearance.haptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                if (chat != null) {
                    if (motion != null && strength > 0f) motion.flight = anchor.frame()?.let { AvatarFlight(chat.id, it) }
                    onSelect(chat.id)
                } else if (signal != null) openSignal(signal)
            })) {
        Row(Modifier.fillMaxSize().padding(horizontal = if (small) 7.dp else 9.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box {
                CompositionLocalProvider(LocalPinTint provides tint, LocalDirectoryEdge provides edge) {
                    if (chat != null) MovingAvatar(anchor, chat.id, header = false) {
                        TelegramAvatar(chat.title, chat.photo, edge.dp, chat.userId ?: chat.id,
                            user = chat.userId != null, allowGallery = false)
                    } else if (signal != null) SignalAvatarOrigin(signal) { SignalAvatar(signal) }
                }
                if (signal != null) Box(Modifier.align(Alignment.BottomEnd)
                    .background(MaterialTheme.colorScheme.surface, DefaultDesign.avatarShape)) { ProviderMark() }
                if (unread > 0) Box(Modifier.align(Alignment.TopEnd).offset(x = 3.dp, y = (-3).dp)
                    .background(colors.accent, RoundedCornerShape(50)).defaultMinSize(18.dp, 18.dp)
                    .semantics { contentDescription = "$unread unread messages" }.padding(horizontal = 3.dp),
                    contentAlignment = Alignment.Center) {
                    Text(if (unread > 99) "99+" else unread.toString(), color = colors.onAccent,
                        fontSize = 11.sp, lineHeight = 13.sp, maxLines = 1)
                }
            }
            Spacer(Modifier.width(if (small) 7.dp else 10.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, color = colors.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp,
                    lineHeight = 19.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(preview, color = colors.text.copy(alpha = .82f), fontSize = 13.sp,
                    lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    if (signal != null) DefaultActionOverlay(menu, title, { menu = false }) {
        MenuAction("Unpin", VectorIcons.Pin) { pinSignal(signal); menu = false }
    }
}
