package com.vector.messenger.feature

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.vector.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal data class ConversationBookmark(val anchor: Long?, val offset: Int, val nearLatest: Boolean)
internal class ConversationScroll {
    var pending by mutableIntStateOf(0)
    var restoring by mutableStateOf(true)
    var away by mutableStateOf(false)
    var positionedIds by mutableStateOf<List<Long>>(emptyList())
    var latest: () -> Unit = {}
    var visible: (List<Long>) -> Unit = {}
}

/** Reverse layout: index zero is newest, and pixel offsets/known row heights determine distance.
 * Arrival.followLatest is sampled by the repository BEFORE insertion; post-insert indices never
 * decide whether an incoming message is allowed to move the reader.
 */
@Composable
internal fun rememberConversationScroll(chatId: Long, session: Long, list: LazyListState, vm: ChatsViewModel,
    messages: List<Message>, history: HistoryState, suspended: Boolean = false): ConversationScroll {
    val control = remember(chatId, session) { ConversationScroll() }
    val bookmark = remember(chatId, session) { vm.scrollBookmarks[session to chatId] }
    val heights = remember(chatId, session) { mutableMapOf<Long, Int>() }
    val threshold = with(LocalDensity.current) { 80.dp.toPx() }
    val headerPixels = with(LocalDensity.current) { com.vector.messenger.design.LocalConversationHeaderInset.current.toPx() }
    val scope = rememberCoroutineScope()
    val currentMessages by rememberUpdatedState(messages)
    val messageIds = remember(messages) { messages.map { it.id } }
    val currentMessageIds by rememberUpdatedState(messageIds)
    val currentOrder by rememberUpdatedState(remember(messages) { messages.asReversed() })
    val currentHistory by rememberUpdatedState(history)
    val appearance by rememberUpdatedState(LocalAppearance.current)
    val paused by rememberUpdatedState(suspended)
    val pendingIds = remember(chatId, session) { linkedSetOf<Long>() }
    var scrollJob by remember(chatId, session) { mutableStateOf<Job?>(null) }
    var scrollRequested by remember(chatId, session) { mutableStateOf(false) }
    var explicitRequest by remember(chatId, session) { mutableStateOf(false) }
    var requestedMessage by remember(chatId, session) { mutableStateOf<Long?>(null) }
    var resumeExplicit by remember(chatId, session) { mutableStateOf(false) }
    var near by remember(chatId, session) { mutableStateOf(bookmark?.nearLatest ?: true) }
    var following by remember(chatId, session) { mutableStateOf(bookmark?.nearLatest ?: true) }
    var unreadReleased by remember(chatId, session) { mutableStateOf(false) }
    fun protectedUnread() = (currentHistory.unreadMessageId != null && !unreadReleased) || pendingIds.isNotEmpty()
    fun mayFollow(outgoing: Boolean, wasFollowing: Boolean) = ConversationScrollPolicy.follow(outgoing,
        wasFollowing, protectedUnread(), control.restoring, list.isScrollInProgress, paused, currentHistory.atLatest)
    fun startLatest(explicit: Boolean, messageId: Long? = null) {
        if (paused) { if(explicit)resumeExplicit=true;return }
        if (!explicit && list.isScrollInProgress) return
        if (explicit) { unreadReleased = true; pendingIds.clear(); control.pending = 0; following = true }
        if (explicit && currentHistory.chatId == chatId && !currentHistory.atLatest) vm.latest(chatId)
        scrollRequested = true; explicitRequest = explicitRequest || explicit
        requestedMessage = messageId
    }
    control.latest = { startLatest(true) }
    control.visible = { ids ->
        if (pendingIds.removeAll(ids.toSet())) control.pending = pendingIds.size
        // A genuinely visible live bottom releases a stale opening unread marker.
        if (near && !control.restoring && currentHistory.atLatest && currentMessages.lastOrNull()?.id in ids) {
            unreadReleased = true; following = true
            vm.viewport(chatId, !paused && !list.isScrollInProgress && pendingIds.isEmpty(), list.isScrollInProgress)
        }
    }
    LaunchedEffect(suspended,chatId,session) {
        if(suspended) { scrollJob?.cancel();scrollRequested=false;explicitRequest=false }
        else if(resumeExplicit) {resumeExplicit=false;startLatest(true)}
        vm.viewport(chatId,!suspended && near && !protectedUnread() && currentHistory.atLatest && !control.restoring,false)
    }
    // Initial fresh chats are already index zero. On return restore by message ID, not an index
    // potentially shifted by newer messages. History loading remains bounded by the existing window.
    LaunchedEffect(chatId, session, messageIds, history.loading, history.hasMore, history.initializing, history.initialMessageId) {
        if (!control.restoring) return@LaunchedEffect
        if (messages.isEmpty() || (history.chatId != null && history.chatId != chatId) || history.initializing) return@LaunchedEffect
        val index = bookmark?.anchor?.let { anchor -> messages.asReversed().indexOfFirst { it.id == anchor } } ?: -1
        if (index >= 0) {
            list.scrollToItem(index, bookmark?.offset ?: 0)
            control.restoring = false
        } else if (bookmark?.anchor != null && !bookmark.nearLatest && messages.minOf { it.id } > bookmark.anchor && history.hasMore && messages.size < com.vector.core.messaging.SessionChatRepository.WINDOW) {
            if (!history.loading) vm.older(chatId)
        } else {
            val unreadIndex = history.initialMessageId?.let { id -> messages.asReversed().indexOfFirst { it.id == id } } ?: -1
            if (unreadIndex >= 0) {
                list.scrollToItem(unreadIndex)
                val layout = list.layoutInfo
                val row = layout.visibleItemsInfo.firstOrNull { it.key == history.initialMessageId }
                if (row != null) {
                    val offset = -(layout.viewportEndOffset - row.size - headerPixels.toInt()).coerceAtLeast(0)
                    list.scrollToItem(unreadIndex, offset)
                }
            } else list.scrollToItem(0)
            control.restoring = false
        }
    }
    LaunchedEffect(list, chatId, session, threshold) {
        snapshotFlow { Triple(list.layoutInfo, list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset, list.isScrollInProgress) }.collect { (layout, position, scrolling) ->
            layout.visibleItemsInfo.forEach { item -> (item.key as? Long)?.let { heights[it] = item.size } }
            while (heights.size > 160) heights.remove(heights.keys.first())
            val ordered = currentOrder
            var distance = position.second.toFloat()
            if (position.first > 0) {
                for (index in 0 until position.first) {
                    val height = ordered.getOrNull(index)?.id?.let { heights[it] }
                    if (height == null) { distance = Float.POSITIVE_INFINITY; break }
                    distance += height
                    if (distance > threshold) break
                }
            }
            near = position.first == 0 && position.second <= 1
            if (scrolling && scrollJob?.isActive != true) following = near
            val realLatest = near && currentHistory.atLatest
            control.away = !currentHistory.atLatest || (distance > threshold && !scrollRequested && scrollJob?.isActive != true)
            vm.viewport(chatId, realLatest && !protectedUnread() && !control.restoring && !paused, scrolling)
            if (realLatest && !protectedUnread() && !control.restoring && !paused) { pendingIds.clear(); control.pending = 0 }
            if (!control.restoring && ordered.isNotEmpty() && control.positionedIds == currentMessageIds) {
                val anchor = layout.visibleItemsInfo.firstOrNull { it.index == position.first }?.key as? Long
                if (anchor != null) {
                    vm.scrollBookmarks[session to chatId] = ConversationBookmark(anchor, position.second, realLatest)
                    while (vm.scrollBookmarks.size > 16) vm.scrollBookmarks.remove(vm.scrollBookmarks.keys.first())
                }
            }
        }
    }
    LaunchedEffect(chatId, session) {
        vm.arrivals.collect { arrival ->
            if (arrival.chatId != chatId || arrival.session != session) return@collect
            if (paused) {
                if (!arrival.outgoing && pendingIds.add(arrival.messageId)) control.pending=(control.pending+1).coerceAtMost(Int.MAX_VALUE-1)
                while(pendingIds.size>1200)pendingIds.remove(pendingIds.first())
            }
            else if (mayFollow(arrival.outgoing, arrival.followLatest || (arrival.localSend && following))) startLatest(false, arrival.messageId)
            else if (!arrival.outgoing && pendingIds.add(arrival.messageId)) {
                control.pending = (control.pending + 1).coerceAtMost(Int.MAX_VALUE - 1)
                while (pendingIds.size > 1200) pendingIds.remove(pendingIds.first())
            }
        }
    }
    LaunchedEffect(chatId, session, vm) { vm.submitted.collect { if (it == chatId && mayFollow(true, following)) startLatest(false) } }
    // LazyColumn keeps stable keys during insertion. Also restore a surviving neighboring key
    // if a pending ID is replaced/deleted, without interpreting the update as live navigation.
    var previousIds by remember(chatId, session) { mutableStateOf<List<Long>>(emptyList()) }
    LaunchedEffect(messageIds, control.restoring) {
        val old = previousIds; previousIds = messageIds
        if (control.restoring) return@LaunchedEffect
        val saved = vm.scrollBookmarks[session to chatId] ?: list.layoutInfo.visibleItemsInfo
            .firstOrNull { it.key in old }?.let { ConversationBookmark(it.key as? Long, list.firstVisibleItemScrollOffset, near) }
        if (!scrollRequested && scrollJob?.isActive != true && !list.isScrollInProgress && old.isNotEmpty()) {
            val anchor = ConversationScrollPolicy.survivingAnchor(old.asReversed(), messageIds.asReversed(), saved?.anchor)
            val index = anchor?.let { messageIds.asReversed().indexOf(it) } ?: -1
            if (index >= 0) list.requestScrollToItem(index, saved?.offset ?: 0)
        }
        // Do not map the previous layout's indices onto the next message window for receipts.
        withFrameNanos { }; withFrameNanos { }
        control.positionedIds = messageIds
        // Establish the opening anchor even if the user never scrolls. A snapshotFlow
        // over layout alone need not emit again after restoration has settled.
        val anchor = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == list.firstVisibleItemIndex }?.key as? Long
        if (anchor != null && anchor in messageIds) {
            vm.scrollBookmarks[session to chatId] = ConversationBookmark(anchor, list.firstVisibleItemScrollOffset,
                list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset <= 1 && currentHistory.atLatest)
        }
    }
    // One cancellable scroll for coalesced arrivals. Property-only updates never set this flag.
    LaunchedEffect(scrollRequested, requestedMessage, messages.firstOrNull()?.id, messages.lastOrNull()?.id, history.loading) {
        if (paused || !scrollRequested || messages.isEmpty() || control.restoring || history.chatId == chatId && !history.atLatest) return@LaunchedEffect
        if (requestedMessage != null && messages.none { it.id == requestedMessage }) return@LaunchedEffect
        val explicit = explicitRequest
        scrollRequested = false; explicitRequest = false
        if (!explicit && list.isScrollInProgress) return@LaunchedEffect
        scrollJob?.cancel()
        scrollJob = scope.launch {
            try {
                // Arrival events precede LazyColumn measurement. Wait for the inserted row,
                // rather than mistaking the previous layout's index zero for the new bottom.
                withFrameNanos { }; withFrameNanos { }
                if (list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0) return@launch
                if (com.vector.messenger.design.VectorMotionSpec.strength(appearance) == 0f) list.scrollToItem(0)
                else if (list.firstVisibleItemIndex > 8) list.animateScrollToItem(0)
                else {
                    val ordered = currentOrder
                    var distance = list.firstVisibleItemScrollOffset.toFloat()
                    var known = true
                    for (index in 0 until list.firstVisibleItemIndex) {
                        val height = ordered.getOrNull(index)?.id?.let { heights[it] }
                        if (height == null) { known = false; break }
                        distance += height
                    }
                    if (known) {
                        list.animateScrollBy(-distance, com.vector.messenger.design.ChatMotion.scroll(appearance))
                        // Settle any residual layout change without a final visible snap.
                        list.animateScrollToItem(0)
                    } else list.animateScrollToItem(0)
                }
                pendingIds.clear(); control.pending = 0
            } catch (cancelled: CancellationException) { throw cancelled }
        }
    }
    DisposableEffect(chatId, session) { onDispose { scrollJob?.cancel() } }
    return control
}
