@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.vector.messenger.feature.profile

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.core.ConversationSubtitle
import com.vector.core.media.*
import com.vector.messenger.R
import com.vector.messenger.design.*
import com.vector.messenger.feature.LocalAppearance
import com.vector.messenger.feature.ChatMenuEntry
import com.vector.messenger.feature.ChatActionOverlay
import com.vector.messenger.feature.ChatsViewModel
import com.vector.messenger.feature.MenuAction
import com.vector.messenger.feature.GroupedOptions
import com.vector.messenger.feature.OptionHeading
import com.vector.core.Chat
import com.vector.messenger.feature.audio.VoiceAttachment
import com.vector.messenger.feature.media.*
import com.vector.messenger.feature.video.*
import com.vector.messenger.navigation.gesture.excludeModuleGestures
import com.vector.messenger.telegram.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
fun ContactProfileScreen(chat: Long, onClose: () -> Unit, onSearch: () -> Unit,
    onDiscussion: ((Long) -> Unit)? = null,
    onMessage: () -> Unit = onClose, directory: Boolean = false, conversation: Chat? = null,
    chatModel: ChatsViewModel? = null, nameOrigin: androidx.compose.ui.geometry.Rect? = null) {
    val vm = LocalContactProfileViewModel.current ?: return
    val media = LocalMediaViewModel.current ?: return
    val state by vm.state.collectAsStateWithLifecycle()
    val presence = vm.presence.collectAsStateWithLifecycle()
    val initial = remember(media) { media.state.value.let { it.session to it.authenticated } }
    val session by remember(media) { media.state.map { it.session to it.authenticated }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(initial)
    DisposableEffect(chat, vm, directory) { vm.open(chat, directory); onDispose { vm.close() } }
    LaunchedEffect(session) { if (!session.second || session.first != initial.first) onClose() }
    val colors = DefaultDesign.colors
    val canvas = colors.canvas.compositeOver(colors.base.copy(alpha = 1f))
    val settings = LocalAppearance.current
    var closing by remember(chat) { mutableStateOf(false) }
    val storySource = LocalProfileModuleViewModel.current?.stories
    val posts = if (directory && storySource != null && state.chat == chat && state.details?.user != null)
        rememberDirectoryPosts(chat, vm, storySource) else null
    val protectedPosts = posts?.entries?.any { it.post?.protected == true } == true
    val shared = nameOrigin != null && VectorMotionSpec.strength(settings) > 0f
    val dismiss: () -> Unit = { if (shared) closing = true else onClose() }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false,
        decorFitsSystemWindows = false, securePolicy = com.vector.messenger.feature.capturePolicy(protectedPosts || state.chat != chat || state.details?.protectedContent != false))) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        DisposableEffect(window, canvas, settings.reducedMotion, settings.intensity, nameOrigin) {
            window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(if (shared) android.graphics.Color.TRANSPARENT else canvas.toArgb()))
            window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window?.setWindowAnimations(if (nameOrigin != null || VectorMotionSpec.strength(settings) == 0f) 0 else R.style.DefaultFloatingWindowAnimation)
            onDispose { }
        }
        ContactNameTransition(nameOrigin, closing, onClose) {
            ContactProfileContent(chat, state, presence, media, canvas, dismiss, onSearch, vm::mute, vm::refresh, vm::load,
                onMembership = vm::channelMembership, onDiscussion = onDiscussion,
                onMessage = onMessage, directory = directory, conversation = conversation, chatModel = chatModel, posts = posts)
        }
    }
}

@Composable
internal fun ContactProfileContent(chat: Long, state: ContactProfileState, presence: State<ConversationSubtitle>,
    media: MediaViewModel, canvas: Color, onClose: () -> Unit, onSearch: () -> Unit, onMute: () -> Unit,
    onRefresh: () -> Unit, onLoad: (SharedCategory, Boolean) -> Unit, pagerState: PagerState? = null,
    listStates: List<LazyListState>? = null, onMembership: ((Boolean) -> Unit)? = null, onDiscussion: ((Long) -> Unit)? = null,
    onMessage: () -> Unit = onClose, directory: Boolean = false, conversation: Chat? = null,
    chatModel: ChatsViewModel? = null, posts: DirectoryPosts? = null) {
    val pager = pagerState ?: rememberPagerState { SharedCategory.entries.size }
    val scrolls = listStates ?: remember { List(SharedCategory.entries.size) { LazyListState() } }
    val scope = rememberCoroutineScope()
    val settings = LocalAppearance.current
    val context = LocalContext.current
    val load by rememberUpdatedState(onLoad)
    val detail = state.details?.takeIf { it.chat == chat }
    var menu by remember { mutableStateOf(false) }
    var callsOpen by remember { mutableStateOf(false) }
    var leaveChannel by remember { mutableStateOf(false) }
    var selected by rememberSaveable(chat) { mutableStateOf<Long?>(null) }
    var viewerCategory by rememberSaveable(chat) { mutableStateOf(SharedCategory.Media.name) }
    TickOnChange(pager.settledPage, pager)
    LaunchedEffect(pager.settledPage, state.chat, directory) {
        if (!directory && state.chat == chat) {
            val category = SharedCategory.entries[pager.settledPage]
            if (category != SharedCategory.All && state.pages[category]?.loaded != true) load(category, false)
        }
    }
    fun category(value: SharedCategory) {
        scope.launch {
            if (pager.settledPage == value.ordinal && !pager.isScrollInProgress) {
                if (VectorMotionSpec.strength(settings) == 0f) scrolls[value.ordinal].scrollToItem(0)
                else scrolls[value.ordinal].animateScrollToItem(0)
            } else if (VectorMotionSpec.strength(settings) == 0f) pager.scrollToPage(value.ordinal)
            else pager.animateScrollToPage(value.ordinal, animationSpec = VectorMotionSpec.transition(settings))
        }
    }

    // Only nested media/dialogs register a backdrop here. The profile does not capture the chat.
    FloatingBackdropHost {
        val user = if (detail != null) detail.user else conversation?.userId
        val portrait = Portrait(detail?.name ?: conversation?.title.orEmpty(), AvatarOwner(user ?: chat, user != null),
            if (detail != null) detail.photo else conversation?.photo)
        ProfilePortraitLayout(portrait,
            Modifier.then(LocalProfileEntrance.current?.backdrop(canvas) ?: Modifier.background(canvas)).safeDrawingPadding().excludeModuleGestures().testTag("contact_profile"),
            back = onClose, onPullDismiss = onClose, menu = { menu = true },
            fromConversation = true,
            compactSubtitle = {
                if (detail?.user != null) ContactPresence(presence,
                    if (portrait.photo != null) Color.White else DefaultDesign.colors.secondary)
            },
            hasPages = !directory || posts?.entries?.isNotEmpty() == true,
            header = { height, rounding ->
                Column {
                    ContactProfileHeader(portrait, height, rounding, detail, presence, state.loading, state.busy, state.error,
                        onMessage, onMute, onRefresh, onMembership?.let { action -> { action(true) } }, directory,
                        onSearch = onSearch,
                        onShare = detail?.username?.takeIf { it.isNotBlank() }?.let { username ->
                            { shareUrl(context, "https://t.me/$username") }
                        })
                    if (directory && posts != null && posts.entries.isEmpty()) DirectoryPostStatus(posts)
                }
            },
            categories = { if (!directory) ContactCategories(pager, canvas, ::category) },
            pages = {
                if (directory && posts != null && posts.entries.isNotEmpty()) DirectoryPostGrid(posts)
                else if (!directory) ContactSharedContent(pager, scrolls, state.pages, detail?.protectedContent ?: true, media,
                    ::category, { entry, category -> viewerCategory = category.name; selected = entry.message.id }, load)
            })
        val clipboard = LocalClipboardManager.current
        val quick = buildList {
            if (directory) add(ChatMenuEntry("Message", VectorIcons.Chat, onMessage))
            add(ChatMenuEntry("Search", MaterialSymbols.Search, onSearch))
            detail?.username?.takeIf { it.isNotBlank() }?.let { username ->
                add(ChatMenuEntry("Share", VectorIcons.Share) { shareUrl(context, "https://t.me/$username") })
            }
        }
        val extras = buildList {
            detail?.username?.let { name ->
                add(ChatMenuEntry("Copy username", VectorIcons.Copy) { clipboard.setText(AnnotatedString("@$name")) })
                add(ChatMenuEntry("Copy profile link", MaterialSymbols.Link) { clipboard.setText(AnnotatedString("https://t.me/$name")) })
            }
            if (detail?.user != null) add(ChatMenuEntry("Call history", VectorIcons.Clock) { callsOpen = true })
            detail?.channel?.discussionChatId?.let { id ->
                if (onDiscussion != null) add(ChatMenuEntry("Discussion group", VectorIcons.Chat) { onDiscussion(id) })
            }
            add(ChatMenuEntry("Refresh profile", VectorIcons.Refresh, onRefresh))
        }
        if (conversation != null && chatModel != null) {
            ChatActionOverlay(menu, conversation, chatModel, { menu = false }, extras, quickActions = quick, fromProfile = true)
        } else {
            val shortcuts = (quick + extras.filter { it.label == "Copy profile link" || it.label == "Call history" }).take(4)
            GroupedOptions(menu, "Profile actions", { menu = false },
                shortcuts.map { entry -> entry.copy(click = { menu = false; entry.click() }) }) { _, _ ->
                OptionHeading("Profile")
                extras.filterNot { it in shortcuts }.forEach { entry ->
                    MenuAction(entry.label, entry.icon) { menu = false; entry.click() }
                }
                if (detail?.channel?.canLeave == true && onMembership != null)
                    MenuAction("Leave channel", MaterialSymbols.ArrowBack, destructive = true) { menu = false; leaveChannel = true }
            }
        }
        if (leaveChannel && onMembership != null) DefaultDialog("Leave channel?", { leaveChannel = false }) {
            DefaultAction("Leave channel", { leaveChannel = false; onMembership(false) }, compact = true, destructive = true)
            DefaultAction("Cancel", { leaveChannel = false }, compact = true)
        }
        if (callsOpen) com.vector.messenger.calling.CallHistoryDialog(chat) { callsOpen = false }
        selected?.let { id ->
            val source = state.pages[SharedCategory.valueOf(viewerCategory)] ?: ContactCategoryState()
            val entries = source.entries.mapNotNull { it.media(detail?.protectedContent ?: true) }
            val item = entries.firstOrNull { it.messageId == id }
            if (item != null) {
                if (item.media.kind == MediaKind.Document) {
                    if (DocumentFormat.of(item.media.name, item.media.mime) == DocumentFormat.Apk)
                        DocumentInstallDialog(item, media, { selected = null })
                    else LaunchedEffect(item) {
                        selected = null
                        media.external(context, item, share = false)
                    }
                } else if (SharedCategory.valueOf(viewerCategory) == SharedCategory.Circles) FloatingVideoNoteViewer(
                    source.entries.sortedWith(compareBy<SharedEntry> { it.message.date }.thenBy { it.message.id }).mapNotNull { it.media(detail?.protectedContent ?: true) }, id, media, source.more, source.loading, source.error,
                    { load(SharedCategory.Circles, false) }, { selected = null })
                else MediaViewer(entries.filter { it.media.kind != MediaKind.Document }, id, media) { selected = null }
            } else LaunchedEffect(id) { selected = null }
        }
    }
}

@Composable
private fun ContactSharedContent(pager: PagerState, lists: List<LazyListState>, pages: Map<SharedCategory, ContactCategoryState>,
    protected: Boolean, media: MediaViewModel, category: (SharedCategory) -> Unit,
    openEntry: (SharedEntry, SharedCategory) -> Unit, load: (SharedCategory, Boolean) -> Unit) {
    HorizontalPager(state = pager, key = { SharedCategory.entries[it].name },
        modifier = Modifier.fillMaxSize().testTag("contact_profile_pager")) { pageIndex ->
        val active = SharedCategory.entries[pageIndex]
        val page = pages[active] ?: ContactCategoryState()
        val list = lists[pageIndex]
        LaunchedEffect(list, active, page.entries.size, page.more, page.loading, page.error, pager.settledPage) {
            if (active != SharedCategory.All && pager.settledPage == pageIndex) {
                snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }.collect { last ->
                    if (last >= list.layoutInfo.totalItemsCount - 4 && page.loaded && page.more && !page.loading && page.error == null)
                        load(active, false)
                }
            }
        }
        val grid = active == SharedCategory.Media || active == SharedCategory.Circles
        var columns by rememberSaveable { mutableIntStateOf(if (active == SharedCategory.Circles) 4 else 3) }
        var reflow by remember(list) { mutableStateOf<GridReflow?>(null) }
        val duration = VectorMotionSpec.duration(280, LocalAppearance.current)
        val density = LocalDensity.current
        val rtl = LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
        LaunchedEffect(reflow, duration) {
            val current = reflow ?: return@LaunchedEffect
            if (duration > 0) current.settle(duration)
            if (current === reflow) reflow = null
        }
        val gridTick = rememberLightTick()
        val zoom = if (grid && page.entries.isNotEmpty()) {
            Modifier.photoGridZoom(columns, minimum = 2, animateCells = true) { next, focus, scale ->
                val transition = with(density) {
                    GridReflow(list, columns, next, focus, scale, sharedInset.roundToPx().toFloat(),
                        sharedGap.roundToPx().toFloat(), rtl)
                }
                val anchor = transition.anchor(page.entries.size)
                reflow = transition.takeIf { duration > 0 }
                gridTick()
                columns = next
                list.requestScrollToItem(anchor.row, anchor.scrollOffset)
            }
        } else Modifier
        val inset = if (grid) sharedInset else 13.dp
        LazyColumn(state = list, contentPadding = PaddingValues(start = inset, end = inset, top = 6.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(if (grid) sharedGap else 7.dp),
            modifier = Modifier.fillMaxSize().then(zoom).testTag("contact_profile_page_${active.name}")) {
            if (active == SharedCategory.All) {
                SharedCategory.entries.filter { it != SharedCategory.All }.forEach { section ->
                    val preview = pages[section] ?: ContactCategoryState()
                    if (preview.entries.isNotEmpty()) {
                        item(key = "title:${section.name}", contentType = "section") {
                            SharedSection(section, preview.entries.size, preview.more) { category(section) }
                        }
                        val columnsInSection = if (section == SharedCategory.Circles) 4 else 3
                        val limit = when (section) {
                            SharedCategory.Circles -> 4
                            SharedCategory.Media, SharedCategory.GIFs -> 6
                            else -> 2
                        }
                        sharedEntries(preview.entries.take(limit), section, columnsInSection, protected, media) { openEntry(it, section) }
                        item(key = "space:${section.name}", contentType = "space") { Spacer(Modifier.height(5.dp)) }
                    }
                    if (preview.error != null) item(key = "error:${section.name}", contentType = "error") {
                        Text("${section.label}: ${preview.error}", style = MaterialTheme.typography.labelSmall, color = DefaultDesign.colors.secondary)
                        DefaultAction("Retry", { load(section, true) }, compact = true)
                    }
                }
                if (pages.values.any { it.loading }) item(key = "overview_loading") { Text("Loading shared content…", color = DefaultDesign.colors.secondary) }
                else if (pages.isNotEmpty() && pages.values.all { it.loaded && it.entries.isEmpty() }) item(key = "empty") {
                    Text("No shared content", color = DefaultDesign.colors.secondary)
                }
            } else {
                sharedEntries(page.entries, active, columns, protected, media, reflow) { openEntry(it, active) }
                item(key = "pagination", contentType = "pagination") {
                    if (page.loading) Text("Loading…", color = DefaultDesign.colors.secondary)
                    else if (page.error != null) { Text(page.error, color = DefaultDesign.colors.secondary); DefaultAction("Retry", { load(active, false) }, compact = true) }
                    else if (!page.loaded || page.more) DefaultAction("Load more", { load(active, false) }, compact = true)
                    else if (page.entries.isEmpty()) Text("No shared ${active.label.lowercase()}", color = DefaultDesign.colors.secondary)
                }
            }
        }
    }
}

private fun sectionTitle(category: SharedCategory) = when (category) {
    SharedCategory.Media -> "Photos and videos"
    SharedCategory.Circles -> "Video circles"
    SharedCategory.Voice -> "Voice messages"
    else -> category.label
}

@Composable
private fun SharedSection(category: SharedCategory, count: Int, more: Boolean, open: () -> Unit) {
    val colors = DefaultDesign.colors
    val icon = when (category) {
        SharedCategory.Media -> MaterialSymbols.PhotoLibrary
        SharedCategory.Circles -> VectorIcons.VideoCamera
        SharedCategory.Music -> VectorIcons.Music
        SharedCategory.Voice -> VectorIcons.Microphone
        SharedCategory.Files -> VectorIcons.Attach
        SharedCategory.Links -> MaterialSymbols.Link
        SharedCategory.GIFs -> VectorIcons.Play
        else -> MaterialSymbols.Info
    }
    val rtl = LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    val title = sectionTitle(category)
    Column(Modifier.fillMaxWidth()) {
        Spacer(Modifier.fillMaxWidth().height(1.dp).background(colors.line.copy(alpha = .55f)))
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = "Open $title", onClick = open)
            .heightIn(min = 58.dp).padding(horizontal = 3.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(34.dp).background(colors.accent.copy(alpha = .13f), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center) {
                DesignIcon(icon, null, Modifier.size(19.dp), tint = colors.accent)
            }
            Text(title, Modifier.weight(1f), color = colors.text, style = MaterialTheme.typography.titleSmall,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(if (more) "$count+" else count.toString(),
                color = colors.secondary, style = MaterialTheme.typography.labelMedium)
            Canvas(Modifier.size(18.dp)) {
                val dx = size.width * (if (rtl) -.13f else .13f)
                val tip = androidx.compose.ui.geometry.Offset(center.x + dx, center.y)
                for (direction in listOf(-1f, 1f)) {
                    drawLine(colors.secondary, tip, androidx.compose.ui.geometry.Offset(center.x - dx,
                        center.y + direction * size.height * .26f), 1.8.dp.toPx(), androidx.compose.ui.graphics.StrokeCap.Round)
                }
            }
        }
    }
}


private fun LazyListScope.sharedEntries(entries: List<SharedEntry>, category: SharedCategory, columns: Int,
    protectedContent: Boolean, media: MediaViewModel, reflow: GridReflow? = null, open: (SharedEntry) -> Unit) {
    if (category in listOf(SharedCategory.Media, SharedCategory.Circles, SharedCategory.GIFs)) {
        itemsIndexed(entries.chunked(columns), key = { _, row -> "row:${category.name}:${row.first().message.id}" },
            contentType = { _, _ -> "shared_grid" }) { index, row ->
            Row(Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(sharedGap)) {
                row.forEachIndexed { column, entry -> key(entry.message.id) {
                    Box(Modifier.weight(1f).then(reflow?.cell(index * columns + column) ?: Modifier)) {
                        SharedThumbnail(entry, protectedContent, media, category == SharedCategory.Circles) { open(entry) }
                    }
                } }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    } else items(entries, key = { "${category.name}:${it.message.id}" }, contentType = { category.name }) { entry ->
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(DefaultDesign.colors.panel)
            .padding(if (category == SharedCategory.Links) 0.dp else 12.dp)) {
            when (category) {
                SharedCategory.Links -> SharedLinks(entry, protectedContent, media)
                SharedCategory.Music, SharedCategory.Voice -> entry.media(protectedContent)?.let { item ->
                    Column {
                        if (category == SharedCategory.Music) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (item.media.thumbnail != null) Box(Modifier.size(36.dp)) {
                                    SharedThumbnail(entry, protectedContent, media, false) { open(entry) }
                                } else DesignIcon(VectorIcons.Music, null, Modifier.size(20.dp), tint = DefaultDesign.colors.accent)
                                Text(item.media.name, color = DefaultDesign.colors.text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            item.media.artist.takeIf(String::isNotBlank)?.let { Text(it, color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelSmall) }
                        }
                        if (category == SharedCategory.Voice) entry.message.senderName?.let {
                            Text(it, color = DefaultDesign.colors.text, style = MaterialTheme.typography.labelSmall)
                        }
                        VoiceAttachment(item, media)
                        if (category == SharedCategory.Voice) Text(messageDate(entry.message.date), color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelSmall)
                    }
                }
                SharedCategory.Files -> entry.media(protectedContent)?.let { SharedFile(it, media) { open(entry) } }
                else -> Unit
            }
        }
    }
}

@Composable
private fun SharedThumbnail(entry: SharedEntry, protectedContent: Boolean, media: MediaViewModel, circle: Boolean, interactive: Boolean = true, onOpen: () -> Unit) {
    val item = entry.media(protectedContent) ?: return
    val presentation by remember(item.media.file.id, item.media.thumbnail?.id) { media.observe(item) }.collectAsStateWithLifecycle(initialValue = MediaPresentation())
    val thumbnail = presentation.thumbnail?.path
    val full = presentation.file?.takeIf { it.complete }?.path
    val context = LocalContext.current
    val image by produceState<DecodedMediaImage?>(null, thumbnail, full, presentation.session) {
        value = thumbnail?.let { MediaImages.load(it, 360, presentation.session) }
            ?: full?.let { if (item.media.kind == MediaKind.Photo) MediaImages.load(it, 360, presentation.session)
                else if (item.media.kind in listOf(MediaKind.Video, MediaKind.VideoNote)) MediaImages.loadVideoUri(context, Uri.fromFile(java.io.File(it)).toString(), presentation.session, 360) else null }
    }
    LaunchedEffect(item.media.file.id, item.media.thumbnail?.id, presentation.session) {
        item.media.thumbnail?.let { media.preview(item.copy(media = item.media.copy(file = it, thumbnail = null))) }
        if (item.media.file.complete) media.preview(item)
    }
    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(if (circle) CircleShape else RoundedCornerShape(10.dp))
        .then(if (interactive) Modifier.clickable(onClickLabel = "Open ${item.media.kind.name.lowercase()}", onClick = onOpen) else Modifier), contentAlignment = Alignment.Center) {
        if (image != null) Image(image!!.bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else DesignIcon(if (circle) VectorIcons.Clock else VectorIcons.Download, "Thumbnail unavailable", tint = DefaultDesign.colors.secondary)
        if (item.media.kind in listOf(MediaKind.Video, MediaKind.VideoNote)) {
            BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (maxWidth < 86.dp) {
                    DesignIcon(VectorIcons.Play, null, Modifier.size(22.dp), tint = Color.White)
                } else {
                    VideoNotePlayGlyph()
                    VideoNoteDuration(item.media.duration, Modifier.align(if (circle) Alignment.BottomCenter else Alignment.BottomStart).padding(5.dp))
                }
            }
        } else if (item.media.kind == MediaKind.Animation) Text("GIF", Modifier.align(Alignment.BottomStart).padding(5.dp).background(Color.Black.copy(alpha = .58f), RoundedCornerShape(6.dp)).padding(horizontal = 5.dp, vertical = 2.dp), color = Color.White, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun SharedFile(item: MediaItem, media: MediaViewModel, onOpen: () -> Unit) {
    DocumentMessage(item, media, com.vector.core.Delivery.Received, interactive = true, visible = true,
        onTransferAction = { transfer ->
            when (transfer.phase) {
                DownloadPhase.Complete -> if (item.exportAllowed) onOpen()
                DownloadPhase.Queued, DownloadPhase.Downloading -> media.pause(item.media.file.id)
                else -> if (transfer.canDownload) media.download(item)
            }
        }, onCancelUpload = {}, canRetryUpload = false, retryAt = 0, onRetryUpload = {})
}

private fun shareUrl(context: android.content.Context, url: String) {
    runCatching { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND)
        .setType("text/plain").putExtra(Intent.EXTRA_TEXT, url), "Share link")) }
}

@Composable
private fun SharedLinks(entry: SharedEntry, protectedContent: Boolean, media: MediaViewModel) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val haptic = LocalHapticFeedback.current
    val feedback = LocalAppearance.current.haptics
    val export = !protectedContent && entry.message.canSave && !entry.message.localCopy
    entry.links.forEach { link -> key(link.url) {
        var menu by remember { mutableStateOf(false) }
        val uri = remember(link.url) { Uri.parse(link.url) }
        fun open() {
            menu = false
            if (uri.scheme?.lowercase() in listOf("https", "http") && !uri.host.isNullOrBlank())
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                    .onFailure { android.widget.Toast.makeText(context, "No browser available", android.widget.Toast.LENGTH_SHORT).show() }
        }
        Row(Modifier.fillMaxWidth().combinedClickable(onClickLabel = "Open link", onClick = ::open,
            onLongClickLabel = "Link options", onLongClick = {
                if (feedback) haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                menu = true
            }, hapticFeedbackEnabled = false).padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            val image = link.image
            if (image != null) Box(Modifier.size(54.dp)) {
                SharedThumbnail(SharedEntry(entry.message.copy(media = image)), protectedContent, media, false, false) {}
            } else DesignIcon(MaterialSymbols.Link, null, Modifier.size(26.dp), tint = DefaultDesign.colors.accent)
            Column(Modifier.weight(1f)) {
                Text(uri.host.orEmpty(), color = DefaultDesign.colors.accent, style = MaterialTheme.typography.labelMedium)
                link.title?.let { Text(it, color = DefaultDesign.colors.text, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                Text(link.url, color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        DefaultActionOverlay(menu, uri.host.orEmpty(), { menu = false }) {
            MenuAction("Open in browser", MaterialSymbols.Link, action = ::open)
            if (export) {
                MenuAction("Copy link", VectorIcons.Copy) { clipboard.setText(AnnotatedString(link.url)); menu = false }
                MenuAction("Share link", VectorIcons.Share) { menu = false; shareUrl(context, link.url) }
            }
        }
    } }
}
private fun messageDate(seconds: Long): String = if (seconds <= 0) "" else DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
    .withZone(ZoneId.systemDefault()).format(Instant.ofEpochSecond(seconds))
