package com.vector.messenger.telegram.provider

import com.vector.core.*
import com.vector.core.identity.*
import com.vector.core.model.*
import com.vector.core.messaging.MessagingEngine
import com.vector.core.provider.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** Compatibility boundary: original rich UI objects and all non-migrated methods are retained. */
@OptIn(ExperimentalCoroutinesApi::class)
class CoreChatRepository(
    private val source: ChatRepository, private val provider: TelegramProvider,
    private val engine: MessagingEngine, private val scope: CoroutineScope,
) : ChatRepository by source {
    private val routingError = MutableStateFlow<String?>(null)
    override val reactionError = combine(source.reactionError, routingError) { original, core -> original ?: core }
        .stateIn(scope, SharingStarted.Eagerly, source.reactionError.value)
    override val chats = source.status.map { it.live }.distinctUntilChanged().flatMapLatest { live ->
        if (!live) source.chats else engine.chats.map { rows -> rows.filter { it.accountId == provider.currentAccount() }
            .mapNotNull { (it.providerData as? TelegramChatData)?.value } }
    }.stateIn(scope, SharingStarted.Eagerly, source.chats.value)
    // Conversation windows remain bounded and selected by the original lifecycle.
    override val messages = combine(source.status.map { it.live }.distinctUntilChanged(),
        engine.accounts.accounts.map { it.map { it.id } }.distinctUntilChanged(), source.history.map { it.chatId }.distinctUntilChanged()) { live, accounts, chat ->
        Triple(live, accounts.firstOrNull { it == provider.currentAccount() }, chat)
    }.distinctUntilChanged().flatMapLatest { (live, account, chat) ->
        when {
            !live -> source.messages
            account == null || chat == null -> flowOf(emptyList())
            else -> engine.observeMessages(TelegramIds.chat(account, chat)).map { rows -> rows.map { (it.providerData as TelegramMessageData).value } }
        }
    }.stateIn(scope, SharingStarted.Eagerly, source.messages.value)

    private fun chat(id: Long): CoreChatId? = provider.currentAccount()?.takeIf { id != 0L }?.let { TelegramIds.chat(it, id) }
    private fun refs(chat: CoreChatId, targets: List<MessageDeleteTarget>) = targets.map {
        CoreMessageRef(TelegramIds.message(chat, it.id), if (it.localCopy) CoreMessageOrigin.AntiDelete else CoreMessageOrigin.Provider)
    }
    private fun sendResult(result: CoreResult<CommandReceipt>): SendResult = when (result) {
        is CoreResult.Success -> SendResult.Sent
        is CoreResult.Failure -> when (result.error) {
            ProviderError.EmptyText -> SendResult.Empty
            ProviderError.TextTooLong -> SendResult.TooLong
            ProviderError.MessageNotFound, ProviderError.ChatNotFound, ProviderError.InvalidIdentity -> SendResult.MissingChat
            ProviderError.PermissionDenied -> SendResult.Forbidden
            ProviderError.UnsupportedOperation -> SendResult.Unsupported
            ProviderError.OutcomeUnknown -> SendResult.Uncertain
            else -> SendResult.Failed
        }
    }
    override suspend fun send(chatId: Long, text: String, replyTo: Long?, attachment: Attachment?): SendResult {
        if (!source.status.value.live || attachment != null) return source.send(chatId, text, replyTo, attachment)
        val chat = chat(chatId) ?: return SendResult.Failed
        if (replyTo == 0L) return SendResult.MissingChat
        return sendResult(engine.sendText(chat, text, replyTo?.let { TelegramIds.message(chat, it) }))
    }
    override suspend fun editText(chatId: Long, messageId: Long, text: String): SendResult {
        if (!source.status.value.live) return source.editText(chatId, messageId, text)
        val chat = chat(chatId) ?: return SendResult.Failed
        if (messageId == 0L) return SendResult.MissingChat
        return sendResult(engine.edit(CoreMessageRef(TelegramIds.message(chat, messageId)), text))
    }
    override suspend fun deletionPermissions(chatId: Long, targets: List<MessageDeleteTarget>): MessageDeletePermissions {
        if (!source.status.value.live) return source.deletionPermissions(chatId, targets)
        val chat = chat(chatId) ?: return MessageDeletePermissions(error = "Account unavailable.")
        if (targets.any { it.id == 0L }) return MessageDeletePermissions(error = "Selection changed.")
        return when (val result = engine.deletionPermissions(chat, refs(chat, targets))) {
            is CoreResult.Success -> MessageDeletePermissions(result.value.forMe, result.value.forEveryone)
            is CoreResult.Failure -> MessageDeletePermissions(error = result.publicMessage ?: "Selection or permissions changed. Select the messages again.")
        }
    }
    override suspend fun deleteMessages(chatId: Long, targets: List<MessageDeleteTarget>, forEveryone: Boolean): MessageDeleteResult {
        if (!source.status.value.live) return source.deleteMessages(chatId, targets, forEveryone)
        val chat = chat(chatId) ?: return MessageDeleteResult(error = "Account unavailable.")
        if (targets.any { it.id == 0L }) return MessageDeleteResult(error = "Selection changed.")
        return when (val result = engine.delete(chat, refs(chat, targets), forEveryone)) {
            is CoreResult.Success -> MessageDeleteResult(result.value.removed.mapNotNull(TelegramIds::remoteMessage).toSet(),
                result.value.publicMessage ?: result.value.error?.let { "Deletion could not be completed. Check this conversation before retrying." })
            is CoreResult.Failure -> MessageDeleteResult(error = result.publicMessage ?: "Selection or permissions changed. Deletion was not confirmed.")
        }
    }
    private fun dispatch(chatId: Long, fallback: () -> Unit, operation: suspend (CoreChatId) -> CoreResult<CommandReceipt>) {
        // During the initial identity handoff, preserve the original lifecycle rather than drop UI intent.
        val chat = chat(chatId)
        if (chat == null) { fallback(); return }
        routingError.value = null
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val result = operation(chat)
            if (result is CoreResult.Failure) routingError.value = "This operation is unavailable or the account changed."
        }
    }
    override fun toggleReaction(chatId: Long, messageId: Long, reaction: String) {
        if (messageId == 0L) return
        dispatch(chatId, { source.toggleReaction(chatId, messageId, reaction) }) { engine.react(CoreMessageRef(TelegramIds.message(it, messageId)), reaction) }
    }
    private fun history(chatId: Long, command: HistoryCommand, fallback: () -> Unit) = dispatch(chatId, fallback) { engine.history(it, command) }
    override fun openConversation(chatId: Long) = history(chatId, HistoryCommand.Open) { source.openConversation(chatId) }
    override fun closeConversation(chatId: Long) = history(chatId, HistoryCommand.Close) { source.closeConversation(chatId) }
    override fun loadOlder(chatId: Long) = history(chatId, HistoryCommand.Older) { source.loadOlder(chatId) }
    override fun loadNewer(chatId: Long) = history(chatId, HistoryCommand.Newer) { source.loadNewer(chatId) }
    override fun latest(chatId: Long) = history(chatId, HistoryCommand.Latest) { source.latest(chatId) }
    override fun viewMessages(chatId: Long, messageIds: List<Long>) {
        // Preserve the repository's per-visible-message filtering, including local-copy exclusion.
        val eligible = messageIds.filter { id -> source.messages.value.any { it.id == id && it.chatId == chatId && !it.localCopy } }.take(100)
        if (eligible.isEmpty()) return
        dispatch(chatId, { source.viewMessages(chatId, eligible) }) { engine.markRead(it, eligible.map { id -> CoreMessageRef(TelegramIds.message(it, id)) }) }
    }
}
