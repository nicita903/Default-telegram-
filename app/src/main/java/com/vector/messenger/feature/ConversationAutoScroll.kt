package com.vector.messenger.feature

import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.core.HistoryState
import com.vector.core.messaging.ConversationBookmark
import com.vector.core.messaging.ConversationScrollPolicy
import com.vector.messenger.design.ChatMotion
import com.vector.messenger.design.LocalConversationHeaderInset
import com.vector.messenger.design.VectorMotionSpec
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

internal class ConversationScroll {
    var pending by mutableIntStateOf(0)
    var restoring by mutableStateOf(true)
    var away by mutableStateOf(false)
    var latest: () -> Unit = {}
    var jump: (Long) -> Unit = {}
    var jumpToRemote: (Long) -> Unit = {}
    var visible: (List<Long>) -> Unit = {}
}

private enum class ScrollMode { FOLLOW_LATEST, PRESERVE_POSITION }

private data class Jump(val messageId: Long? = null, val latestWindow: Boolean = true, val previousHead: Long? = null,
    val loadAnchor: Boolean = false)

/** Match measured keys, not an arbitrary frame delay. Older pages may be appended offscreen. */
internal fun LazyListLayoutInfo.matchesMessages(newestFirst: List<Long>): Boolean {
    var found = false
    for (item in visibleItemsInfo) {
        val id = item.key as? Long ?: continue
        if (newestFirst.getOrNull(item.index) != id) return false
        found = true
    }
    return found || newestFirst.isEmpty() && totalItemsCount <= 1
}

@Composable
internal fun rememberConversationScroll(
    chatId: Long, session: Long, list: LazyListState, vm: ChatsViewModel,
    rowIds: List<Long>, albumAnchors: Map<Long, Long>, history: HistoryState, suspended: Boolean = false,
): ConversationScroll {
    val owner by vm.conversationAccount.collectAsStateWithLifecycle()
    val account = owner
    val control = remember(chatId, session, list, account) { ConversationScroll() }
    val openingBookmark = remember(control) { vm.bookmark(account, session, chatId) }
    val currentIds by rememberUpdatedState(rowIds)
    val currentAlbums by rememberUpdatedState(albumAnchors)
    fun rowFor(id: Long): Long = currentAlbums[id] ?: id
    val page by rememberUpdatedState(history)
    val paused by rememberUpdatedState(suspended)
    val appearance by rememberUpdatedState(LocalAppearance.current)
    val header = LocalConversationHeaderInset.current
    val headerPixels by rememberUpdatedState(with(LocalDensity.current) { header.roundToPx() })
    val distanceForLatest by rememberUpdatedState(with(LocalDensity.current) { 80.dp.roundToPx() })
    val signals = remember(control) { Channel<Unit>(Channel.CONFLATED) }
    val pendingIds = remember(control) { linkedSetOf<Long>() }
    var requestedJump by remember(control) { mutableStateOf<Jump?>(null) }
    var pendingFollowId by remember(control) { mutableStateOf<Long?>(null) }
    var mode by remember(control) { mutableStateOf(ScrollMode.PRESERVE_POSITION) }
    var unresolvedBookmark by remember(control) { mutableStateOf(false) }
    var programmatic by remember(control) { mutableStateOf(false) }
    var dragged by remember(control) { mutableStateOf(false) }
    var motion by remember(control) { mutableStateOf<Job?>(null) }

    fun atBottom() = !list.canScrollBackward || list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset <= 1
    fun userScrolling() = dragged || list.isScrollInProgress && !programmatic
    fun saveBookmark(anchor: Long, offset: Int, latest: Boolean) {
        if (!unresolvedBookmark) vm.saveBookmark(account, session, chatId, ConversationBookmark(anchor, offset, latest))
    }
    fun request(jump: Jump) {
        requestedJump = jump
        pendingFollowId = null
        unresolvedBookmark = false
        signals.trySend(Unit)
    }
    fun addPending(id: Long, show: Boolean = true) {
        pendingIds.add(id)
        while (pendingIds.size > 1200) pendingIds.remove(pendingIds.first())
        if (show) control.pending = pendingIds.size
    }

    LifecycleStartEffect(control) {
        onStopOrDispose {
            val layout = list.layoutInfo
            if (!control.restoring && layout.matchesMessages(currentIds)) {
                val anchor = layout.visibleItemsInfo.firstOrNull { it.index == list.firstVisibleItemIndex }?.key as? Long
                if (anchor != null) saveBookmark(anchor, list.firstVisibleItemScrollOffset, page.atLatest && atBottom())
            }
        }
    }

    control.latest = { request(Jump()) }
    control.jump = { request(Jump(it, latestWindow = false)) }
    control.jumpToRemote = { request(Jump(it, latestWindow = false, loadAnchor = true)) }
    control.visible = { visible ->
        if (pendingIds.removeAll(visible.toSet())) control.pending = pendingIds.size
    }

    LaunchedEffect(control) {
        list.interactionSource.interactions.collect { event ->
            when (event) {
                is DragInteraction.Start -> {
                    dragged = true
                    mode = ScrollMode.PRESERVE_POSITION
                    pendingFollowId = null
                    requestedJump = null
                    unresolvedBookmark = false
                    control.pending = pendingIds.size
                    motion?.cancel()
                    vm.viewport(chatId, false, true)
                }
                is DragInteraction.Stop, is DragInteraction.Cancel -> dragged = false
            }
            signals.trySend(Unit)
        }
    }
    LaunchedEffect(suspended, control) {
        if (suspended) {
            if (pendingFollowId != null) mode = ScrollMode.PRESERVE_POSITION
            pendingFollowId = null
            control.pending = pendingIds.size
            motion?.cancel()
            vm.viewport(chatId, false, userScrolling())
        }
        signals.trySend(Unit)
    }
    LaunchedEffect(control) {
        vm.arrivals.collect { arrival ->
            if (arrival.chatId != chatId || arrival.session != session) return@collect
            if (arrival.localSend) request(Jump(arrival.messageId, previousHead = currentIds.firstOrNull()))
            else if (arrival.followLatest && mode == ScrollMode.FOLLOW_LATEST &&
                !control.restoring && !paused && chatId !in vm.reactingChats.value && !userScrolling()) {
                if (!arrival.outgoing) addPending(arrival.messageId, show = false)
                pendingFollowId = arrival.messageId
                signals.trySend(Unit)
            } else if (!arrival.outgoing) {
                addPending(arrival.messageId)
                if (paused) mode = ScrollMode.PRESERVE_POSITION
            }
        }
    }
    LaunchedEffect(control) {
        vm.submitted.collect { if (it == chatId) request(Jump()) }
    }
    LaunchedEffect(control) {
        var wasUserScrolling = false
        snapshotFlow {
            // Read layout and IDs together, including changes in padding/viewport without new rows.
            val layout = list.layoutInfo
            val order = currentIds
            val currentPage = page
            val scrolling = userScrolling()
            val bottom = atBottom()
            val offset = list.firstVisibleItemScrollOffset
            val first = list.firstVisibleItemIndex
            val anchor = layout.visibleItemsInfo.firstOrNull { it.index == first }?.key as? Long
            val distance = layout.visibleItemsInfo.firstOrNull { it.index == 0 }?.let { maxOf(-it.offset, offset) }
                ?: if (first == 0) offset else Int.MAX_VALUE
            val coherent = layout.matchesMessages(order)
            Viewport(order, currentPage, coherent, anchor, offset, distance, bottom, scrolling,
                programmatic, paused, control.restoring)
        }.collect { viewport ->
            val latest = viewport.bottom && viewport.page.atLatest && !viewport.page.initializing
            if (!viewport.restoring && viewport.coherent) {
                if (viewport.scrolling) {
                    wasUserScrolling = true
                    unresolvedBookmark = false
                    mode = ScrollMode.PRESERVE_POSITION
                    pendingFollowId = null
                } else if (wasUserScrolling) {
                    wasUserScrolling = false
                    if (latest && !viewport.paused) mode = ScrollMode.FOLLOW_LATEST
                }
                control.away = !viewport.page.atLatest || viewport.distance > distanceForLatest && pendingFollowId == null && !viewport.programmatic
                // LazyColumn preserves an existing first-visible key itself. Keep the prior
                // bookmark until the worker has handled a vanished key.
                val old = vm.bookmark(account, session, chatId)
                if (viewport.anchor != null && !viewport.scrolling && !viewport.programmatic && pendingFollowId == null &&
                    !viewport.page.initializing && (old == null || old.anchor in viewport.order || latest)) {
                    saveBookmark(viewport.anchor, viewport.offset, latest)
                }
            }
            vm.viewport(chatId, mode == ScrollMode.FOLLOW_LATEST && viewport.page.atLatest && !viewport.page.initializing &&
                !viewport.restoring && !viewport.scrolling && !viewport.paused, viewport.scrolling)
            signals.trySend(Unit)
        }
    }

    // One owner for initial positioning, a deleted-key fallback, explicit jumps and live follow.
    // New data wakes the owner without cancelling an animation that is already running.
    LaunchedEffect(control) {
        var anchorRequested = false
        var olderRequestedAt: Long? = null
        var latestRequested = false
        var explicitAnchor: Jump? = null
        var previousOrder = emptyList<Long>()
        for (signal in signals) {
            val currentPage = page
            val order = currentIds
            if (currentPage.chatId != null && currentPage.chatId != chatId) continue
            if (currentPage.initializing) {
                if (!latestRequested) control.restoring = true
                continue
            }
            if (paused || userScrolling()) continue

            if (control.restoring) {
                if (order.isEmpty() || currentPage.loading || !list.layoutInfo.matchesMessages(order)) continue
                val initialId = currentPage.initialMessageId.takeIf { openingBookmark == null }
                val restore = openingBookmark?.takeUnless { it.nearLatest }
                if (openingBookmark?.nearLatest == true && !currentPage.atLatest && !latestRequested && currentPage.error == null) {
                    latestRequested = true
                    vm.latest(chatId)
                    continue
                }
                val (target, offset) = ConversationScrollPolicy.openingTarget(openingBookmark, initialId)
                val index = target?.let(::rowFor)?.let(order::indexOf) ?: -1
                if (index < 0 && restore != null && currentPage.error == null) {
                    if (!anchorRequested) {
                        anchorRequested = true
                        vm.loadAnchor(chatId, restore.anchor)
                        continue
                    }
                    unresolvedBookmark = true
                }
                programmatic = true
                try {
                    list.scrollToItem(index.coerceAtLeast(0), if (index >= 0) offset else 0)
                    // A loaded anchor can still be clamped if there are too few older rows to fill
                    // the viewport. Removing an unread separator on reopen can expose this case.
                    if (restore != null && index >= 0 &&
                        (list.firstVisibleItemIndex != index || list.firstVisibleItemScrollOffset != restore.offset) &&
                        !list.canScrollForward && currentPage.hasMore && currentPage.error == null &&
                        olderRequestedAt != order.last()) {
                        olderRequestedAt = order.last()
                        vm.older(chatId)
                        continue
                    }
                    if (initialId != null && index >= 0) {
                        val layout = list.layoutInfo
                        val row = layout.visibleItemsInfo.firstOrNull { it.key == rowFor(initialId) }
                        if (row != null) {
                            val above = (layout.viewportEndOffset - row.size - headerPixels).coerceAtLeast(0)
                            if (above > 0) list.scrollToItem(index, -above)
                        }
                    }
                    previousOrder = currentIds
                    mode = if (page.atLatest && atBottom()) ScrollMode.FOLLOW_LATEST else ScrollMode.PRESERVE_POSITION
                    control.restoring = false
                } finally {
                    programmatic = false
                }
                continue
            }

            val jump = requestedJump
            if (jump == null) latestRequested = false
            if (jump?.latestWindow == true && !currentPage.atLatest) {
                if (latestRequested && currentPage.error != null) {
                    requestedJump = null
                    latestRequested = false
                } else if (!latestRequested) {
                    latestRequested = true
                    vm.latest(chatId)
                }
                continue
            }
            if (jump?.loadAnchor == true && jump.messageId != null && rowFor(jump.messageId) !in order) {
                if (currentPage.loading) continue
                if (explicitAnchor !== jump) {
                    explicitAnchor = jump
                    vm.loadAnchor(chatId, jump.messageId)
                } else requestedJump = null
                continue
            }
            explicitAnchor = null
            if (!list.layoutInfo.matchesMessages(order) || order.isEmpty()) continue
            if (jump?.latestWindow == true && jump.messageId != null && rowFor(jump.messageId) !in order &&
                !latestRequested && order.first() == jump.previousHead) continue

            val saved = vm.bookmark(account, session, chatId)
            val previous = previousOrder
            previousOrder = order
            val liveTarget = pendingFollowId ?: order.firstOrNull()?.takeIf {
                chatId !in vm.reactingChats.value && ConversationScrollPolicy.shouldFollowNewHead(
                    mode == ScrollMode.FOLLOW_LATEST, currentPage.atLatest, previous, order)
            }
            if (jump == null && liveTarget == null) {
                if (mode == ScrollMode.PRESERVE_POSITION && !unresolvedBookmark && saved != null && saved.anchor !in order) {
                    val formerAlbum = rowFor(saved.anchor).takeIf { it in order }
                    val neighbor = formerAlbum ?: ConversationScrollPolicy.survivingAnchor(previous, order, saved.anchor)
                    val offset = if (formerAlbum != null) saved.offset else 0
                    if (neighbor != null) list.requestScrollToItem(order.indexOf(neighbor), offset)
                    val key = neighbor ?: list.layoutInfo.visibleItemsInfo.firstNotNullOfOrNull { it.key as? Long }
                    if (key != null) saveBookmark(key, if (neighbor != null) offset else list.firstVisibleItemScrollOffset, atBottom() && page.atLatest)
                }
                continue
            }

            // The repository publishes the arrival before Compose measures its row.
            // Keep the request until this exact ID belongs to the measured window.
            if (jump == null && liveTarget?.let(::rowFor) !in order) continue
            pendingFollowId = null
            requestedJump = null
            latestRequested = false
            motion = launch {
                try {
                    if (paused || userScrolling()) return@launch
                    val index = if (jump?.latestWindow != false) 0 else
                        jump.messageId?.let(::rowFor)?.let { currentIds.indexOf(it) }?.takeIf { it >= 0 } ?: return@launch
                    if (jump?.latestWindow == false) mode = ScrollMode.PRESERVE_POSITION
                    else if (jump != null) mode = ScrollMode.FOLLOW_LATEST
                    if (index == 0 && atBottom()) return@launch
                    programmatic = true
                    if (VectorMotionSpec.strength(appearance) == 0f) list.scrollToItem(index)
                    else {
                        val target = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index && it.key == currentIds.getOrNull(index) }
                        if (index == 0 && target != null && target.offset < 0) list.animateScrollBy(target.offset.toFloat(), ChatMotion.scroll(appearance))
                        else list.animateScrollToItem(index)
                    }
                    if (index == 0 && page.atLatest && atBottom()) {
                        mode = ScrollMode.FOLLOW_LATEST
                        pendingIds.clear()
                        control.pending = 0
                    }
                } finally {
                    if (paused && jump != null && requestedJump == null && !dragged) requestedJump = jump
                    programmatic = false
                }
            }
            motion?.join()
            motion = null
        }
    }
    return control
}

private data class Viewport(
    val order: List<Long>, val page: HistoryState, val coherent: Boolean, val anchor: Long?, val offset: Int,
    val distance: Int, val bottom: Boolean, val scrolling: Boolean, val programmatic: Boolean, val paused: Boolean, val restoring: Boolean,
)
