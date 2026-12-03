package com.vector.messenger.feature

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Star
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.vector.core.media.*
import com.vector.messenger.design.*
import com.vector.messenger.feature.media.*
import com.vector.messenger.telegram.*
import kotlinx.coroutines.*

internal val LocalExpressions = staticCompositionLocalOf<TdlibExpressionClient?> { null }

@Composable
internal fun ConversationMediaLibrary(visible: Boolean, chatId: Long, tab: Int, onTab: (Int) -> Unit, onDismiss: () -> Unit,
    onInsert: (String, Long) -> Unit, onSend: (ExpressionMessage) -> Unit, canSend: Boolean, onEmoji: (() -> Unit)? = null, originBounds: Rect? = null) {
    val savedContent = rememberSaveableStateHolder()
    val pager = rememberPagerState(initialPage = tab, pageCount = { 3 })
    val client = LocalExpressions.current
    val stickerMemory = remember(client, chatId) { StickerLibraryMemory() }
    val gifMemory = remember(client, chatId) { GifLibraryMemory() }
    var searchBack by remember { mutableStateOf<(() -> Unit)?>(null) }
    val registerSearchBack = remember { { action: (() -> Unit)? -> searchBack = action } }
    LaunchedEffect(client, chatId) { client?.updates?.collect {
        val type = it.optString("@type")
        stickerMemory.changed(type)
        if (type == "updateSavedAnimations") gifMemory.pages.remove("")
    } }
    // Independent experiences: never wait for a hidden horizontal pager to lay out.
    LaunchedEffect(visible, tab) { if (visible) onTab(tab) }
    DefaultFloatingWorkspace(visible, if (tab == 1) "Stickers" else "Telegram media library", onDismiss, originBounds = originBounds,
        onBack = { if (tab == 1 && searchBack != null) searchBack?.invoke() else onDismiss() }) {
        savedContent.SaveableStateProvider("media-library") {
            ConversationMediaPicker(chatId, pager, onDismiss,
                onInsert = { emoji, id -> if (visible) onInsert(emoji, id) },
                onSend = { if (visible) { onSend(it); onDismiss() } }, canSend = canSend && visible, onEmoji = onEmoji,
                stickerMemory = stickerMemory, gifMemory = gifMemory, active = visible, onSearchBack = registerSearchBack, selectedTab = tab)
        }
    }
}

/** The existing message action window also previews received stickers and animations. */
@Composable
internal fun ConversationExpressionActions(chatId: Long, messageId: Long, media: TelegramMedia, canSend: Boolean, showPreview: Boolean = true, onSend: (ExpressionMessage) -> Unit) {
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
    if (vm != null && showPreview) ExpressionMedia(MediaItem(chatId, messageId, media, false), vm, Modifier.fillMaxWidth().height(150.dp), explicit = true)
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
    onInsert: (String, Long) -> Unit, onSend: (ExpressionMessage) -> Unit, canSend: Boolean, onEmoji: (() -> Unit)? = null,
    stickerMemory: StickerLibraryMemory? = null, gifMemory: GifLibraryMemory? = null, active: Boolean = true, onSearchBack: (((() -> Unit)?) -> Unit)? = null, selectedTab: Int = pager.currentPage) {
    when (selectedTab) {
        0 -> if (onEmoji == null) ConversationEmojiContent(chatId, onInsert, active = active)
        1 -> StickerPicker(chatId, false, onInsert, onSend, canSend, active, retained = stickerMemory, onSearchBack = onSearchBack)
        2 -> Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("GIFs", Modifier.weight(1f), color = DefaultDesign.colors.text, style = MaterialTheme.typography.titleMedium)
                DefaultAction("Close", onDismiss, compact = true)
            }
            GifPicker(chatId, onSend, canSend, active, gifMemory)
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
    onSend: (ExpressionMessage) -> Unit, canSend: Boolean, active: Boolean, compact: Boolean = false,
    retained: StickerLibraryMemory? = null, onSearchBack: (((() -> Unit)?) -> Unit)? = null) {
    val client = LocalExpressions.current
    val mediaVm = LocalMediaViewModel.current
    val memory = retained ?: remember(client, chatId, custom) { StickerLibraryMemory(custom) }
    val scope = rememberCoroutineScope()
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    val haptic = LocalHapticFeedback.current
    val settings = LocalAppearance.current
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var generation by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<TelegramMedia?>(null) }
    var packDetails by remember { mutableStateOf<StickerPack?>(null) }
    val search = query.trim().takeIf { searching }.orEmpty()
    val pageKey = if (search.isNotBlank()) "search:$search" else memory.packId?.let { "pack:$it" } ?: memory.source
    val page = memory.pages[pageKey]
    val imeVisible by rememberUpdatedState(WindowInsets.ime.getBottom(density) > WindowInsets.navigationBars.getBottom(density))
    fun closeSearch() { searching = false; query = ""; keyboard?.hide() }
    val back by rememberUpdatedState<() -> Unit>({ if (imeVisible) keyboard?.hide() else closeSearch() })
    DisposableEffect(searching, active) {
        onSearchBack?.invoke(if (searching && active) ({ back() }) else null)
        onDispose { onSearchBack?.invoke(null) }
    }
    BackHandler(searching && active) { back() }
    LaunchedEffect(searching) { if (searching) { focus.requestFocus(); keyboard?.show() } }
    LaunchedEffect(client, active) {
        // The retained regular library observes updates even while closed in its owner.
        if (active && retained == null) client?.updates?.collect { memory.changed(it.optString("@type")) }
    }
    LaunchedEffect(client, active, memory.revision, pageKey) {
        if (client == null || !active) return@LaunchedEffect
        generation++
        error = null
        if (memory.pages[pageKey] != null && memory.installed != null && (custom || memory.favorites != null) && (custom || memory.initialized)) { loading = false; return@LaunchedEffect }
        loading = true; error = null
        try { coroutineScope {
            if (search.isNotBlank()) delay(300)
            val installed = async {
                if (memory.installed == null) try { memory.installed = client.packs(custom) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { error = failure.message }
            }
            val favorites = async {
                if (!custom && memory.favorites == null) try {
                    val values = client.stickers("Favorites", false, chatId)
                    ensureActive()
                    memory.favorites = values.map { it.file.id }.toSet()
                    memory.put("Favorites", StickerLibraryPage(stickers = values))
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { error = failure.message }
            }
            if (pageKey == "Favorites") favorites.await()
            if (memory.pages[pageKey] == null) {
                val result = when {
                    search.isNotBlank() -> {
                        val stickers = client.stickers(memory.source, custom, chatId, search)
                        val packs = client.packs(custom, search)
                        StickerLibraryPage(stickers = stickers, packs = packs, more = stickers.size == 50)
                    }
                    memory.packId != null -> client.pack(memory.packId!!).let { StickerLibraryPage(stickers = it.stickers, pack = it) }
                    memory.source == "Discover" -> StickerLibraryPage(packs = client.trending(custom))
                    else -> StickerLibraryPage(stickers = client.stickers(memory.source, custom, chatId))
                }
                ensureActive()
                memory.put(pageKey, result)
            }
            // Make the selected page usable before unrelated strip/favorite metadata completes.
            loading = false
            installed.await(); favorites.await()
            if (!memory.initialized && !custom && search.isBlank()) {
                val recent = memory.pages["Recent"] ?: StickerLibraryPage(stickers = client.stickers("Recent", false, chatId)).also { memory.put("Recent", it) }
                if (memory.packId == null && memory.source == "Recent" && recent.stickers.isEmpty()) {
                    if (!memory.favorites.isNullOrEmpty()) memory.source = "Favorites"
                    else memory.installed.orEmpty().firstOrNull()?.let { memory.packId = it.id }
                }
                memory.initialized = true
            }
        }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.message ?: "Unable to load Telegram stickers." }
        finally { loading = false }
    }
    fun select(source: String, pack: Long? = null) { closeSearch(); memory.source = source; memory.packId = pack }
    fun choose(media: TelegramMedia) {
        if (!canSend || !active) return
        if (settings.haptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        if (custom) scope.launch {
            try {
                if (client?.canUseCustom(chatId, media.customEmojiId) != true) throw ExpressionFailure("This custom emoji requires Telegram Premium in this chat.")
                onInsert(media.fallbackEmoji.ifBlank { "⭐" }, media.customEmojiId)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { error = failure.message }
        } else onSend(ExpressionMessage.Sticker(media.file.id, media.width, media.height, media.fallbackEmoji))
    }
    fun details(id: Long) { scope.launch {
        try { packDetails = client?.pack(id) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.message }
    } }
    Column(Modifier.fillMaxSize().semantics { paneTitle = if (custom) "Telegram emoji" else "Stickers" }) {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (searching) {
                DefaultInput(query, { query = it }, if (custom) "Search Telegram emoji" else "Search stickers", Modifier.weight(1f).focusRequester(focus), framed = false)
                DefaultIconControl(Icons.Default.Close, "Close sticker search", ::closeSearch, quiet = true)
            } else {
                Text(if (custom) "Telegram emoji" else "Stickers", Modifier.weight(1f), color = DefaultDesign.colors.text, style = MaterialTheme.typography.titleMedium)
                DefaultIconControl(Icons.Default.Search, "Search stickers", { searching = true }, quiet = true)
            }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = DefaultDesign.colors.accent)
        error?.let { message -> Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(message, Modifier.weight(1f), color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.bodySmall)
            DefaultIconControl(VectorIcons.Refresh, "Retry sticker loading", { memory.changed("refresh") }, quiet = true)
        } }
        Crossfade(pageKey, Modifier.weight(1f), animationSpec = tween(VectorMotionSpec.duration(170, settings)), label = "Sticker pack") { key ->
            val content = memory.pages[key]
            LazyVerticalGrid(GridCells.Adaptive(78.dp), Modifier.fillMaxSize().padding(horizontal = 6.dp).testTag("telegram_sticker_grid_$custom"),
                state = memory.grid(key), contentPadding = PaddingValues(bottom = 6.dp)) {
                if (client == null) item(span = { GridItemSpan(maxLineSpan) }) { Text("Sign in to browse Telegram stickers.", Modifier.padding(16.dp), color = DefaultDesign.colors.secondary) }
                if (content != null && content.stickers.isEmpty() && content.packs.isEmpty() && !loading) item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(if (search.isNotBlank()) "No stickers found." else "No stickers here yet.", Modifier.padding(16.dp), color = DefaultDesign.colors.secondary)
                }
                items(content?.packs.orEmpty(), key = { "pack:${it.id}" }, span = { GridItemSpan(maxLineSpan) }) { discovered ->
                    Row(Modifier.fillMaxWidth().combinedClickable(onClick = { if (key == pageKey) select("Discover", discovered.id) },
                        onLongClick = { details(discovered.id) }, onLongClickLabel = "Sticker pack details").padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (mediaVm != null && discovered.cover != null) ExpressionMedia(MediaItem(chatId, 0, discovered.cover, false), mediaVm, Modifier.size(56.dp), active = active && key == pageKey, explicit = true)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(discovered.title, color = DefaultDesign.colors.text, style = MaterialTheme.typography.bodyMedium)
                            Text("${discovered.size} stickers", color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                items(content?.stickers.orEmpty().distinctBy { it.file.id }, key = { "sticker:${it.file.id}" }) { media ->
                    Box(Modifier.aspectRatio(1f).combinedClickable(onClick = { if (key == pageKey) choose(media) }, onLongClick = {
                        if (settings.haptics) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        preview = media
                    }, hapticFeedbackEnabled = false).padding(4.dp)) {
                        if (mediaVm != null) ExpressionMedia(MediaItem(chatId, 0, media, false), mediaVm, Modifier.fillMaxSize(), active && key == pageKey && preview == null && packDetails == null, explicit = true)
                    }
                }
                if (content?.more == true) item(span = { GridItemSpan(maxLineSpan) }) { DefaultAction("Load more", { if (!loading) scope.launch {
                    val started = generation
                    loading = true
                    try {
                        val next = content.offset + 50
                        val batch = client?.stickers(memory.source, custom, chatId, key.removePrefix("search:"), next).orEmpty()
                        currentCoroutineContext().ensureActive()
                        if (generation == started) memory.put(key, content.copy(stickers = (content.stickers + batch).distinctBy { it.file.id }, offset = next, more = batch.size == 50))
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Exception) { if (generation == started) error = failure.message }
                    finally { if (generation == started) loading = false }
                } }, enabled = !loading, compact = true) }
            }
        }
        LazyRow(Modifier.fillMaxWidth().height(56.dp).testTag("sticker_pack_navigation"), state = memory.strip, contentPadding = PaddingValues(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!custom) {
                item("recent") { StickerPackTab("Recent stickers", memory.source == "Recent" && memory.packId == null && search.isBlank(), VectorIcons.Clock, { select("Recent") }) }
                item("favorites") { StickerPackTab("Favorite stickers", memory.source == "Favorites" && memory.packId == null && search.isBlank(), Icons.Default.Star, { select("Favorites") }) }
            } else item("suggested") { StickerPackTab("Suggested Telegram emoji", memory.packId == null && memory.source == "Suggested", VectorIcons.Emoji, { select("Suggested") }) }
            items(memory.installed.orEmpty(), key = { "installed:${it.id}" }) { installed ->
                StickerPackTab(installed.title, memory.packId == installed.id && search.isBlank(), VectorIcons.Attach,
                    { select("Pack", installed.id) }, onLongClick = { packDetails = installed }) {
                    if (mediaVm != null && installed.cover != null) ExpressionMedia(MediaItem(chatId, 0, installed.cover, false), mediaVm, Modifier.size(36.dp), active = false, explicit = true)
                    else DesignIcon(VectorIcons.Attach, null, Modifier.size(22.dp), tint = DefaultDesign.colors.secondary)
                }
            }
            item("discover") { StickerPackTab("Add or discover sticker packs", search.isBlank() && (memory.source == "Discover" || memory.packId != null) && memory.installed.orEmpty().none { it.id == memory.packId }, VectorIcons.Plus, { select("Discover") }) }
        }
    }
    preview?.let { media -> DefaultFloatingDialog(if (custom) "Custom emoji" else "Sticker", { preview = null }) {
        if (mediaVm != null) ExpressionMedia(MediaItem(chatId, 0, media, false), mediaVm, Modifier.size(220.dp), explicit = true)
        DefaultAction(if (custom) "Insert" else "Send", { choose(media); preview = null }, enabled = canSend && !loading)
        if (!custom && memory.favorites != null) DefaultAction(if (media.file.id in memory.favorites.orEmpty()) "Remove from Favorites" else "Add to Favorites", { scope.launch {
            working = true
            try { client?.favorite(media, media.file.id !in memory.favorites.orEmpty()); memory.changed("updateFavoriteStickers") }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { error = failure.message }
            finally { working = false }
        } }, enabled = !working)
        if (media.stickerSetId != 0L) DefaultAction("View Sticker Pack", { preview = null; details(media.stickerSetId) })
        error?.let { Text(it, color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.bodySmall) }
    } }
    packDetails?.let { pack -> DefaultFloatingDialog(pack.title, { packDetails = null }) {
        pack.cover?.let { cover -> if (mediaVm != null) ExpressionMedia(MediaItem(chatId, 0, cover, false), mediaVm, Modifier.size(100.dp), explicit = true) }
        Text("${pack.size} stickers", color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.bodySmall)
        DefaultAction("Open pack", { packDetails = null; select("Pack", pack.id) })
        DefaultAction(if (pack.installed) "Remove pack" else "Install pack", { scope.launch {
            working = true
            try { client?.install(pack.id, !pack.installed); memory.changed("refresh"); packDetails = client?.pack(pack.id) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { error = failure.message }
            finally { working = false }
        } }, enabled = !working)
        error?.let { Text(it, color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.bodySmall) }
    } }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StickerPackTab(label: String, selected: Boolean, icon: ImageVector, onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null, artwork: (@Composable () -> Unit)? = null) {
    Box(Modifier.size(52.dp, 56.dp).combinedClickable(role = Role.Tab, onClick = onClick, onLongClick = onLongClick,
        onLongClickLabel = if (onLongClick != null) "Sticker pack details" else null)
        .semantics { contentDescription = label; this.selected = selected }, contentAlignment = Alignment.Center) {
        if (artwork != null) artwork() else DesignIcon(icon, null, Modifier.size(22.dp), tint = if (selected) DefaultDesign.colors.accent else DefaultDesign.colors.secondary)
        if (selected) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp).size(16.dp, 2.dp).background(DefaultDesign.colors.accent))
    }
}


@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GifPicker(chatId: Long, onSend: (ExpressionMessage) -> Unit, canSend: Boolean, active: Boolean, retained: GifLibraryMemory? = null) {
    val client = LocalExpressions.current
    val mediaVm = LocalMediaViewModel.current
    val scope = rememberCoroutineScope()
    val memory = retained ?: remember(client, chatId) { GifLibraryMemory() }
    var query by rememberSaveable { mutableStateOf(memory.query) }
    var page by remember { mutableStateOf(memory.pages[query.trim()] ?: GifPage(emptyList())) }
    var displayedQuery by remember { mutableStateOf(query.trim()) }
    SideEffect { memory.query = query }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<GifResult?>(null) }
    var lastPreview by remember { mutableStateOf<GifResult?>(null) }
    SideEffect { if (preview != null) lastPreview = preview }
    val gridState = memory.grid(query.trim())
    val haptic = LocalHapticFeedback.current
    val haptics = LocalAppearance.current.haptics
    var revision by remember { mutableIntStateOf(0) }
    var generation by remember { mutableIntStateOf(0) }
    LaunchedEffect(client, active) { if (active) client?.updates?.collect { if (it.optString("@type") == "updateSavedAnimations") { memory.pages.remove(""); revision++ } } }
    LaunchedEffect(query, revision, client, active) {
        if (client == null || !active) return@LaunchedEffect
        generation++; error = null
        val search = query.trim()
        memory.pages[search]?.let {
            page = it; displayedQuery = search
            if (search.isBlank()) { loading = false; return@LaunchedEffect }
        }
        loading = true
        if (displayedQuery != search) page = GifPage(emptyList())
        displayedQuery = search
        try {
            if (search.isNotBlank()) delay(300)
            page = client.gifs(chatId, search)
            memory.put(search, page)
        }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.message }
        finally { loading = false }
    }
    fun send(result: GifResult) { if (canSend && active && (!loading || query.isBlank())) onSend(if (result.queryId != 0L) ExpressionMessage.Inline(result.queryId, result.resultId)
        else ExpressionMessage.Animation(result.media.file.id, result.media.width, result.media.height, result.media.duration)) }
    val results = remember(page.results) { page.results.distinctBy { "${it.queryId}:${it.resultId}:${it.media.file.id}" } }
    Column(Modifier.fillMaxSize()) {
        DefaultInput(query, { query = it }, "Search GIFs", Modifier.fillMaxWidth())
        Text(if (query.isBlank()) "Saved GIFs" else "GIFs · ${page.provider}", color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelSmall)
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = DefaultDesign.colors.accent)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall); DefaultAction("Retry", { memory.pages.remove(query.trim()); revision++ }, compact = true) }
        if (!loading && page.results.isEmpty()) Text(if (client == null) "Sign in to Telegram to browse GIFs." else "No GIFs found.", color = DefaultDesign.colors.secondary)
        LazyVerticalGrid(GridCells.Fixed(2), Modifier.weight(1f).padding(horizontal = 8.dp), state = gridState, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(results, key = { "${it.queryId}:${it.resultId}:${it.media.file.id}" }, contentType = { "gif" }) { result ->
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
                        page = next.copy(results = (previous.results + next.results).distinctBy { "${it.queryId}:${it.resultId}:${it.media.file.id}" }).also { memory.put(search, it) }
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
            try { client?.save(result.media, result.queryId != 0L); memory.pages.remove(""); revision++; preview = null }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { error = failure.message }
        } })
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    } }
}
