package com.vector.messenger.telegram.provider

import com.vector.core.*
import com.vector.core.identity.*
import com.vector.core.model.*
import com.vector.core.messaging.MessagingEngine
import com.vector.core.provider.*
import com.vector.core.media.*
import com.vector.core.audio.VoiceClip
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** Compatibility boundary: original rich UI objects and all non-migrated methods are retained. */
@OptIn(ExperimentalCoroutinesApi::class)
class CoreChatRepository(
    private val source: ChatRepository, private val provider: TelegramProvider,
    private val engine: MessagingEngine, private val scope: CoroutineScope,
) : ChatRepository by source {
    private val routingError = MutableStateFlow<String?>(null)
    override val conversationAccount = combine(source.status.map { it.live }.distinctUntilChanged(), engine.accounts.accounts) { live, accounts ->
        provider.currentAccount()?.takeIf { owner -> live && accounts.any { it.id == owner } }
    }.stateIn(scope, SharingStarted.Eagerly, null)
    override val reactionError = combine(source.reactionError, routingError) { original, core -> original ?: core }
        .stateIn(scope, SharingStarted.Eagerly, source.reactionError.value)
    override val chats = source.status.map { it.live }.distinctUntilChanged().flatMapLatest { live ->
        if (!live) source.chats else engine.chats.map { rows -> rows.filter { it.accountId == provider.currentAccount() }
            .mapNotNull { (it.providerData as? TelegramChatData)?.value } }
    }.stateIn(scope, SharingStarted.WhileSubscribed(0, 0), emptyList())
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
    }.stateIn(scope, SharingStarted.WhileSubscribed(0, 0), emptyList())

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
            ProviderError.ProviderFailure -> SendResult.Failed
            else -> SendResult.Rejected(result.error)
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
    private fun reply(chat: CoreChatId, id: Long?) = id?.takeIf { it != 0L }?.let { TelegramIds.message(chat, it) }
    override suspend fun canForward(chatId: Long, ids: List<Long>): CoreResult<Boolean> {
        val chat = chat(chatId) ?: return CoreResult.Failure(ProviderError.AccountUnavailable)
        if (ids.any { it == 0L }) return CoreResult.Failure(ProviderError.InvalidIdentity)
        return engine.canForward(ids.map { CoreMessageRef(TelegramIds.message(chat, it)) })
    }
    override suspend fun forwardMessages(from: Long, ids: List<Long>, destination: Long): SendResult {
        val source = chat(from) ?: return SendResult.MissingChat
        val target = chat(destination) ?: return SendResult.MissingChat
        if (ids.any { it == 0L }) return SendResult.MissingChat
        return sendResult(engine.forward(target, ids.map { CoreMessageRef(TelegramIds.message(source, it)) }))
    }
    override suspend fun sendExpression(chatId: Long, content: ExpressionMessage, replyTo: Long?): SendResult {
        val chat = chat(chatId) ?: return SendResult.Failed
        val expression = when (content) {
            is ExpressionMessage.Sticker -> CoreExpression.Sticker(content.fileId.toString(), content.width, content.height, content.emoji)
            is ExpressionMessage.Animation -> CoreExpression.Animation(content.fileId.toString(), content.width, content.height, content.duration)
            is ExpressionMessage.Inline -> CoreExpression.Inline(content.queryId.toString(), content.resultId)
            is ExpressionMessage.Text -> CoreExpression.Text(CoreText(content.text, (content.entities + content.emoji.map {
                CoreTextEntity(it.offset, it.length, "customEmoji", it.id.toString()) }).distinct()), content.editId?.let { TelegramIds.message(chat, it) })
        }
        return sendResult(engine.sendExpression(chat, expression, reply(chat, replyTo)))
    }
    private fun submission(result: CoreResult<CoreMediaSubmission>): Pair<Int, SendResult> = when (result) {
        is CoreResult.Failure -> 0 to sendResult(result)
        is CoreResult.Success -> result.value.accepted to (result.value.error?.let { sendResult(CoreResult.Failure(it)) } ?: SendResult.Sent)
    }
    override suspend fun sendPhotos(chatId: Long, photos: List<UploadPhoto>, caption: String, album: Boolean, replyTo: Long?): PhotoSendResult {
        val chat = chat(chatId) ?: return PhotoSendResult(result = SendResult.Failed)
        val entities = (photos.firstOrNull()?.captionEntities.orEmpty() + photos.firstOrNull()?.customEmoji.orEmpty().map {
            CoreTextEntity(it.offset, it.length, "customEmoji", it.id.toString()) }).distinct()
        val (accepted, result) = submission(engine.sendPhotos(chat, photos, CoreText(caption, entities), album, reply(chat, replyTo)))
        return PhotoSendResult(accepted, result)
    }
    override suspend fun sendVoice(chatId: Long, clip: VoiceClip, replyTo: Long?): SendResult {
        val chat = chat(chatId) ?: return SendResult.Failed
        return sendResult(engine.sendVoice(chat, clip, reply(chat, replyTo)))
    }
    override suspend fun sendVideoNote(chatId: Long, clip: VideoNoteClip, replyTo: Long?): VideoNoteSubmission {
        val chat = chat(chatId) ?: return VideoNoteSubmission(SendResult.Failed)
        val result = engine.sendVideoNote(chat, clip, reply(chat, replyTo))
        val (_, legacy) = submission(result)
        val sent = (result as? CoreResult.Success)?.value
        return VideoNoteSubmission(legacy, sent?.messageId?.let(TelegramIds::remoteMessage) ?: 0L, sent?.remoteFileId?.toIntOrNull() ?: 0)
    }
    override fun cancelPhotoSend(chatId: Long, messageId: Long) {
        if (messageId == 0L) return
        dispatch(chatId, { source.cancelPhotoSend(chatId, messageId) }) { engine.cancelUpload(CoreMessageRef(TelegramIds.message(it, messageId))) }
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
    private fun history(chatId: Long, command: HistoryCommand, fallback: () -> Unit) {
        val chat = chat(chatId)
        if (chat == null) { fallback(); return }
        routingError.value = null
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            engine.loadHistory(chat, command).collect { result ->
                if (result.stage == CoreHistoryStage.Failed && result.error != ProviderError.Busy)
                    routingError.value = "History could not be loaded. Check this conversation and retry."
            }
        }
    }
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
