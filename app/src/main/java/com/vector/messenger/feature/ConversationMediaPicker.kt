package com.vector.messenger.feature

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.vector.core.media.*
import com.vector.messenger.design.*
import com.vector.messenger.feature.media.*
import com.vector.messenger.telegram.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.drop

internal val LocalExpressions = staticCompositionLocalOf<TdlibExpressionClient?> { null }

@Composable
internal fun ConversationMediaLibrary(visible: Boolean, chatId: Long, tab: Int, onTab: (Int) -> Unit, onDismiss: () -> Unit,
    onInsert: (String, Long) -> Unit, onSend: (ExpressionMessage) -> Unit, canSend: Boolean, onEmoji: (() -> Unit)? = null, originBounds: Rect? = null) {
    val savedContent = rememberSaveableStateHolder()
    val pager = rememberPagerState(initialPage = tab, pageCount = { 3 })
    val client = LocalExpressions.current
    LaunchedEffect(visible, client) { if (visible) client?.refreshStickers() }
    LaunchedEffect(visible, tab) { if (visible && pager.currentPage != tab) pager.scrollToPage(tab) }
    val shown by rememberUpdatedState(visible)
    val chooseTab by rememberUpdatedState(onTab)
    val compactEmoji by rememberUpdatedState(onEmoji)
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.drop(1).collect { page ->
            if (shown) { if (page == 0 && compactEmoji != null) compactEmoji?.invoke() else chooseTab(page) }
        }
    }
    DefaultFloatingWorkspace(visible, "Telegram media library", onDismiss, originBounds = originBounds) {
        savedContent.SaveableStateProvider("media-library") {
            ConversationMediaPicker(chatId, pager, onDismiss,
                onInsert = { emoji, id -> if (visible) onInsert(emoji, id) },
                onSend = { if (visible) { onSend(it); onDismiss() } }, canSend = canSend && visible, onEmoji = onEmoji)
        }
    }
}

/** The existing message action window also previews received stickers and animations. */
@Composable
internal fun ConversationExpressionActions(chatId: Long, messageId: Long, media: TelegramMedia, canSend: Boolean, onSend: (ExpressionMessage) -> Unit) {
    val client = LocalExpressions.current ?: return
    val vm = LocalMediaViewModel.current
    val scope = rememberCoroutineScope()
    var saved by remember(media.file.id) { mutableStateOf<Boolean?>(null) }
    var working by remember(media.file.id) { mutableStateOf(false) }
    var error by remember(media.file.id) { mutableStateOf<String?>(null) }
    var packOpen by remember(media.file.id) { mutableStateOf(false) }
    var pack by remember(media.file.id) { mutableStateOf<StickerPack?>(null) }
    val gif = media.kind == MediaKind.Animation
    LaunchedEffect(client, media.file.id) {
        try {
            saved = if (gif) client.gifs(chatId, "").results.any { it.media.file.id == media.file.id }
                else client.stickers("Favorites", false, chatId).any { it.file.id == media.file.id }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.message }
    }
    if (vm != null) ExpressionMedia(MediaItem(chatId, messageId, media, false), vm, Modifier.fillMaxWidth().height(150.dp), explicit = true)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DefaultAction(if (gif) "Send GIF" else "Send sticker", {
            onSend(if (gif) ExpressionMessage.Animation(media.file.id, media.width, media.height, media.duration)
                else ExpressionMessage.Sticker(media.file.id, media.width, media.height, media.fallbackEmoji))
        }, enabled = canSend, compact = true)
        DefaultAction(if (saved == true) { if (gif) "Unsave GIF" else "Unfavorite" } else { if (gif) "Save GIF" else "Favorite" }, {
            val adding = saved != true
            working = true
            scope.launch {
                try { if (gif) client.save(media, adding) else client.favorite(media, adding); saved = adding; error = null }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { error = failure.message }
                finally { working = false }
            }
        }, enabled = saved != null && !working, compact = true)
    }
    if (!gif && media.stickerSetId != 0L) DefaultAction("View sticker pack", {
        scope.launch {
            try { pack = client.pack(media.stickerSetId); packOpen = true; error = null }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { error = failure.message }
        }
    }, compact = true)
    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    if (packOpen) pack?.let { current -> DefaultFloatingDialog(current.title, { packOpen = false }) {
        Text("${current.name} · ${current.size} stickers", color = DefaultDesign.colors.secondary)
        LazyVerticalGrid(GridCells.Adaptive(72.dp), Modifier.fillMaxWidth().height(220.dp)) {
            items(current.stickers, key = { it.file.id }) { sticker ->
                Box(Modifier.height(76.dp).clickable(enabled = canSend) {
                    onSend(ExpressionMessage.Sticker(sticker.file.id, sticker.width, sticker.height, sticker.fallbackEmoji))
                }) { if (vm != null) ExpressionMedia(MediaItem(chatId, 0, sticker, false), vm, Modifier.fillMaxSize(), explicit = true) }
            }
        }
        DefaultAction(if (current.installed) "Remove pack" else "Install pack", {
            working = true
            scope.launch {
                try { client.install(current.id, !current.installed); pack = client.pack(current.id); error = null }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { error = failure.message }
                finally { working = false }
            }
        }, enabled = !working)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    } }
}

@Composable
internal fun ConversationMediaPicker(chatId: Long, pager: PagerState, onDismiss: () -> Unit,
    onInsert: (String, Long) -> Unit, onSend: (ExpressionMessage) -> Unit, canSend: Boolean, onEmoji: (() -> Unit)? = null) {
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize()
        .semantics { paneTitle = "Emoji, stickers and GIFs" }) {
        Row(Modifier.fillMaxWidth().pointerInput(Unit) {
            var distance = 0f
            detectVerticalDragGestures(onDragStart = { distance = 0f }, onDragEnd = { if (distance > 48.dp.toPx()) onDismiss() }) { change, amount ->
                distance += amount; change.consume()
            }
        }, verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { ConversationMediaTabs(pager.currentPage, { index ->
                if (index == 0 && onEmoji != null) onEmoji()
                else scope.launch { pager.animateScrollToPage(index, animationSpec = androidx.compose.animation.core.tween(180)) }
            })
            }
            DefaultAction("Close", onDismiss, compact = true)
        }
        HorizontalPager(pager, Modifier.weight(1f), beyondViewportPageCount = 2) { page ->
            when (page) {
                0 -> if (onEmoji == null) ConversationEmojiContent(chatId, onInsert, active = pager.currentPage == page)
                1 -> StickerPicker(chatId, false, onInsert, onSend, canSend, pager.currentPage == page)
                2 -> GifPicker(chatId, onSend, canSend, pager.currentPage == page)
            }
        }
    }
}

@Composable
internal fun ConversationMediaTabs(selected: Int, onSelect: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth()) {
        listOf("Emoji", "Stickers", "GIFs").forEachIndexed { index, label ->
            Box(Modifier.weight(1f).height(48.dp).clickable(role = Role.Tab) { onSelect(index) }
                .semantics { this.selected = selected == index }, contentAlignment = Alignment.Center) {
                Text(label, color = if (selected == index) DefaultDesign.colors.accent else DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelLarge)
                if (selected == index) Box(Modifier.align(Alignment.BottomCenter).width(20.dp).height(2.dp).background(DefaultDesign.colors.accent))
            }
        }
    }
}

@Composable
internal fun ConversationEmojiContent(chatId: Long, onInsert: (String, Long) -> Unit, compact: Boolean = false, active: Boolean = true) {
    var custom by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Row { DefaultAction("Unicode", { custom = false }, compact = true); DefaultAction("Telegram emoji", { custom = true }, compact = true) }
        if (custom) StickerPicker(chatId, true, onInsert, {}, true, active, compact)
        else ConversationEmojiPicker(compact) { onInsert(it, 0) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StickerPicker(chatId: Long, custom: Boolean, onInsert: (String, Long) -> Unit,
    onSend: (ExpressionMessage) -> Unit, canSend: Boolean, active: Boolean, compact: Boolean = false) {
    val client = LocalExpressions.current
    val mediaVm = LocalMediaViewModel.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val haptics = LocalAppearance.current.haptics
    var query by rememberSaveable(custom) { mutableStateOf("") }
    var source by rememberSaveable(custom) { mutableStateOf(if (custom) "Suggested" else "Recent") }
    var packs by remember { mutableStateOf<List<StickerPack>>(emptyList()) }
    var pack by remember { mutableStateOf<StickerPack?>(null) }
    var stickers by remember { mutableStateOf<List<TelegramMedia>>(emptyList()) }
    var favorites by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var favoritesLoaded by remember { mutableStateOf(false) }
    var initialSource by rememberSaveable { mutableStateOf(true) }
    var loading by remember { mutableStateOf(false) }
    var packsLoading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<TelegramMedia?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var offset by remember { mutableIntStateOf(0) }
    var more by remember { mutableStateOf(false) }
    var packId by rememberSaveable { mutableStateOf<Long?>(null) }
    var generation by remember { mutableIntStateOf(0) }
    var loadedSource by remember { mutableStateOf<String?>(null) }
    val gridState = rememberLazyGridState()
    var lastGridSource by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(packId, source, query) {
        val key = "$packId:$source:$query"
        if (lastGridSource != key) { gridState.scrollToItem(0); lastGridSource = key }
    }
    suspend fun command(action: suspend () -> Unit) {
        try { action(); revision++ } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.message ?: "Telegram request failed." }
    }
    LaunchedEffect(client, active) { if (active) client?.updates?.collect { revision++ } }
    LaunchedEffect(client, custom, query, source == "Discover", revision) {
        if (client == null) return@LaunchedEffect
        packsLoading = true
        try {
            if (query.isNotBlank()) delay(300)
            packs = if (source == "Discover" && query.isBlank()) client.trending(custom) else client.packs(custom, query.trim())
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.message ?: "Unable to load sticker packs." }
        finally { packsLoading = false }
    }
    LaunchedEffect(client, custom, revision) {
        if (client != null && !custom) try {
            favorites = client.stickers("Favorites", false, chatId).map { it.file.id }.toSet()
            favoritesLoaded = true
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.message ?: "Unable to load favorites." }
    }
    LaunchedEffect(client, custom, source, query, revision, packId) {
        if (client == null) return@LaunchedEffect
        val requestedSource = "$source:$packId:${query.trim()}"
        generation++; loading = true; error = null
        if (loadedSource != requestedSource) { offset = 0; more = false; stickers = emptyList() }
        try {
            if (query.isNotBlank()) delay(300)
            pack = packId?.let { client.pack(it) }
            stickers = pack?.stickers ?: if (source == "Discover" && query.isBlank()) emptyList() else client.stickers(source, custom, chatId, query.trim())
            loadedSource = requestedSource
            more = pack == null && query.isNotBlank() && stickers.size == 50
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.message ?: "Unable to load stickers." }
        finally { loading = false }
    }
    LaunchedEffect(loading, packsLoading, favoritesLoaded, packs, source, packId, query) {
        if (initialSource && !custom && client != null && !loading && !packsLoading && favoritesLoaded) {
            initialSource = false
            if (source == "Recent" && packId == null && query.isBlank() && stickers.isEmpty()) {
                if (favorites.isNotEmpty()) source = "Favorites" else packId = packs.firstOrNull()?.id
            }
        }
    }
    fun choose(media: TelegramMedia) {
        if (!canSend || loading) return
        if (haptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        if (custom) scope.launch { command {
            if (client?.canUseCustom(chatId, media.customEmojiId) != true) throw ExpressionFailure("This custom emoji requires Telegram Premium in this chat.")
            onInsert(media.fallbackEmoji.ifBlank { "⭐" }, media.customEmojiId)
        } } else onSend(ExpressionMessage.Sticker(media.file.id, media.width, media.height, media.fallbackEmoji))
    }
    Column(Modifier.fillMaxSize()) {
        ConversationPickerSearch(query, { query = it; packId = null }, if (custom) "Search Telegram emoji" else "Search stickers and packs", compact)
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            (if (custom) listOf("Suggested", "Discover") else listOf("Recent", "Favorites", "Discover")).forEach { name ->
                DefaultAction(name, { source = name; packId = null; query = "" },
                    Modifier.semantics { selected = source == name && packId == null }, compact = true)
            }
            packs.forEach { item ->
                Column(Modifier.width(44.dp).height(44.dp).clickable { packId = item.id; query = "" }
                    .semantics { contentDescription = item.title; selected = packId == item.id }, horizontalAlignment = Alignment.CenterHorizontally) {
                    if (mediaVm != null && item.cover != null) ExpressionMedia(MediaItem(chatId, 0, item.cover, false), mediaVm, Modifier.size(36.dp), active = false, explicit = true)
                    if (packId == item.id) Box(Modifier.width(16.dp).height(2.dp).background(DefaultDesign.colors.accent))
                }
            }
        }
        pack?.let { current -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${current.title} · ${current.size}", Modifier.weight(1f), color = DefaultDesign.colors.text, style = MaterialTheme.typography.labelSmall)
            DefaultAction(if (current.installed) "Remove pack" else "Install pack", { scope.launch { command { client?.install(current.id, !current.installed) } } }, compact = true)
        } }
        if (loading || packsLoading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = DefaultDesign.colors.accent)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall); DefaultAction("Retry", { revision++ }, compact = true) }
        if (client == null) Text("Sign in to Telegram to browse stickers.", color = DefaultDesign.colors.secondary)
        else if (!loading && stickers.isEmpty() && source != "Discover") {
            Text(if (packs.isEmpty()) "No installed packs. Discover Telegram sticker packs." else "No stickers here yet. Choose a pack or search Telegram.", color = DefaultDesign.colors.secondary)
            DefaultAction("Discover sticker packs", { source = "Discover"; query = ""; packId = null }, compact = true)
        }
        LazyVerticalGrid(GridCells.Adaptive(84.dp), Modifier.weight(1f).padding(horizontal = 6.dp).testTag("telegram_sticker_grid_$custom"), state = gridState) {
            if (source == "Discover" && packId == null && query.isBlank()) {
                items(packs, key = { "discover:${it.id}" }, span = { GridItemSpan(maxLineSpan) }) { discovered ->
                    Row(Modifier.fillMaxWidth().clickable { packId = discovered.id }.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (mediaVm != null && discovered.cover != null) ExpressionMedia(MediaItem(chatId, 0, discovered.cover, false), mediaVm, Modifier.size(64.dp), active, explicit = true)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(discovered.title, color = DefaultDesign.colors.text)
                            Text("${discovered.size} stickers · ${if (discovered.installed) "Installed" else "Open pack"}", color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
            items(stickers.distinctBy { it.file.id }, key = { it.file.id }) { media ->
                Box(Modifier.aspectRatio(1f).combinedClickable(onClick = { choose(media) }, onLongClick = {
                    if (haptics) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    preview = media
                }, hapticFeedbackEnabled = false).padding(4.dp)) {
                    if (mediaVm != null) ExpressionMedia(MediaItem(chatId, 0, media, false), mediaVm, Modifier.fillMaxSize(), active && preview == null, explicit = true)
                }
            }
            if (more) item(span = { GridItemSpan(maxLineSpan) }) {
                DefaultAction("Load more stickers", { if (!loading) scope.launch {
                    val started = generation
                    val search = query.trim()
                    loading = true
                    try {
                        val next = offset + 50
                        val page = client?.stickers(source, custom, chatId, search, next).orEmpty()
                        if (generation == started && query.trim() == search) {
                            stickers = (stickers + page).distinctBy { it.file.id }; offset = next; more = page.size == 50
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Exception) { if (generation == started) error = failure.message } finally { if (generation == started) loading = false }
                } }, compact = true)
            }
        }
    }
    preview?.let { media -> DefaultFloatingDialog(if (custom) "Custom emoji" else "Sticker", { preview = null }) {
        if (mediaVm != null) ExpressionMedia(MediaItem(chatId, 0, media, false), mediaVm, Modifier.size(220.dp), explicit = true)
        DefaultAction(if (custom) "Insert" else "Send", { choose(media); preview = null }, enabled = canSend)
        if (!custom) DefaultAction(if (media.file.id in favorites) "Remove from Favorites" else "Add to Favorites", {
            scope.launch { command { client?.favorite(media, media.file.id !in favorites) } }
        })
        if (media.stickerSetId != 0L) DefaultAction("View sticker pack", { packId = media.stickerSetId; query = ""; preview = null })
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    } }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GifPicker(chatId: Long, onSend: (ExpressionMessage) -> Unit, canSend: Boolean, active: Boolean) {
    val client = LocalExpressions.current
    val mediaVm = LocalMediaViewModel.current
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var page by remember { mutableStateOf(GifPage(emptyList())) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<GifResult?>(null) }
    var lastPreview by remember { mutableStateOf<GifResult?>(null) }
    SideEffect { if (preview != null) lastPreview = preview }
    val gridState = rememberLazyGridState()
    val haptic = LocalHapticFeedback.current
    val haptics = LocalAppearance.current.haptics
    var revision by remember { mutableIntStateOf(0) }
    var generation by remember { mutableIntStateOf(0) }
    LaunchedEffect(client, active) { if (active) client?.updates?.collect { if (it.optString("@type") == "updateSavedAnimations") revision++ } }
    LaunchedEffect(query, revision, client) {
        if (client == null) return@LaunchedEffect
        generation++; loading = true; error = null; page = GifPage(emptyList())
        try { if (query.isNotBlank()) delay(300); page = client.gifs(chatId, query.trim()) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { page = GifPage(emptyList()); error = failure.message }
        finally { loading = false }
    }
    fun send(result: GifResult) { if (canSend && !loading) onSend(if (result.queryId != 0L) ExpressionMessage.Inline(result.queryId, result.resultId)
        else ExpressionMessage.Animation(result.media.file.id, result.media.width, result.media.height, result.media.duration)) }
    Column(Modifier.fillMaxSize()) {
        DefaultInput(query, { query = it }, "Search GIFs", Modifier.fillMaxWidth())
        Text(if (query.isBlank()) "Saved GIFs" else "GIFs · ${page.provider}", color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelSmall)
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = DefaultDesign.colors.accent)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall); DefaultAction("Retry", { revision++ }, compact = true) }
        if (!loading && page.results.isEmpty()) Text(if (client == null) "Sign in to Telegram to browse GIFs." else "No GIFs found.", color = DefaultDesign.colors.secondary)
        LazyVerticalGrid(GridCells.Fixed(2), Modifier.weight(1f).padding(horizontal = 8.dp), state = gridState, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(page.results.distinctBy { "${it.queryId}:${it.resultId}:${it.media.file.id}" }, key = { "${it.queryId}:${it.resultId}:${it.media.file.id}" }) { result ->
                Box(Modifier.fillMaxWidth().aspectRatio((result.media.width.toFloat() / result.media.height.coerceAtLeast(1)).coerceIn(.7f, 1.8f))
                    .clip(RoundedCornerShape(12.dp)).combinedClickable(onClick = { send(result) }, onLongClick = {
                        if (haptics) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        preview = result
                    }, hapticFeedbackEnabled = false)) {
                    if (mediaVm != null) ExpressionMedia(MediaItem(chatId, 0, result.media, false), mediaVm, Modifier.fillMaxSize(), active && preview == null, explicit = true)
                }
            }
            if (page.next.isNotBlank()) item(span = { GridItemSpan(maxLineSpan) }) { DefaultAction("More GIFs", { if (!loading) scope.launch {
                val started = generation
                val search = query.trim()
                val previous = page
                loading = true
                try {
                    val next = client?.gifs(chatId, search, previous.next)
                    if (next != null && generation == started && query.trim() == search)
                        page = next.copy(results = (previous.results + next.results).distinctBy { "${it.queryId}:${it.resultId}:${it.media.file.id}" })
                }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { if (generation == started) error = failure.message } finally { if (generation == started) loading = false }
            } }, compact = true) }
        }
    }
    DefaultFloatingWorkspace(preview != null, "GIF preview", { preview = null }) {
        (preview ?: lastPreview)?.let { result ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("GIF preview", Modifier.weight(1f), color = DefaultDesign.colors.text, style = MaterialTheme.typography.titleMedium)
            DefaultAction("Close", { preview = null }, compact = true)
        }
        if (mediaVm != null) ExpressionMedia(MediaItem(chatId, 0, result.media, false), mediaVm, Modifier.fillMaxWidth().weight(1f), explicit = true)
        DefaultAction("Send", { send(result); preview = null }, enabled = canSend)
        DefaultAction(if (result.queryId == 0L) "Remove saved GIF" else "Save GIF", { scope.launch {
            try { client?.save(result.media, result.queryId != 0L); revision++; preview = null }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { error = failure.message }
        } })
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    } }
}
