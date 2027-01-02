package com.vector.messenger.feature

import com.vector.core.ghost.GhostActivity
import com.vector.core.messaging.ConversationBookmark

import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.runtime.MutableState
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vector.core.*
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import com.vector.core.media.*
import com.vector.core.provider.description
import com.vector.messenger.feature.media.PhotoUploadStore
import com.vector.messenger.telegram.ContactDetails
import com.vector.messenger.telegram.chatOperation

internal data class ChannelConversation(val session: Long, val detail: ContactDetails, val notice: String? = null)

data class ConversationSelectionHeader(val chatId:Long,val session:Long,val count:Int)

@HiltViewModel
class ChatsViewModel @Inject constructor(private val repository: ChatRepository, private val photoStore: PhotoUploadStore? = null,
    val photoGallery: com.vector.messenger.feature.media.LocalPhotoGallery? = null,
    private val activity: com.vector.messenger.telegram.TelegramConversationActivity? = null, private val ghost: GhostRepository? = null,
    val expressions: com.vector.messenger.telegram.TdlibExpressionClient? = null,
    val antiDelete: com.vector.messenger.feature.antidelete.AntiDeleteStore? = null,
    val contactLibrary: com.vector.messenger.telegram.ContactLibraryRepository? = null,
    private val bookmarks: ConversationBookmarks? = null) : ViewModel() {
    internal val messageStatusTransitions = MessageStatusTransitions()
    private val selectionHeaderState=MutableStateFlow<ConversationSelectionHeader?>(null)
    val selectionHeader=selectionHeaderState.asStateFlow()
    internal val optionProgress = androidx.compose.runtime.mutableFloatStateOf(0f)
    private val selectionExitEvents=MutableSharedFlow<Long>(extraBufferCapacity=1)
    internal val selectionExit=selectionExitEvents.asSharedFlow()
    fun exitMessageSelection(chatId:Long){selectionExitEvents.tryEmit(chatId)}
    internal fun selectionHeader(chatId:Long,session:Long,count:Int){selectionHeaderState.value=if(count>0)ConversationSelectionHeader(chatId,session,count) else selectionHeaderState.value?.takeUnless {it.chatId==chatId && it.session==session}}
    val arrivals = repository.arrivals
    val reactingChats = repository.reactingChats
    private val submittedEvents = MutableSharedFlow<Long>(extraBufferCapacity = 32)
    val submitted = submittedEvents.asSharedFlow()
    private fun requestLatest(chatId: Long) { if (!status.value.live) submittedEvents.tryEmit(chatId) }
    val conversationAccount = repository.conversationAccount
    internal val scrollBookmarks = linkedMapOf<Pair<Long, Long>, ConversationBookmark>()
    internal fun bookmark(account: com.vector.core.identity.AccountId?, session: Long, chat: Long) =
        if (account == null) scrollBookmarks[session to chat] else bookmarks?.read(account, chat)
    internal fun saveBookmark(account: com.vector.core.identity.AccountId?, session: Long, chat: Long, value: ConversationBookmark) {
        if (account != null) {
            bookmarks?.save(account, chat, value)
        } else {
            scrollBookmarks[session to chat] = value
            while (scrollBookmarks.size > 16) scrollBookmarks.remove(scrollBookmarks.keys.first())
        }
    }
    internal fun loadAnchor(chat: Long, id: Long) = repository.loadAnchor(chat, id)
    fun viewport(chatId: Long, nearLatest: Boolean, scrolling: Boolean) = repository.reportViewport(chatId, nearLatest, scrolling)
    fun subtitle(chatId: Long, peer: Long?, kind: ChatKind) = activity?.observe(chatId, peer, kind) ?: flowOf(ConversationSubtitle())
    fun observePresence(peer: Long?) { activity?.ensure(peer) }
    private var typingChat: Long? = null
    private var lastTyping = 0L
    private var typingIdle: kotlinx.coroutines.Job? = null
    fun composing(chatId: Long, text: String, enteredText: Boolean = true) {
        if (!status.value.live || text.isBlank()) { stopTyping(chatId); return }
        if (enteredText && typingChat != chatId) repository.enteredText(chatId)
        if (typingChat != null && typingChat != chatId) stopTyping(typingChat!!)
        val now = android.os.SystemClock.elapsedRealtime()
        if (typingChat != chatId || now - lastTyping >= 4000) {
            typingChat = chatId; lastTyping = now
            ghost?.sendAction(chatId, GhostActivity.Typing)
        }
        typingIdle?.cancel()
        typingIdle = viewModelScope.launch { kotlinx.coroutines.delay(5000); stopTyping(chatId) }
    }
    fun stopTyping(chatId: Long, notify: Boolean = true) {
        if (typingChat != chatId) return
        typingChat = null; typingIdle?.cancel(); typingIdle = null; lastTyping = 0
        if (notify) ghost?.sendAction(chatId, GhostActivity.Cancel)
    }
    val chats = repository.chats
    val messages = repository.messages
    val status = repository.status
    val history = repository.history
    private val channelState = MutableStateFlow<Map<Long, ChannelConversation>>(emptyMap())
    internal val currentChannel = channelState.asStateFlow()
    internal suspend fun updateChannel(chat: Long, session: Long) {
        val client = expressions ?: return
        val library = contactLibrary ?: return
        val owner = client.messageAccount
        if (owner == 0L || status.value.session != session) return
        try {
            val detail = library.details(chat, owner)
            if (status.value.session == session && client.messageAccount == owner)
                channelState.update { states ->
                    val current = states[chat]?.takeIf { it.session == session }
                    (states - chat + (chat to ChannelConversation(session, detail, current?.notice)))
                        .entries.toList().takeLast(8).associate { it.key to it.value }
                }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            if (status.value.session == session) channelState.update { states ->
                val current = states[chat]?.takeIf { it.session == session }
                if (current == null) states else states + (chat to current.copy(notice = "Unable to refresh channel details."))
            }
        }
    }

    internal suspend fun channelOperation(chat: Long, session: Long, operation: String) {
        val client = expressions ?: return
        val library = contactLibrary ?: return
        val owner = client.messageAccount
        val current = channelState.value[chat]?.takeIf { it.session == session } ?: return
        if (status.value.session != session || owner == 0L) return
        val notice = try {
            if (operation == "mute") {
                library.mute(chat, owner, !current.detail.muted)
                null
            } else client.chatOperation(chat, owner, operation)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { "Telegram could not confirm the change." }
        if (status.value.session == session && client.messageAccount == owner) {
            updateChannel(chat, session)
            channelState.update { states ->
                val updated = states[chat]?.takeIf { it.session == session }
                if (updated == null) states else states + (chat to updated.copy(notice = notice ?: updated.notice?.takeIf {
                    it == "Unable to refresh channel details."
                }))
            }
        }
    }
    // One editor per session and chat. Send callbacks and reopened screens share the same state.
    private val editors = mutableMapOf<Pair<Long, Long>, MutableState<TextFieldValue>>()
    internal fun draftEditor(chat: Long, session: Long, restored: MutableState<TextFieldValue>) =
        editors[session to chat] ?: restored

    // Never publish a new snapshot state from a speculative composition.
    internal fun attachEditor(chat: Long, session: Long, editor: MutableState<TextFieldValue>) {
        if (status.value.session != session) return
        editors[session to chat] = editor
        if (editor.value.text.isNotEmpty()) updateDraftPreview(chat, session, editor.value.text)
    }

    internal fun releaseEditor(chat: Long, session: Long, editor: MutableState<TextFieldValue>) {
        if (editors[session to chat] !== editor) return
        updateDraftPreview(chat, session, editor.value.text)
        if (editor.value.text.isEmpty()) editors.remove(session to chat)
        else editor.value = editor.value.copy(composition = null)
    }

    private val draftPreviews = MutableStateFlow<Map<Long, String>>(emptyMap())
    internal fun updateDraftPreview(chatId: Long, session: Long, text: String) {
        if (status.value.session != session) return
        draftPreviews.update { drafts ->
            if (text.isBlank()) drafts - chatId else drafts + (chatId to text)
        }
    }
    private val searchedChatState = MutableStateFlow<Pair<Long, Chat>?>(null)
    internal val searchedChat = searchedChatState.asStateFlow()
    internal fun rememberSearchedChat(chat: Chat) {
        searchedChatState.value = status.value.session to chat
    }
    init {
        viewModelScope.launch {
            status.map { it.session }.distinctUntilChanged().collect {
                if (searchedChatState.value?.first != it) searchedChatState.value = null
                channelState.value = emptyMap()
                selectionHeaderState.value=null
                typingIdle?.cancel(); typingIdle = null; typingChat = null; lastTyping = 0
                scrollBookmarks.clear()
                val current = it
                editors.keys.removeAll { key -> key.first != current }
                draftPreviews.value = editors.filterKeys { key -> key.first == current }
                    .mapKeys { entry -> entry.key.second }.mapValues { entry -> entry.value.value.text }
                    .filterValues { text -> text.isNotBlank() }
            }
        }
    }
    fun enter(id: Long) = repository.openConversation(id)
    fun leave(id: Long) { stopTyping(id); repository.closeConversation(id) }
    fun deleteLocalCopy(chatId: Long, messageId: Long) = repository.deleteLocalCopy(chatId,messageId)
    suspend fun canForward(chatId: Long, ids: List<Long>, session: Long): Boolean {
        if (status.value.session != session || !status.value.live) return false
        return (repository.canForward(chatId, ids) as? com.vector.core.provider.CoreResult.Success)?.value == true && status.value.session == session
    }
    suspend fun forward(from: Long, ids: List<Long>, destination: Long, session: Long): SendResult =
        if (status.value.session != session || !status.value.live) SendResult.Rejected(com.vector.core.provider.ProviderError.AccountUnavailable)
        else repository.forwardMessages(from, ids, destination)
    suspend fun deletionPermissions(chatId: Long, targets: List<MessageDeleteTarget>) = repository.deletionPermissions(chatId,targets)
    suspend fun deleteMessages(chatId: Long, targets: List<MessageDeleteTarget>, forEveryone: Boolean) = repository.deleteMessages(chatId,targets,forEveryone)
    fun newer(id: Long) = repository.loadNewer(id)
    fun older(id: Long) = repository.loadOlder(id)
    fun visible(id: Long, ids: List<Long>) = repository.viewMessages(id, ids)
    fun retry(id: Long, messageId: Long) = repository.retry(id, messageId)
    fun moreChats() = repository.loadMoreChats(filter.value == ChatFilter.Archived)
    fun avatar(id: Long) = repository.avatar(id)
    fun latest(id: Long) = repository.latest(id)
    private val query = MutableStateFlow("")
    private val filter = MutableStateFlow(ChatFilter.All)
    val search = query.asStateFlow()
    val selectedFilter = filter.asStateFlow()
    val filteredChats = combine(chats, query, filter, draftPreviews) { rows, term, kind, drafts ->
        filterChats(rows, term, kind).map { chat ->
            drafts[chat.id]?.let { chat.copy(draft = it) } ?: chat
        }
    }
        .flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    private val errorState = MutableStateFlow<String?>(null)
    val error = combine(errorState, repository.reactionError) { sendError, reactionError -> sendError ?: reactionError }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    private val pending = MutableStateFlow<Set<Long>>(emptySet())
    val submitting = pending.asStateFlow()
    private val photoErrorState = MutableStateFlow<String?>(null)
    val photoError = photoErrorState.asStateFlow()
    fun clearPhotoError() { photoErrorState.value = null }
    fun releasePhotoSelection(uris: List<String>) { viewModelScope.launch { photoStore?.release(uris) } }
    fun cancelPhotoSend(chatId: Long, messageId: Long) = repository.cancelPhotoSend(chatId, messageId)
    suspend fun photoPreview(uri: String, edge: Int = 512) = photoStore?.preview(uri, status.value.session, edge)
    fun sendPhotos(chatId: Long, uris: List<String>, caption: String, album: Boolean, replyTo: Long?, quality: PhotoQuality = PhotoQuality.STANDARD,
        customEmoji: List<CustomEmoji> = emptyList(), formats: Map<String, PhotoQuality> = emptyMap(),
        documents: Set<String> = emptySet(), onResult: (PhotoSendResult) -> Unit) {
        if (chatId in pending.value) return
        val store = photoStore ?: return
        if (caption.length > 1024) { photoErrorState.value = "Use a caption of 1,024 characters or fewer."; return }
        if (uris.size !in 1..100 || !status.value.live) { photoErrorState.value = "Select up to 100 attachments in a signed-in Telegram conversation."; return }
        val session = status.value.session
        pending.value += chatId
        photoErrorState.value = null
        viewModelScope.launch {
            val prepared = mutableListOf<UploadPhoto>()
            var handedOff = false
            try {
                for (uri in uris) {
                    if (status.value.session != session || !status.value.live) return@launch
                    val source = if (uri in documents) store.prepareDocument(uri) else store.prepare(uri, formats[uri] ?: quality)
                    prepared += source.copy(customEmoji = customEmoji)
                }
                if (status.value.session != session || !status.value.live) return@launch
                handedOff = true
                val result = repository.sendPhotos(chatId, prepared, caption, album, replyTo)
                if (status.value.session != session) return@launch
                // An ambiguous native send may still be uploading. Retain its source and block
                // automatic resubmission; only definitely rejected inputs can be discarded.
                if (result.result != SendResult.Uncertain) store.discard(prepared.drop(result.accepted))
                photoErrorState.value = when (val submission = result.result) {
                    is SendResult.Rejected -> submission.error.description()
                    SendResult.Sent -> null
                    SendResult.Uncertain -> "Send status is unknown. Check the conversation before sending these attachments again."
                    SendResult.Forbidden -> "Telegram does not allow these attachments or caption entities. Custom emoji may require Premium."
                    SendResult.TooLong -> "Use a caption of 1,024 characters or fewer."
                    else -> "Some attachments could not be submitted. Unsent items are retained here for retry."
                }
                if (result.accepted > 0) requestLatest(chatId)
                onResult(result)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (status.value.session == session) photoErrorState.value = "Could not prepare an attachment. Check access and storage, or try As file for a video." }
            catch (_: OutOfMemoryError) { if (status.value.session == session) photoErrorState.value = "Not enough memory to prepare this image. Try a smaller photo." }
            finally {
                if (!handedOff) withContext(NonCancellable) { store.discard(prepared) }
                pending.value -= chatId
            }
        }
    }
    data class ChatTool(val chatId: Long, val name: String, val anchor: Long? = null, val session: Long? = null)
    private val toolState = MutableStateFlow<ChatTool?>(null)
    val chatTool = toolState.asStateFlow()
    fun showChatTool(chatId: Long, name: String) { toolState.value = ChatTool(chatId, name) }
    internal fun showSearchHit(chatId: Long, anchor: Long) {
        toolState.value = ChatTool(chatId, "searchHit", anchor, status.value.session)
    }
    fun consumeChatTool(tool: ChatTool) { if (toolState.value == tool) toolState.value = null }
    fun search(value: String) { query.value = value }
    fun filter(value: ChatFilter) { filter.value = value }
    fun open(id: Long) = repository.markRead(id)
    fun archive(id: Long) = repository.toggleArchive(id)
    fun pin(id: Long) = repository.togglePin(id)
    fun react(chatId: Long, messageId: Long, reaction: String) = repository.toggleReaction(chatId, messageId, reaction)
    fun send(id: Long, text: String, replyTo: Long? = null, attachment: Attachment? = null,
        customEmoji: List<CustomEmoji> = emptyList(), onSent: () -> Unit) {
        submit(id, editing = false, operation = {
            if (attachment != null && status.value.live) sendDocument(id, text, replyTo, attachment, customEmoji)
            else repository.send(id, text, replyTo, attachment)
        }, onSuccess = onSent, caption = attachment != null)
    }
    internal fun sendDocuments(id: Long, text: String, replyTo: Long?, documents: List<DocumentDraft>,
        customEmoji: List<CustomEmoji>, submitted: (DocumentDraft, Boolean) -> Unit) {
        if (documents.isEmpty()) return
        val session = status.value.session
        submit(id, editing = false, operation = operation@{
            for ((index, document) in documents.withIndex()) {
                if (status.value.session != session) return@operation SendResult.Rejected(com.vector.core.provider.ProviderError.AccountUnavailable)
                val caption = if (index == 0) text else ""
                val result = if (status.value.live) sendDocument(id, caption, replyTo, document.attachment(),
                    if (index == 0) customEmoji else emptyList())
                else repository.send(id, caption, replyTo, document.attachment())
                if (status.value.session != session) return@operation SendResult.Rejected(com.vector.core.provider.ProviderError.AccountUnavailable)
                if (result == SendResult.Sent || result == SendResult.Uncertain) submitted(document, index == 0)
                if (result != SendResult.Sent) {
                    if (index > 0) requestLatest(id)
                    return@operation result
                }
            }
            SendResult.Sent
        }, onSuccess = {}, caption = true)
    }
    private suspend fun sendDocument(id: Long, text: String, replyTo: Long?, attachment: Attachment,
        customEmoji: List<CustomEmoji>): SendResult {
        if (text.length > 1024) return SendResult.TooLong
        val store = photoStore ?: return SendResult.Unsupported
        val session = status.value.session
        var prepared: UploadPhoto? = null
        var handedOff = false
        try {
            val document = store.prepareDocument(attachment.uri).copy(customEmoji = customEmoji)
            prepared = document
            if (status.value.session != session || !status.value.live)
                return SendResult.Rejected(com.vector.core.provider.ProviderError.AccountUnavailable)
            handedOff = true
            val result = repository.sendPhotos(id, listOf(document), text, album = false, replyTo = replyTo)
            // TDLib may still need the source after an ambiguous response or accepted send.
            if (result.accepted == 0 && result.result != SendResult.Uncertain) store.discard(listOf(document))
            return result.result
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { return if (handedOff) SendResult.Uncertain else SendResult.Failed }
        finally {
            if (!handedOff) withContext(NonCancellable) { prepared?.let { store.discard(listOf(it)) } }
        }
    }
    fun edit(id: Long, messageId: Long, text: String, onSaved: () -> Unit) {
        submit(id, editing = true, operation = { repository.editText(id, messageId, text) }, onSuccess = onSaved)
    }
    fun sendExpression(id: Long, content: ExpressionMessage, replyTo: Long?, onSent: () -> Unit) {
        submit(id, editing = content is ExpressionMessage.Text && content.editId != null,
            operation = { repository.sendExpression(id, content, replyTo) }, onSuccess = onSent)
    }
    internal fun sendSharedCard(chat: Long, reply: Long?, session: Long, owner: Long,
        card: SharedCard, done: () -> Unit) {
        val client = expressions ?: return
        if (status.value.session != session || client.messageAccount != owner || owner == 0L) return
        submit(chat, editing = false, operation = {
            try {
                val message = client.scopedMessageRequest(owner, "sendMessage", "chat_id" to chat,
                    "reply_to" to reply?.let { com.vector.messenger.telegram.request("inputMessageReplyToMessage",
                        "message_id" to it, "quote" to null, "checklist_task_id" to 0, "poll_option_id" to "") },
                    "input_message_content" to card.payload())
                if (message.optLong("id") == 0L) SendResult.Uncertain else SendResult.Sent
            } catch (e: CancellationException) { throw e }
            catch (_: com.vector.messenger.telegram.ExpressionFailure) { SendResult.Failed }
            catch (_: Exception) { SendResult.Uncertain }
        }, onSuccess = done)
    }

    private fun submit(id: Long, editing: Boolean, operation: suspend () -> SendResult, onSuccess: () -> Unit, caption: Boolean = false) {
        // Set before launching: two taps in the same frame cannot submit twice.
        if (id in pending.value) return
        pending.value += id
        val session = status.value.session
        errorState.value = null
        viewModelScope.launch {
            try {
                if (status.value.session != session) return@launch
                val result = operation()
                if (status.value.session != session) return@launch
                when (result) {
                    SendResult.Sent -> { errorState.value = null; if (!editing) requestLatest(id); onSuccess() }
                    SendResult.Empty -> errorState.value = "Write a message first."
                    SendResult.TooLong -> errorState.value = if (caption) "Use a caption of 1,024 characters or fewer." else "Use 4,096 characters or fewer."
                    SendResult.MissingChat -> errorState.value = "This conversation is unavailable."
                    SendResult.Failed -> errorState.value = if (editing) "Telegram could not save this edit. Your changes are retained." else "Telegram could not send this message. Try again."
                    SendResult.Unsupported -> errorState.value = "This action requires a signed-in Telegram account."
                    SendResult.Forbidden -> errorState.value = "Telegram does not allow this action. Custom emoji may require Premium; check the chat's posting permissions."
                    SendResult.Uncertain -> errorState.value = "Send status is unknown. Check the conversation before sending again."
                    is SendResult.Rejected -> errorState.value = result.error.description()
                }
            } finally { pending.value -= id }
        }
    }
}
