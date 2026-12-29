package com.vector.core.messaging

import com.vector.core.*
import com.vector.core.auth.*
import com.vector.core.ghost.ReadReportOrigin
import com.vector.core.profile.ProfileConnection
import com.vector.core.provider.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** One source per authorization session. All reducers run on the injected Main scope. */
class SessionChatRepository(
    authentication: AuthenticationRepository, private val client: TelegramMessagingClient,
    private val demo: ChatRepository, private val scope: CoroutineScope,
    private val diagnostic: (SessionEvent) -> Unit = {},
) : ChatRepository {
    private val chatState = MutableStateFlow(demo.chats.value)
    private val messageState = MutableStateFlow(demo.messages.value)
    private val statusState = MutableStateFlow(ChatStatus())
    private val historyState = MutableStateFlow(HistoryState())
    private val reactionErrorState = MutableStateFlow<String?>(null)
    private val reactingChatsState = MutableStateFlow<Set<Long>>(emptySet())
    override val reactingChats = reactingChatsState.asStateFlow()
    override val reactionError = reactionErrorState.asStateFlow()
    override val chats = chatState.asStateFlow()
    override val messages = messageState.asStateFlow()
    override val status = statusState.asStateFlow()
    override val history = historyState.asStateFlow()
    private val arrivalEvents = MutableSharedFlow<MessageArrival>(extraBufferCapacity = 128)
    override val arrivals = arrivalEvents.asSharedFlow()
    private val outgoingEvents = MutableSharedFlow<Message>(extraBufferCapacity = 64)
    override val outgoingUpdates = outgoingEvents.asSharedFlow()
    private val feedbackEvents = MutableSharedFlow<ChatFeedback>(extraBufferCapacity = 64)
    override val feedback = feedbackEvents.asSharedFlow()
    private var confirmationSequence = 0L
    private fun feedback(message: Message, kind: ChatFeedbackKind) {
        feedbackEvents.tryEmit(ChatFeedback(epoch, message.chatId, "${kind.name}:${message.id}", kind, message.date))
    }
    private fun confirmation(chat: Long) {
        feedbackEvents.tryEmit(ChatFeedback(epoch, chat, "confirmation:${++confirmationSequence}", ChatFeedbackKind.Confirmation))
    }
    private fun accepted(message: Message) {
        if (message.delivery != Delivery.Failed) feedback(message, ChatFeedbackKind.Accepted)
    }
    private val seenArrivals = linkedSetOf<Long>()
    private var viewportNearLatest = true
    private var viewportScrolling = false
    override fun reportViewport(chatId: Long, nearLatest: Boolean, scrolling: Boolean) {
        if (active == chatId) { viewportNearLatest = nearLatest; viewportScrolling = scrolling }
    }
    private val records = mutableMapOf<Long, TelegramChat>()
    private data class ChatProjection(val source: TelegramChat, val rule: ChatUpdate.Access?, val position: ChatPosition, val value: Chat)
    private val projections = mutableMapOf<Long, ChatProjection>()
    private val access = mutableMapOf<Pair<Long, Boolean>, ChatUpdate.Access>()
    private var orderDirty = true
    private var ordered = emptyList<Pair<Long, ChatPosition>>()
    private val window = java.util.TreeMap<Long, Message>()
    private val versions = mutableMapOf<Long, Long>()
    private val replaced = linkedSetOf<Long>()
    private var revision = 0L
    private var sessionScope: CoroutineScope? = null
    private var publish: Job? = null
    private var historyJob: Job? = null
    private var automaticReadJob: Job? = null
    private var historyGeneration = 0L
    private val listJobs = mutableMapOf<Boolean, Job>()
    private val avatarRequests = mutableSetOf<Int>()
    private val visibleReads = mutableSetOf<Long>()
    private val withheldViewportReads = mutableSetOf<Long>()
    private var viewportPolicyRevision = 0L
    private var currentViewportReads: List<Long> = emptyList()
    private val pendingSendReceipts = mutableMapOf<Pair<Long, Long>, Long>()
    private val interactionReads = mutableMapOf<Long, Long>()
    private val interactionInFlight = mutableSetOf<Long>()
    private val sends = mutableSetOf<Long>()
    private val retries = mutableSetOf<Long>()
    private val reactionRequests = mutableSetOf<Pair<Long, Long>>()
    private val photoCancellations = mutableSetOf<Pair<Long, Long>>()
    private val deleting = mutableSetOf<Long>()
    private var active: Long? = null
    private var retainedChat: Long? = null
    private var atLatest = true
    private var live = false
    private var epoch = 0L

    init {
        scope.launch {
            authentication.state.map { it.step == AuthStep.Ready }.distinctUntilChanged().collectLatest { ready ->
                epoch++; live = ready; active = null; retainedChat = null; atLatest = true; seenArrivals.clear(); viewportNearLatest = true; viewportScrolling = false; historyGeneration++
                records.clear(); projections.clear(); access.clear(); window.clear(); versions.clear(); replaced.clear(); visibleReads.clear(); reactionRequests.clear(); reactionErrorState.value = null
                pendingSendReceipts.clear(); interactionReads.clear(); interactionInFlight.clear(); currentViewportReads = emptyList()
                withheldViewportReads.clear()
                reactingChatsState.value = emptySet()
                orderDirty = true; ordered = emptyList()
                sends.clear(); retries.clear(); photoCancellations.clear(); deleting.clear(); avatarRequests.clear(); listJobs.clear(); publish = null; historyJob = null
                messageState.value = if (ready) emptyList() else demo.messages.value
                chatState.value = if (ready) emptyList() else demo.chats.value
                historyState.value = HistoryState()
                statusState.value = ChatStatus(live = ready, session = epoch, mainMore = ready, archiveMore = ready, connection = client.connection.value)
                coroutineScope {
                    sessionScope = this
                    try {
                        if (!ready) {
                            launch { demo.chats.collect { chatState.value = it } }
                            launch { demo.messages.collect { messageState.value = it } }
                            awaitCancellation()
                        } else {
                            launch(start = CoroutineStart.UNDISPATCHED) { client.updates.collect(::reduce) }
                            launch { client.readPolicyChanges.collect {
                                viewportPolicyRevision++
                                withheldViewportReads.clear()
                                active?.let { chat -> viewMessages(chat, currentViewportReads) }
                            } }
                            launch { client.connection.collect { connection ->
                                if (connection != ProfileConnection.Ready) pendingSendReceipts.clear()
                                statusState.update { it.copy(connection = connection) }
                            } }
                            loadMoreChats(false); loadMoreChats(true)
                            awaitCancellation()
                        }
                    } finally {
                        automaticReadJob = null
                        sessionScope = null
                    }
                }
            }
        }
    }

    private fun scheduleChats() {
        if (publish?.isActive == true) return
        publish = sessionScope?.launch {
            yield() // Coalesce a receive burst without a timer or periodic refresh.
            if (orderDirty) {
                ordered = records.values.mapNotNull { record ->
                    val position = record.positions.firstOrNull { !it.archived && it.order != 0L }
                        ?: record.positions.firstOrNull { it.archived && it.order != 0L } ?: return@mapNotNull null
                    record.chat.id to position
                }.sortedWith(compareByDescending<Pair<Long, ChatPosition>> { it.second.order }.thenByDescending { it.first })
                orderDirty = false
            }
            val wasEmpty = chatState.value.isEmpty()
            chatState.value = ordered.mapNotNull { (id, position) -> records[id]?.let {
                val rule = access[it.peerId to it.supergroup]
                val previous = projections[id]
                if (previous != null && previous.source === it && previous.rule == rule && previous.position == position) previous.value
                else {
                    val chat = projected(it)
                    val value = if (chat.archived == position.archived && chat.pinned == position.pinned && chat.order == position.order) chat
                        else chat.copy(archived = position.archived, pinned = position.pinned, order = position.order)
                    projections[id] = ChatProjection(it, rule, position, value)
                    value
                }
            } }
            if (wasEmpty && chatState.value.isNotEmpty()) diagnostic(SessionEvent.CachedChatsAvailable)
        }
    }
    private fun projected(record: TelegramChat): Chat {
        val rule = access[record.peerId to record.supergroup]
        return if (rule?.restricted == true) record.chat.copy(preview = "Content unavailable", canSend = false, canSendPhotos = false, canSendDocuments = false, protectedContent = true, photo = null,
            draft = null, previewThumbnail = null, previewEmoji = emptyList())
        else {
            val chat = record.chat
            val canSend = rule?.canSendOverride ?: chat.canSend
            val canSendPhotos = rule?.canSendPhotosOverride ?: chat.canSendPhotos
            if (chat.canSend == canSend && chat.canSendPhotos == canSendPhotos) chat
            else chat.copy(canSend = canSend, canSendPhotos = canSendPhotos)
        }
    }
    private fun change(id: Long, transform: (TelegramChat) -> TelegramChat) {
        val old = records[id] ?: return
        val next = transform(old)
        if (next != old) { if (next.positions != old.positions) orderDirty = true; records[id] = next; scheduleChats() }
    }
    private fun normalize(message: Message): Message {
        val read = records[message.chatId]?.lastReadOutbox ?: 0
        return if (message.outgoing && message.delivery == Delivery.Sent && message.id <= read) message.copy(delivery = Delivery.Read) else message
    }
    private fun put(message: Message, event: Boolean = true) {
        if (message.chatId != retainedChat || message.id in replaced) return
        // Once newer pages have been evicted, don't stitch distant live messages onto old history.
        // The explicit Latest action restores a contiguous newest window from TDLib.
        val newNewest = message.id !in window && message.id > (window.lastEntry()?.key ?: 0)
        if (event && newNewest && !viewportNearLatest && window.size >= WINDOW) {
            atLatest = false
            historyState.update { it.copy(atLatest = false) }
        }
        // While the opening page is in flight, retain update overlays in this same
        // bounded window so a stale fetched snapshot cannot erase edits/deletions.
        if (event && !atLatest && newNewest && !history.value.initializing) return
        val record = records[message.chatId]
        if (record != null && access[record.peerId to record.supergroup]?.restricted == true) return
        if (event) { revision++; versions[message.id] = revision }
        window[message.id] = normalize(message).let { it.copy(senderName = access[it.senderId to false]?.displayName ?: it.senderName) }
    }
    private fun publishMessages(older: Boolean = false, newer: Boolean = false) {
        // Keep IDs ordered at insertion so updates can publish without sorting the whole window.
        if (older && window.size > WINDOW) atLatest = false
        val preserveOlder = !newer && (older || !atLatest)
        while (window.size > WINDOW) {
            if (preserveOlder) window.pollLastEntry() else window.pollFirstEntry()
        }
        val bounded = window.values.toList()
        historyState.update { it.copy(atLatest = atLatest) }
        visibleReads.retainAll(window.keys)
        withheldViewportReads.retainAll(window.keys)
        if (versions.size > WINDOW * 3) versions.keys.retainAll(window.keys)
        val wasEmpty = messageState.value.isEmpty()
        messageState.value = bounded
        if (wasEmpty && bounded.isNotEmpty()) diagnostic(SessionEvent.CachedMessagesAvailable)
    }
    private fun reduce(update: ChatUpdate) {
        if (!live) return
        when (update) {
            is ChatUpdate.Snapshot -> { records[update.value.chat.id] = update.value; orderDirty = true; scheduleChats() }
            is ChatUpdate.Position -> change(update.id) { it.copy(positions = it.positions.filterNot { p -> p.archived == update.value.archived } + update.value) }
            is ChatUpdate.Positions -> change(update.id) { it.copy(positions = update.values) }
            is ChatUpdate.Draft -> change(update.id) { it.copy(chat = it.chat.copy(draft = update.text), positions = update.positions) }
            is ChatUpdate.Preview -> change(update.id) { it.copy(chat = it.chat.copy(preview = update.text, time = update.time,
                lastActivityEpochSeconds = update.date, previewThumbnail = update.thumbnail, previewEmoji = update.emoji),
                lastMessageId = update.lastId, positions = update.positions, lastRestricted = update.restricted) }
            is ChatUpdate.Title -> change(update.id) { it.copy(chat = it.chat.copy(title = update.title)) }
            is ChatUpdate.Photo -> change(update.id) { it.copy(chat = it.chat.copy(photo = update.photo)) }
            is ChatUpdate.Unread -> change(update.id) { it.copy(chat = it.chat.copy(unread = update.count), lastReadInbox = update.lastReadInbox) }
            is ChatUpdate.Permissions -> change(update.id) { it.copy(chat = it.chat.copy(canSend = update.canSend, canSendPhotos = update.canSendPhotos, canSendDocuments = update.canSendDocuments)) }
            is ChatUpdate.Protection -> change(update.id) { it.copy(chat = it.chat.copy(protectedContent = update.protected)) }
            is ChatUpdate.ReadOutbox -> {
                change(update.id) { it.copy(lastReadOutbox = update.lastId) }
                if (retainedChat == update.id) { window.replaceAll { _, message -> normalize(message) }; publishMessages() }
            }
            is ChatUpdate.Upsert -> {
                update.oldId?.let { old ->
                    val target = pendingSendReceipts.remove(update.message.chatId to old)
                    if (target != null && update.message.delivery in listOf(Delivery.Sent, Delivery.Read))
                        reportInteraction(update.message.chatId, target, ReadReportOrigin.AfterSending)
                }
                if (update.message.outgoing) outgoingEvents.tryEmit(update.message)
                if (retainedChat == update.message.chatId) {
                val fresh = active == update.message.chatId && update.isNew && update.message.id !in seenArrivals && update.message.id !in window
                val follow = viewportNearLatest && !viewportScrolling && atLatest
                update.oldId?.takeIf { it != update.message.id }?.let { old ->
                    replaced += old; if (replaced.size > WINDOW * 3) replaced.remove(replaced.first())
                    window.remove(old)
                }
                put(update.message); publishMessages()
                if (update.isNew) diagnostic(SessionEvent.FreshMessagesApplied)
                if (update.message.delivery == Delivery.Failed) feedback(update.message, ChatFeedbackKind.Failed)
                if (fresh) {
                    if (!update.message.outgoing && !update.message.isService && client.connection.value == com.vector.core.profile.ProfileConnection.Ready)
                        feedback(update.message, ChatFeedbackKind.Incoming)
                    seenArrivals += update.message.id
                    while (seenArrivals.size > WINDOW * 3) seenArrivals.remove(seenArrivals.first())
                    arrivalEvents.tryEmit(MessageArrival(epoch, update.message.chatId, update.message.id, update.message.outgoing, follow))
                }
            }
            }
            is ChatUpdate.Content -> {
                if (records[update.chatId]?.let { it.lastMessageId == update.messageId && !it.lastRestricted } == true)
                    change(update.chatId) { it.copy(chat = it.chat.copy(preview = update.text.ifEmpty {
                        when (update.media?.kind) {
                            com.vector.core.media.MediaKind.Photo -> "Photo"
                            com.vector.core.media.MediaKind.Document -> update.media.name
                            else -> ""
                        }
                    })) }
                if (retainedChat == update.chatId) {
                    revision++; versions[update.messageId] = revision
                    window[update.messageId]?.takeUnless { it.restricted || it.localCopy }?.let { window[update.messageId] = it.copy(text = update.text, media = update.media, customEmoji = update.customEmoji, providerContentType = update.providerContentType ?: it.providerContentType, formattedText = update.formattedText, linkPreview = update.linkPreview, poll = update.poll,
                        captionAboveMedia = update.captionAboveMedia) }; publishMessages()
                }
            }
            is ChatUpdate.Edited -> if (retainedChat == update.chatId) {
                revision++; versions[update.messageId] = revision
                window[update.messageId]?.takeUnless { it.restricted || it.localCopy }?.let { window[update.messageId] = it.copy(editedAtEpochSeconds = update.date) }
                publishMessages()
            }
            is ChatUpdate.Reactions -> if (retainedChat == update.chatId) {
                revision++; versions[update.messageId] = revision
                window[update.messageId]?.takeUnless { it.restricted || it.localCopy }?.let { message ->
                    val post = message.channelPost?.let { update.channelPost?.copy(pinned = it.pinned) ?: it }
                    window[update.messageId] = message.copy(reactions = update.reactions, channelPost = post)
                }
                publishMessages()
            }
            is ChatUpdate.PinnedMessage -> if (retainedChat == update.chatId) {
                val message = window[update.messageId]
                val post = message?.channelPost
                if (post != null && !message.localCopy) {
                    revision++; versions[message.id] = revision
                    window[message.id] = message.copy(channelPost = post.copy(pinned = update.pinned))
                    publishMessages()
                }
            }
            is ChatUpdate.Deleted -> if (retainedChat == update.chatId) {
                val low = window.firstEntry()?.key ?: 0L; val high = window.lastEntry()?.key ?: Long.MAX_VALUE
                val visible = window.keys.toSet()
                update.ids.forEach { id -> revision++; versions[id] = revision; window.remove(id) }
                update.preserved.filter { it.id in visible || it.id in low..high || (atLatest && it.id > high) }.forEach { put(it,event=false) }
                if (history.value.unreadMessageId in update.ids) historyState.update { it.copy(unreadMessageId=null, initialUnreadCount=0) }
                publishMessages()
            }
            is ChatUpdate.LocalCopiesChanged -> retainedChat?.takeIf { update.chatId == null || update.chatId == it }?.let { chat ->
                val generation = historyGeneration; val startedAt = revision; val low = window.firstEntry()?.key ?: 0L; val high = window.lastEntry()?.key ?: Long.MAX_VALUE
                sessionScope?.launch {
                    try {
                        val local = client.preserved(chat,low,high,WINDOW)
                        if (generation != historyGeneration || retainedChat != chat) return@launch
                        window.entries.removeAll { it.value.localCopy && (versions[it.key] ?: 0) <= startedAt }
                        local.filter { (versions[it.id] ?: 0) <= startedAt }.forEach { put(it,event=false) }; publishMessages()
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* Existing visible content remains; no Telegram operation is attempted. */ }
                }
            }
            is ChatUpdate.File -> {
                records.values.filter { it.chat.photo?.fileId == update.photo.fileId && it.chat.photo != update.photo }.map { it.chat.id }.forEach { id ->
                    change(id) { it.copy(chat = it.chat.copy(photo = update.photo)) }
                }
            }
            is ChatUpdate.Access -> {
                access[update.peerId to update.supergroup] = update
                if (records.values.any { it.peerId == update.peerId && it.supergroup == update.supergroup }) scheduleChats()
                if (!update.supergroup && update.displayName != null) {
                    window.replaceAll { _, message -> if (message.senderId == update.peerId) message.copy(senderName = update.displayName) else message }
                    publishMessages()
                }
                val current = retainedChat?.let(records::get)
                if (update.restricted && current?.peerId == update.peerId && current.supergroup == update.supergroup) {
                    historyJob?.cancel(); historyGeneration++; window.clear(); messageState.value = emptyList()
                    historyState.value = HistoryState(active, hasMore = false, error = "Content unavailable in this client.")
                }
            }
        }
    }
    override fun loadMoreChats(archived: Boolean) {
        if (!live || listJobs[archived]?.isActive == true) return
        if (!(if (archived) status.value.archiveMore else status.value.mainMore)) return
        listJobs[archived] = sessionScope?.launch(start = CoroutineStart.LAZY) {
            statusState.update { it.copy(loading = true, error = null) }
            try {
                val more = client.loadChats(archived, 100)
                ensureActive()
                statusState.update { if (archived) it.copy(archiveMore = more) else it.copy(mainMore = more) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { statusState.update { it.copy(error = "Unable to load Telegram chats. Check your connection and retry.") } }
            finally { statusState.update { it.copy(loading = listJobs.any { (key, job) -> key != archived && job.isActive }) } }
        } ?: return
        listJobs[archived]?.start()
    }
    override fun openConversation(chatId: Long) = openConversation(chatId, latest = false)

    private fun openConversation(chatId: Long, latest: Boolean) {
        if (!live || active == chatId) return
        val restore = retainedChat == chatId
        val old = active; active = chatId; retainedChat = chatId
        currentViewportReads = emptyList()
        automaticReadJob?.cancel()
        automaticReadJob = sessionScope?.coroutineContext?.get(Job)?.let { SupervisorJob(it) }
        if (!restore) { atLatest = true; viewportNearLatest = true; viewportScrolling = false; seenArrivals.clear() }
        historyGeneration++; historyJob?.cancel()
        if (!restore) {
            window.clear(); versions.clear(); replaced.clear(); visibleReads.clear(); withheldViewportReads.clear(); messageState.value = emptyList()
            historyState.value = HistoryState(chatId, loading = true, initializing = true)
        } else {
            historyState.update { it.copy(loading = false, initialMessageId = null, unreadMessageId = null, initialUnreadCount = 0) }
            if (window.isNotEmpty()) diagnostic(SessionEvent.CachedMessagesAvailable)
        }
        sessionScope?.launch {
            try {
                old?.let { client.closeChat(it) }
                if (active == chatId) client.openChat(chatId)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {}
        }
        sessionScope?.launch {
            try {
                val allowed = client.photoPermission(chatId)
                val documents = client.photoPermission(chatId, true)
                ensureActive()
                if (active == chatId) change(chatId) { it.copy(chat = it.chat.copy(canSendPhotos = allowed, canSendDocuments = documents)) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Keep the last confirmed permission; TDLib rechecks on send. */ }
        }
        val hasUnread = (records[chatId]?.chat?.unread ?: 0) > 0
        if (window.isEmpty() || hasUnread || latest || history.value.initializing) {
            loadInitial(chatId, latest, replaceWindow = restore)
        }
    }
    override fun closeConversation(chatId: Long) {
        if (!live || active != chatId) return
        active = null; historyGeneration++; historyJob?.cancel(); historyJob = null
        automaticReadJob?.cancel()
        automaticReadJob = null
        // Stop visibility/read reporting, not the bounded same-account message cache.
        historyState.update { it.copy(loading = false, initialMessageId = null, unreadMessageId = null, initialUnreadCount = 0) }
        sessionScope?.launch { try { client.closeChat(chatId) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {} }
    }
    /** Await the existing job, never fetch a second page or cache. Cancellation of this
     * observer does not take ownership of the session job; explicit Close still cancels it. */
    override suspend fun historyOperation(chatId: Long, command: HistoryCommand, loading: suspend () -> Unit): RepositoryHistoryResult {
        val session = epoch
        fun result(stage: CoreHistoryStage, error: ProviderError? = null): RepositoryHistoryResult {
            val same = retainedChat == chatId && session == epoch
            return RepositoryHistoryResult(stage, history.value.takeIf { same && it.chatId == chatId } ?: HistoryState(chatId),
                window.firstEntry()?.key.takeIf { same }, window.lastEntry()?.key.takeIf { same }, error)
        }
        if (!live) return result(CoreHistoryStage.Failed, ProviderError.AuthenticationRequired)
        if (command == HistoryCommand.Close) { closeConversation(chatId); return result(CoreHistoryStage.Canceled) }
        if (command in listOf(HistoryCommand.Older, HistoryCommand.Newer) && active != chatId)
            return result(CoreHistoryStage.Failed, ProviderError.ChatNotFound)
        if (command in listOf(HistoryCommand.Older, HistoryCommand.Newer) && historyJob?.isActive == true)
            return result(CoreHistoryStage.Failed, ProviderError.Busy)
        if ((command == HistoryCommand.Older && !history.value.hasMore) || (command == HistoryCommand.Newer && !history.value.hasNewer))
            return result(CoreHistoryStage.Boundary)
        when (command) {
            HistoryCommand.Open -> openConversation(chatId)
            HistoryCommand.Older -> loadOlder(chatId)
            HistoryCommand.Newer -> loadNewer(chatId)
            HistoryCommand.Latest -> latest(chatId)
            HistoryCommand.Close -> Unit
        }
        val job = historyJob
        if (job?.isActive == true) { loading(); job.join() }
        currentCoroutineContext().ensureActive()
        if (session != epoch || active != chatId || historyJob !== job)
            return result(CoreHistoryStage.Canceled)
        if (history.value.error != null) return result(CoreHistoryStage.Failed, history.value.errorCode ?: ProviderError.ProviderFailure)
        if (job?.isCancelled == true) return result(CoreHistoryStage.Canceled)
        val boundary = when (command) {
            HistoryCommand.Older -> !history.value.hasMore
            HistoryCommand.Newer -> !history.value.hasNewer
            else -> window.isEmpty()
        }
        return result(if (boundary) CoreHistoryStage.Boundary else CoreHistoryStage.PageLoaded)
    }
    private fun forwardSelection(chatId: Long, ids: List<Long>): Boolean = live && retainedChat == chatId &&
        ids.size in 1..100 && ids.distinct().size == ids.size && records[chatId]?.chat?.protectedContent != true &&
        ids.all { id -> window[id]?.let { it.chatId == chatId && !it.localCopy && !it.restricted &&
            it.delivery in listOf(Delivery.Received, Delivery.Sent, Delivery.Read) } == true }
    override suspend fun canForward(chatId: Long, ids: List<Long>): CoreResult<Boolean> {
        if (!forwardSelection(chatId, ids)) return CoreResult.Failure(ProviderError.PermissionDenied)
        val session = epoch
        return try {
            val allowed = client.canForward(chatId, ids)
            if (session != epoch || !forwardSelection(chatId, ids)) CoreResult.Failure(ProviderError.AccountUnavailable)
            else CoreResult.Success(allowed)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { CoreResult.Failure((failure as? MessagingException)?.error ?: ProviderError.ProviderFailure) }
    }
    override suspend fun forwardMessages(from: Long, ids: List<Long>, destination: Long): SendResult {
        if (!forwardSelection(from, ids)) return SendResult.Forbidden
        if (!sends.add(destination)) return SendResult.Rejected(ProviderError.Busy)
        val session = epoch
        return try {
            val sent = client.forwardMessages(from, ids.sorted(), destination)
            currentCoroutineContext().ensureActive()
            if (session != epoch || !live) return SendResult.Uncertain
            sent.forEach { put(it); outgoingEvents.tryEmit(it) }; publishMessages()
            sent.firstOrNull()?.let(::accepted)
            if (sent.size != ids.size || sent.any { it.delivery == Delivery.Failed }) SendResult.Uncertain else SendResult.Sent
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { messagingSendFailure(failure) }
        finally { if (session == epoch) sends.remove(destination) }
    }
    private fun loadInitial(chatId: Long, latest: Boolean, replaceWindow: Boolean = false) {
        if (records[chatId]?.let { access[it.peerId to it.supergroup]?.restricted } == true) {
            historyState.value = HistoryState(chatId, hasMore = false, error = "Content unavailable in this client.")
            return
        }
        val generation = historyGeneration
        val startedAt=revision
        atLatest = false; viewportNearLatest = false
        historyState.value = HistoryState(chatId, loading = true, initializing = true, atLatest = false)
        historyJob = sessionScope?.launch {
            try {
                val record = try { client.chat(chatId) ?: records[chatId] }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { records[chatId] }
                ensureActive(); if (generation != historyGeneration || active != chatId) return@launch
                val unread = if (latest) 0 else record?.chat?.unread ?: 0
                val boundary = record?.lastReadInbox ?: 0L
                val opening = linkedMapOf<Long, Message>()
                var target: Long? = null
                if (unread > 0) {
                    // TDLib history ordering is per-chat decreasing message_id. Resolve the
                    // nearest incoming message AFTER the read boundary through the native API,
                    // including when that boundary was deleted. Zero means all unread;
                    // 1 is a lower-bound history anchor, never an assumed existing message.
                    var cursor = boundary.coerceAtLeast(1L)
                    for (attempt in 0 until 3) {
                        val page = client.historyAround(chatId, cursor, PAGE - 1, PAGE)
                        ensureActive(); if (generation != historyGeneration) return@launch
                        page.forEach { opening[it.id] = it }
                        target = opening.values.sortedBy { it.id }.firstOrNull { !it.outgoing && !it.localCopy && it.id > boundary }?.id
                        if (target != null) break
                        val next = page.maxOfOrNull { it.id } ?: cursor
                        if (next <= cursor && attempt > 0) break
                        cursor = maxOf(cursor, next)
                    }
                    target?.let { id -> client.history(chatId, id, 12).forEach { opening[it.id] = it } }
                }
                if (opening.isEmpty()) client.history(chatId, 0, PAGE).forEach { opening[it.id] = it }
                ensureActive(); if (generation != historyGeneration || active != chatId) return@launch
                atLatest = unread == 0 || (opening.isEmpty() && (record?.lastMessageId ?: 0L) == 0L) ||
                    (record?.lastMessageId ?: 0L).let { it > 0 && opening.containsKey(it) }
                // Do not stitch distant live arrivals onto an older unread page. Only
                // overlays for IDs present in that page participate in its publication.
                if (!atLatest || replaceWindow) {
                    if (latest) {
                        // Local accepts and live arrivals can land after the fetch started.
                        val newestFetched = opening.keys.maxOrNull() ?: 0L
                        window.keys.removeAll { it !in opening && (it <= newestFetched || (versions[it] ?: 0) <= startedAt) }
                    } else window.keys.retainAll(opening.keys)
                }
                // A fetched page may predate a deletion/content update delivered while awaiting it.
                opening.values.forEach {if((versions[it.id] ?: 0)<=startedAt)put(it,event=false)}
                publishMessages()
                historyState.value = HistoryState(chatId, hasMore = opening.isNotEmpty(), atLatest = atLatest,
                    initialMessageId = target ?: if (unread > 0) opening.keys.minOrNull() else null,
                    unreadMessageId = target, initialUnreadCount = if (target != null) unread else 0, hasNewer = !atLatest)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (generation == historyGeneration) historyState.value = HistoryState(chatId,
                    error = "Unable to load the opening position. Tap to retry.", initializing = false, atLatest = false, errorCode = (failure as? MessagingException)?.error ?: ProviderError.ProviderFailure)
            }
        }
    }
    override fun loadNewer(chatId: Long) {
        if (!live || active != chatId || historyJob?.isActive == true || !history.value.hasNewer || history.value.initializing) return
        val from = window.lastEntry()?.key ?: return
        val generation = historyGeneration
        val startedAt = revision
        historyJob = sessionScope?.launch {
            historyState.update { it.copy(loading = true, error = null) }
            try {
                var page = emptyList<Message>()
                for (attempt in 0 until 3) {
                    page = client.historyAround(chatId, from, PAGE - 1, PAGE).filter { it.id > from }
                    ensureActive(); if (generation != historyGeneration) return@launch
                    if (page.isNotEmpty() || records[chatId]?.lastMessageId == from) break
                }
                if (page.isEmpty() && records[chatId]?.lastMessageId?.let { it > from } == true) {
                    historyState.update { it.copy(loading = false, error = "Unable to load newer messages. Tap to retry.") }
                    return@launch
                }
                page.forEach { if ((versions[it.id] ?: 0) <= startedAt) put(it, event = false) }
                atLatest = page.isEmpty() || records[chatId]?.lastMessageId?.let { it in window } == true
                publishMessages(newer = true)
                historyState.update { it.copy(loading = false, hasMore = true, hasNewer = !atLatest, atLatest = atLatest) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { if (generation == historyGeneration) historyState.update { it.copy(loading = false, error = "Unable to load newer messages. Tap to retry.", errorCode = (failure as? MessagingException)?.error ?: ProviderError.ProviderFailure) } }
        }
    }

    override fun loadAnchor(chatId: Long, messageId: Long) {
        if (!live || active != chatId || historyJob?.isActive == true || messageId in window) return
        val generation = historyGeneration
        val revisionAtStart = revision
        val latestId = records[chatId]?.lastMessageId?.takeIf { it > 0 } ?: window.lastEntry()?.key
        historyJob = sessionScope?.launch {
            historyState.update { it.copy(loading = true) }
            try {
                val page = client.historyAround(chatId, messageId, PAGE / 2, PAGE)
                ensureActive()
                if (active != chatId || generation != historyGeneration) return@launch
                if (page.none { it.id == messageId } || (versions[messageId] ?: 0) > revisionAtStart) return@launch
                window.clear()
                atLatest = page.any { it.id == latestId }
                page.forEach { if ((versions[it.id] ?: 0) <= revisionAtStart) put(it, event = false) }
                publishMessages()
                historyState.update { it.copy(hasMore = true, hasNewer = !atLatest, atLatest = atLatest) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep the readable opening window if a saved anchor is unavailable.
            } finally {
                if (active == chatId && generation == historyGeneration) historyState.update { it.copy(loading = false) }
            }
        }
    }

    override fun loadOlder(chatId: Long) {
        if (!live || active != chatId || historyJob?.isActive == true || !history.value.hasMore) return
        if (window.isEmpty()) { loadInitial(chatId, latest = false); return }
        if (records[chatId]?.let { access[it.peerId to it.supergroup]?.restricted } == true) {
            historyState.value = HistoryState(chatId, hasMore = false, error = "Content unavailable in this client."); return
        }
        val generation = historyGeneration
        val from = window.firstEntry()?.key ?: 0
        val startedAt = revision
        historyJob = sessionScope?.launch {
            historyState.update { it.copy(chatId = chatId, loading = true, atLatest = atLatest, error = null) }
            try {
                if (window.isEmpty() && from == 0L) {
                    val cached = try { client.localHistory(chatId, from, PAGE) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { emptyList() }
                    ensureActive(); if (generation != historyGeneration) return@launch
                    cached.forEach { message -> if ((versions[message.id] ?: 0) <= startedAt) put(message, event = false) }
                    if (cached.isNotEmpty()) publishMessages()
                    if (cached.size >= PAGE) {
                        historyState.update { it.copy(chatId = chatId, loading = false, hasMore = true, atLatest = atLatest) }
                        return@launch
                    }
                }
                val page = client.history(chatId, from, PAGE)
                ensureActive(); if (generation != historyGeneration) return@launch
                val newIds = page.any { it.id != from && it.id !in window && it.id !in replaced }
                page.forEach { message -> if ((versions[message.id] ?: 0) <= startedAt) put(message, event = false) }
                publishMessages(older = from != 0L)
                historyState.update { it.copy(chatId = chatId, loading = false, hasMore = newIds, atLatest = atLatest, hasNewer = !atLatest) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { if (generation == historyGeneration) historyState.update { it.copy(chatId = chatId, loading = false, error = "Unable to load messages. Tap to retry.", atLatest = atLatest, errorCode = (failure as? MessagingException)?.error ?: ProviderError.ProviderFailure) } }
        }
    }
    override suspend fun sendExpression(chatId: Long, content: com.vector.core.media.ExpressionMessage, replyTo: Long?): SendResult {
        if (!live) return SendResult.Unsupported
        if (records[chatId] == null) return SendResult.MissingChat
        if (content is com.vector.core.media.ExpressionMessage.Text && content.text.length > 4096) return SendResult.TooLong
        if (!sends.add(chatId)) return SendResult.Failed
        val session = epoch
        return try {
            val message = client.sendExpression(chatId, content, replyTo)
            currentCoroutineContext().ensureActive()
            if (!live || session != epoch) SendResult.Uncertain
            else { put(message); publishMessages(); accepted(message); submitted(message); SendResult.Sent }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { messagingSendFailure(failure) } finally { if (session == epoch) sends.remove(chatId) }
    }

    override suspend fun send(chatId: Long, text: String, replyTo: Long?, attachment: Attachment?): SendResult {
        if (!live) return demo.send(chatId, text, replyTo, attachment)
        if (attachment != null) return SendResult.Unsupported
        if (text.isBlank()) return SendResult.Empty
        if (text.length > 4096) return SendResult.TooLong
        val record = records[chatId] ?: return SendResult.MissingChat
        if (!projected(record).canSend) return SendResult.Forbidden
        if (!sends.add(chatId)) return SendResult.Failed
        val session = epoch
        return try {
            val message = client.sendText(chatId, text, replyTo)
            currentCoroutineContext().ensureActive()
            if (!live || session != epoch) SendResult.Uncertain
            else { put(message); publishMessages(); accepted(message); submitted(message); SendResult.Sent }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { messagingSendFailure(failure) }
        finally { if (session == epoch) sends.remove(chatId) }
    }
    override suspend fun sendPhotos(chatId: Long, photos: List<com.vector.core.media.UploadPhoto>, caption: String, album: Boolean, replyTo: Long?): com.vector.core.media.PhotoSendResult {
        fun result(value: SendResult, count: Int = 0) = com.vector.core.media.PhotoSendResult(count, value)
        if (!live) return result(SendResult.Unsupported)
        if (photos.size !in 1..100 || photos.any { (!it.document && (it.width <= 0 || it.height <= 0)) || it.path.isBlank() }) return result(SendResult.Empty)
        if (caption.length > 1024) return result(SendResult.TooLong)
        if (records[chatId] == null) return result(SendResult.MissingChat)
        if (!sends.add(chatId)) return result(SendResult.Failed)
        val session = epoch
        var accepted = 0
        return try {
            if (photos.any { it.document } && !client.photoPermission(chatId, true)) return result(SendResult.Forbidden)
            if (photos.any { !it.document && it.videoSeconds == 0 } && !client.photoPermission(chatId, false)) return result(SendResult.Forbidden)
            if (photos.any { it.videoSeconds > 0 } && !client.videoPermission(chatId)) return result(SendResult.Forbidden)
            for (batch in com.vector.core.media.attachmentBatches(photos, album)) {
                currentCoroutineContext().ensureActive()
                if (!live || session != epoch) return result(SendResult.MissingChat, accepted)
                val sent = client.sendPhotos(chatId, if (accepted == 0) batch else batch.map { it.copy(customEmoji = emptyList(), captionEntities = emptyList()) },
                    if (accepted == 0) caption else "", if (accepted == 0) replyTo else null)
                currentCoroutineContext().ensureActive()
                if (!live || session != epoch) return result(SendResult.Uncertain, accepted)
                sent.forEach { put(it) }; publishMessages()
                if (accepted == 0) sent.firstOrNull()?.let { this.accepted(it) }
                sent.lastOrNull { it.delivery != Delivery.Failed }?.let(::submitted)
                accepted += batch.size
            }
            result(SendResult.Sent, accepted)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { result(messagingSendFailure(failure), accepted) }
        finally { if (session == epoch) sends.remove(chatId) }
    }
    override fun cancelPhotoSend(chatId: Long, messageId: Long) {
        val message = window[messageId]?.takeIf { it.chatId == chatId } ?: return
        if (message.media?.kind !in listOf(com.vector.core.media.MediaKind.Video, com.vector.core.media.MediaKind.Photo, com.vector.core.media.MediaKind.Document, com.vector.core.media.MediaKind.VideoNote,
                com.vector.core.media.MediaKind.Sticker, com.vector.core.media.MediaKind.Animation) || message.delivery !in listOf(Delivery.Sending, Delivery.Failed)) return
        val key = chatId to messageId
        if (!photoCancellations.add(key)) return
        val session = epoch
        sessionScope?.launch {
            try {
                client.cancelPhotoSend(chatId, messageId)
                ensureActive()
                if (session == epoch && active == chatId) {
                    revision++; versions[messageId] = revision
                    window.remove(messageId)
                    replaced += messageId
                    if (replaced.size > WINDOW * 3) replaced.remove(replaced.first())
                    publishMessages()
                }
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (session == epoch) reactionErrorState.value = "Unable to cancel this upload. Check its current sending state." }
            finally { if (session == epoch) photoCancellations.remove(key) }
        }
    }
    override suspend fun editText(chatId: Long, messageId: Long, text: String): SendResult {
        if (!live) return demo.editText(chatId, messageId, text)
        if (text.isBlank()) return SendResult.Empty
        if (text.length > 4096) return SendResult.TooLong
        val original = window[messageId]?.takeIf { it.chatId == chatId } ?: return SendResult.MissingChat
        if (!original.outgoing || original.media != null || original.attachment != null || original.restricted ||
            original.delivery !in listOf(Delivery.Sent, Delivery.Read)) return SendResult.Forbidden
        if (text == original.text) return SendResult.Sent
        if (!sends.add(chatId)) return SendResult.Failed
        val session = epoch
        return try {
            val message = client.editText(chatId, messageId, text)
            currentCoroutineContext().ensureActive()
            if (!live || session != epoch) SendResult.Uncertain
            else { put(message); publishMessages(); confirmation(chatId); SendResult.Sent }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { messagingSendFailure(failure) }
        finally { if (session == epoch) sends.remove(chatId) }
    }
    override suspend fun sendVideoNote(chatId: Long, clip: com.vector.core.media.VideoNoteClip, replyTo: Long?): com.vector.core.media.VideoNoteSubmission {
        fun result(value: SendResult) = com.vector.core.media.VideoNoteSubmission(value)
        if (!live || records[chatId] == null) return result(SendResult.MissingChat)
        if (clip.duration !in 1..60 || clip.length !in 1..640 || clip.path.isBlank()) return result(SendResult.Empty)
        if (!sends.add(chatId)) return result(SendResult.Failed)
        val session = epoch
        return try {
            val message = client.sendVideoNote(chatId, clip, replyTo)
            currentCoroutineContext().ensureActive()
            if (!live || session != epoch) result(SendResult.Uncertain)
            else { put(message); publishMessages(); accepted(message); submitted(message); outgoingEvents.tryEmit(message)
                com.vector.core.media.VideoNoteSubmission(SendResult.Sent, message.id, message.media?.file?.id ?: 0) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { result(messagingSendFailure(failure)) }
        finally { if (session == epoch) sends.remove(chatId) }
    }
    override suspend fun sendVoice(chatId: Long, clip: com.vector.core.audio.VoiceClip, replyTo: Long?): SendResult {
        if (!live) return SendResult.Unsupported
        if (clip.duration !in 1..600 || clip.path.isBlank() || clip.waveform.size > 100) return SendResult.Empty
        val record = records[chatId] ?: return SendResult.MissingChat
        if (!projected(record).canSend) return SendResult.Forbidden
        if (!sends.add(chatId)) return SendResult.Failed
        val session = epoch
        return try {
            val message = client.sendVoice(chatId, clip, replyTo)
            currentCoroutineContext().ensureActive()
            if (!live || session != epoch) SendResult.Uncertain
            else { put(message); publishMessages(); accepted(message); submitted(message); SendResult.Sent }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { messagingSendFailure(failure) }
        finally { if (session == epoch) sends.remove(chatId) }
    }
    override fun retry(chatId: Long, messageId: Long) {
        val message = window[messageId] ?: return
        if (!live || !message.canRetry || message.delivery != Delivery.Failed || message.retryAt > System.currentTimeMillis() || !retries.add(messageId)) return
        sessionScope?.launch {
            try { val result = client.resend(chatId, messageId); ensureActive(); result.forEach { put(it) }; publishMessages(); result.firstOrNull()?.let { accepted(it) } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { historyState.update { it.copy(error = "Unable to retry this message. Try again later.") } }
            finally { retries.remove(messageId) }
        }
    }
    override fun viewMessages(chatId: Long, messageIds: List<Long>) {
        if (!live || active != chatId || history.value.initializing) return
        currentViewportReads = messageIds.take(100)
        val readJob = automaticReadJob ?: return
        val ids = messageIds.filter { it in window && window[it]?.outgoing == false && window[it]?.localCopy != true &&
            it !in visibleReads && it !in withheldViewportReads && window[it]?.delivery !in listOf(Delivery.Sending, Delivery.Failed) }.take(100)
        if (ids.isEmpty()) return
        visibleReads += ids
        sessionScope?.launch(readJob) {
            val session = epoch
            val policyRevision = viewportPolicyRevision
            var reported = false
            try {
                reported = client.reportViewportRead(chatId, ids)
                if (!reported && session == epoch && retainedChat == chatId && policyRevision == viewportPolicyRevision)
                    withheldViewportReads.addAll(ids)
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { }
            finally {
                if (!reported && session == epoch && retainedChat == chatId) {
                    visibleReads.removeAll(ids.toSet())
                    if (policyRevision != viewportPolicyRevision && active == chatId) viewMessages(chatId, currentViewportReads)
                }
            }
        }
    }

    private fun interactionTarget(chatId: Long): Long? {
        if (!live || active != chatId || history.value.initializing || client.connection.value != ProfileConnection.Ready) return null
        val lastRead = maxOf(records[chatId]?.lastReadInbox ?: 0L, interactionReads[chatId] ?: 0L)
        return window.descendingMap().values.firstOrNull {
            it.id > lastRead && !it.outgoing && !it.localCopy && !it.restricted && it.delivery == Delivery.Received
        }?.id
    }

    override fun enteredText(chatId: Long) {
        interactionTarget(chatId)?.let { reportInteraction(chatId, it, ReadReportOrigin.AfterTyping) }
    }

    private fun reportInteraction(chatId: Long, id: Long, origin: ReadReportOrigin) {
        val job = automaticReadJob ?: return
        if (active != chatId || client.connection.value != ProfileConnection.Ready ||
            id <= (interactionReads[chatId] ?: 0L) || !interactionInFlight.add(chatId)) return
        val session = epoch
        sessionScope?.launch(job, start = CoroutineStart.UNDISPATCHED) {
            try {
                if (client.reportReadInteraction(chatId, id, origin) && epoch == session)
                    interactionReads[chatId] = id
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Interaction receipts are never retried in the background. */ }
            finally { if (epoch == session) interactionInFlight.remove(chatId) }
        }
    }
    private fun validDeleteTargets(chatId: Long, targets: List<MessageDeleteTarget>): Boolean =
        live && retainedChat == chatId && targets.isNotEmpty() && targets.size <= 100 && targets.map { it.id }.distinct().size == targets.size &&
            targets.all { target -> window[target.id]?.let { it.chatId == chatId && it.localCopy == target.localCopy } == true }

    private fun deletionError(failure: Exception): String = when ((failure as? MessagingException)?.failure) {
        MessagingFailure.Forbidden -> "Telegram does not permit this deletion. No broader scope was requested."
        MessagingFailure.Network -> "Telegram could not confirm deletion. Check your connection before retrying."
        else -> "Deletion could not be completed. The selection or its permissions may have changed."
    }

    override suspend fun deletionPermissions(chatId: Long, targets: List<MessageDeleteTarget>): MessageDeletePermissions {
        if (!validDeleteTargets(chatId, targets)) return MessageDeletePermissions(error = "Selection changed. Select the messages again (up to 100).")
        val session = epoch
        return try {
            val server = targets.filterNot { it.localCopy }
            val permissions = server.chunked(8).flatMap { batch -> coroutineScope {
                batch.map { target -> async { client.deletionPermission(chatId, target.id) } }.awaitAll()
            } }
            if (session != epoch || !validDeleteTargets(chatId, targets)) MessageDeletePermissions(error = "Selection changed. Select the messages again.")
            else MessageDeletePermissions(forMe = permissions.all { it.forMe }, forEveryone = server.isNotEmpty() && permissions.all { it.forEveryone })
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { MessageDeletePermissions(error = deletionError(failure)) }
    }

    override suspend fun deleteMessages(chatId: Long, targets: List<MessageDeleteTarget>, forEveryone: Boolean): MessageDeleteResult {
        if (!live || !deleting.add(chatId)) return MessageDeleteResult(error = "Deletion is unavailable or already in progress.")
        val session = epoch
        val removed = linkedSetOf<Long>()
        try {
            // Revalidate the entire selection before any destructive operation; never delete an unsupported subset.
            val permissions = deletionPermissions(chatId, targets)
            if (permissions.error != null) return MessageDeleteResult(error = permissions.error)
            if (!(if (forEveryone) permissions.forEveryone else permissions.forMe)) return MessageDeleteResult(error = "Telegram does not allow the selected deletion scope for every selected message.")
            val server = targets.filterNot { it.localCopy }.map { it.id }
            if (server.isNotEmpty()) {
                client.deleteMessages(chatId, server, forEveryone)
                if (session != epoch || !live) return MessageDeleteResult(error = "Account changed. Check this conversation after signing in again.")
                removed.addAll(server)
                reduce(ChatUpdate.Deleted(chatId, server)) // TDLib returned Ok; no optimistic deletion.
                if (records[chatId]?.lastMessageId in server) {
                    try { client.chat(chatId)?.let { if (session == epoch && live) reduce(ChatUpdate.Snapshot(it)) } }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* updateChatLastMessage remains authoritative. */ }
                }
            }
            for (target in targets.filter { it.localCopy }) {
                if (session != epoch || !live) return MessageDeleteResult(removed, "Account changed; remaining local copies were not deleted.")
                client.removePreserved(chatId, target.id)
                if (session != epoch || !live) return MessageDeleteResult(removed, "Account changed. Check local copies after signing in again.")
                removed.add(target.id)
                reduce(ChatUpdate.Deleted(chatId, listOf(target.id)))
            }
            return MessageDeleteResult(removed)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { return MessageDeleteResult(removed, deletionError(failure)) }
        finally { if (session == epoch) deleting.remove(chatId) }
    }

    override fun deleteLocalCopy(chatId: Long, messageId: Long) {
        if (!live || window[messageId]?.localCopy != true) return
        val session = epoch
        sessionScope?.launch {
            try {
                client.removePreserved(chatId,messageId)
                if (epoch == session && retainedChat == chatId) { window[messageId]?.takeIf { it.localCopy }?.let { window.remove(messageId) }; publishMessages() }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { reactionErrorState.value = "Unable to delete the local copy." }
        }
    }
    override fun avatar(chatId: Long) {
        val photo = records[chatId]?.let(::projected)?.photo ?: return
        if (!live || photo.localPath != null || !avatarRequests.add(photo.fileId)) return
        sessionScope?.launch {
            try {
                val file = client.downloadAvatar(photo.fileId)
                if (file.localPath != null) reduce(ChatUpdate.File(file))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { avatarRequests.remove(photo.fileId) }
        }
    }
    private fun submitted(message: Message) {
        if (message.chatId == active && message.delivery != Delivery.Failed) {
            interactionTarget(message.chatId)?.let { target ->
                when (message.delivery) {
                    Delivery.Sent, Delivery.Read -> reportInteraction(message.chatId, target, ReadReportOrigin.AfterSending)
                    Delivery.Sending -> {
                        pendingSendReceipts[message.chatId to message.id] = target
                        if (pendingSendReceipts.size > 256) pendingSendReceipts.remove(pendingSendReceipts.keys.first())
                    }
                    else -> Unit
                }
            }
            arrivalEvents.tryEmit(MessageArrival(epoch, message.chatId, message.id, outgoing = true,
                followLatest = false, localSend = true))
        }
    }

    override fun latest(chatId: Long) {
        if (!live) return
        if (active != chatId) {
            openConversation(chatId, latest = true)
            return
        }
        historyGeneration++
        historyJob?.cancel()
        loadInitial(chatId, latest = true, replaceWindow = true)
    }
    override fun markRead(chatId: Long) { if (!live) demo.markRead(chatId) }
    override fun toggleReaction(chatId: Long, messageId: Long, reaction: String) {
        if (!live) { demo.toggleReaction(chatId, messageId, reaction); return }
        val message = window[messageId]?.takeIf { it.chatId == chatId } ?: return
        if (message.localCopy || message.restricted || message.isService || message.delivery in listOf(Delivery.Sending, Delivery.Failed)) return
        val key = chatId to messageId
        val reactionScope = sessionScope ?: return
        if (!reactionRequests.add(key)) return
        reactingChatsState.update { it + chatId }
        reactionErrorState.value = null
        val session = epoch
        reactionScope.launch {
            try {
                val version = versions[messageId]
                val confirmed = client.toggleReaction(chatId, messageId, reaction)
                ensureActive()
                // An incremental update arriving during the request takes priority over its snapshot.
                if (session == epoch && active == chatId && versions[messageId] == version) {
                    window[messageId]?.let { window[messageId] = it.copy(reactions = confirmed) }; publishMessages()
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (session == epoch) reactionErrorState.value = "This reaction is unavailable or could not be updated." }
            finally {
                if (session == epoch) {
                    reactionRequests.remove(key)
                    if (reactionRequests.none { it.first == chatId }) reactingChatsState.update { it - chatId }
                }
            }
        }
    }
    override fun toggleArchive(chatId: Long) = action(chatId, { demo.toggleArchive(it) }) { record -> client.archive(chatId, !record.chat.archived) }
    override fun togglePin(chatId: Long) = action(chatId, { demo.togglePin(it) }) { record -> client.pin(chatId, record.chat.archived, !record.chat.pinned) }
    private fun action(id: Long, demoAction: (Long) -> Unit, block: suspend (TelegramChat) -> Unit) {
        if (!live) { demoAction(id); return }
        val record = records[id] ?: return
        // Read the currently visible list flags, which are derived from TDLib positions.
        val visible = chats.value.find { it.id == id } ?: return
        sessionScope?.launch {
            try { block(record.copy(chat = visible)); confirmation(id) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { statusState.update { it.copy(error = "Telegram could not update this chat.") } }
        }
    }
    companion object { const val PAGE = 50; const val WINDOW = 400 }
}
