package com.vector.messenger.feature

import com.vector.messenger.feature.profile.nameScreenBounds
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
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
    listState: LazyListState = rememberLazyListState(), spatialPull: PullSearchState? = null, onNewChat: (() -> Unit)? = null) {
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
    var source by remember(signal != null) { mutableStateOf(AccountFilter.All) }
    val orderedChats = remember(chats, signal, source, filter) { directoryRows(chats, signal.orEmpty(), source, filter) }
    val telegram = source != AccountFilter.Signal
    val pinnedCount = orderedChats.indexOfFirst { !it.pinned }.let { if (it == -1) orderedChats.size else it }
    val pinnedExtent = animateFloatAsState(pinnedCount.toFloat(),
        VectorMotionSpec.menuTravel(pinnedCount > 0, 1f, appearance), label = "Pinned surface")
    val pinnedColor = composerControlSurface()
    val pinnedShape = composerControlShape()
    val rowHeight = if (appearance.compact) 62.dp else 70.dp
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

        if (signal != null) Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            AccountFilter.entries.forEach { option ->
                androidx.compose.material3.TextButton(onClick = {
                    source = option
                    if (appearance.haptics) haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                }) { Text(option.name, color = if (option == source) colors.accent else colors.secondary,
                    fontWeight = if (option == source) FontWeight.Bold else FontWeight.Normal) }
            }
            if (onNewChat != null) {
                Spacer(Modifier.weight(1f))
                DefaultIconControl(MaterialSymbols.Add, "New chat", {
                    if (appearance.haptics) haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                    onNewChat()
                })
            }
        }
        Text("${orderedChats.size} conversations", style = MaterialTheme.typography.labelSmall, color = colors.secondary,
            modifier = Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 2.dp, bottom = 5.dp))

        if (telegram) status.error?.let { DefaultAction(it, viewModel::moreChats, Modifier.padding(horizontal = 20.dp)) }
        if (orderedChats.isEmpty() && !telegram) EmptyState("No conversations", "No Signal conversations in this folder.")
        if (orderedChats.isEmpty() && telegram) {
            EmptyState(if (status.live && status.loading) "Loading Telegram chats…" else "No conversations", if (status.live) "Your Telegram chats appear here." else "Try a different search or folder.")
            if (status.live && !status.loading) DefaultAction("Load chats", viewModel::moreChats)
        }
        Box(Modifier.weight(1f).fillMaxWidth().pullToSearch(listState, pull, appearance.pullSearch, appearance.pullDistance, appearance.haptics, onSearch)
            .semantics { customActions = listOf(CustomAccessibilityAction("Open Chat Search") { onSearch(); true }) }) {
        if (spatialPull == null && showingPull) Icon(MaterialSymbols.Search, "Release to search", Modifier.align(Alignment.TopCenter).padding(top = 8.dp).size(22.dp)
            .graphicsLayer { alpha = (pull.distance / with(density) { appearance.pullDistance.dp.toPx() }).coerceIn(0f, 1f) }, tint = colors.accent)
        LazyColumn(Modifier.fillMaxSize().then(if (spatialPull == null) Modifier.graphicsLayer {
            translationY = if (pull.distance > 0) pull.distance * .45f * strength else offset.value
        } else Modifier).drawBehind {
            val extent = pinnedExtent.value
            val visible = listState.layoutInfo.visibleItemsInfo
            val first = visible.firstOrNull() ?: return@drawBehind
            if (extent <= first.index) return@drawBehind
            val boundary = floor(extent).toInt()
            val edge = visible.firstOrNull { it.index == boundary }
            val last = visible.last()
            val bottom = if (edge != null) edge.offset + (extent - boundary) * edge.size
                else last.offset + last.size + (extent - last.index - 1f).coerceAtLeast(0f) * rowHeight.toPx()
            val top = if (first.index == 0) first.offset.toFloat() else -rowHeight.toPx()
            val inset = 9.dp.toPx()
            val surfaceSize = Size((size.width - 2 * inset).coerceAtLeast(0f),
                (bottom.coerceAtMost(size.height + rowHeight.toPx()) - top).coerceAtLeast(0f))
            if (surfaceSize.width > 0f && surfaceSize.height > 0f) clipRect {
                translate(left = inset, top = top) {
                    val controlSize = Size(surfaceSize.width, minOf(surfaceSize.height, 40.dp.toPx()))
                    val corners = pinnedShape.createOutline(controlSize, layoutDirection, this)
                    if (corners is Outline.Rounded) {
                        drawRoundRect(pinnedColor, size = surfaceSize, cornerRadius = corners.roundRect.topLeftCornerRadius)
                    } else drawOutline(pinnedShape.createOutline(surfaceSize, layoutDirection, this), pinnedColor)
                }
            }
        }.testTag("chat_list"), state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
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
            TelegramAvatar(chat.title, chat.photo, 42.dp, chat.userId ?: chat.id, user = chat.userId != null, allowGallery = enabled)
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
            SignalAvatarOrigin(entry) { SignalAvatar(entry); Box(Modifier.align(Alignment.BottomEnd).background(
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
            if (enabled) drawLine(divider, Offset(72.dp.toPx(), size.height - .5f),
                Offset(size.width - 18.dp.toPx(), size.height - .5f), strokeWidth = 1f)
        }
        .combinedClickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = {
            onClick()
        }, onLongClick = onLongClick, hapticFeedbackEnabled = false)
        .heightIn(min = if (appearance.compact) 62.dp else 70.dp), verticalAlignment = Alignment.CenterVertically) {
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
