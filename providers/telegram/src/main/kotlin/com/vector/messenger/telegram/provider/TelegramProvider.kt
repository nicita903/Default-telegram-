package com.vector.messenger.telegram.provider

import com.vector.core.*
import com.vector.core.account.*
import com.vector.core.auth.*
import com.vector.core.identity.*
import com.vector.core.model.*
import com.vector.core.messaging.CoreDiagnostics
import com.vector.core.profile.*
import com.vector.core.provider.*
import com.vector.core.media.*
import com.vector.core.audio.VoiceClip
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** Borrows existing manager/account/profile StateFlows and ONE authoritative session repository.
 * No transport/update-channel subscription, database, authentication start or reconnect logic.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TelegramProvider(
    private val repository: ChatRepository, private val authentication: AuthenticationRepository,
    private val accountIds: StateFlow<Long?>, transportConnection: StateFlow<ProfileConnection>,
    profile: StateFlow<ProfileState>, scope: CoroutineScope, private val diagnostics: CoreDiagnostics,
    private val reducerDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val projectionDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val mediaState: (() -> StateFlow<MediaState>)? = null,
    private val publicDiscovery: (suspend (Long, String) -> CoreResult<List<TelegramPublicMatch>>)? = null,
) : MessagingProvider, TextMessaging, MessageEditing, MessageDeletion, MessageReactions, ConversationCommands,
    MessageForwarding, PhotoMessaging, ExpressionMessaging, VoiceMessaging, VideoNoteMessaging, UploadOperations, HistoryOperations, PublicChatDiscovery {
    override val providerId = TelegramIds.provider
    override val privacyCapabilities = TelegramPrivacyCapabilities
    override val capabilities = ProviderCapabilities(setOf(CoreCapability.Text, CoreCapability.Editing,
        CoreCapability.Deletion, CoreCapability.DeleteForEveryone, CoreCapability.Reactions, CoreCapability.History, CoreCapability.ReadReceipts,
        CoreCapability.Forwarding, CoreCapability.Photos, CoreCapability.Stickers, CoreCapability.Animations, CoreCapability.CustomEmoji,
        CoreCapability.FormattedText, CoreCapability.InlineResults, CoreCapability.VoiceMessages, CoreCapability.VideoNotes, CoreCapability.UploadCancellation) +
        if (publicDiscovery != null) setOf(CoreCapability.PublicDiscovery) else emptySet())
    override val connection = combine(authentication.state, transportConnection) { auth, connection ->
        when {
            auth.step is AuthStep.SetupRequired || auth.step is AuthStep.Unsupported -> ProviderConnectionState.Unavailable
            auth.step != AuthStep.Ready -> ProviderConnectionState.Disconnected
            connection == ProfileConnection.Ready -> ProviderConnectionState.Connected
            connection == ProfileConnection.WaitingForNetwork -> ProviderConnectionState.Reconnecting
            else -> ProviderConnectionState.Connecting
        }
    }.stateIn(scope, SharingStarted.Eagerly, ProviderConnectionState.Disconnected)
    override val accounts = combine(accountIds, authentication.state, connection, profile) { user, auth, connection, profile ->
        if (user == null || auth.step != AuthStep.Ready) emptyList() else {
            val me = profile.profile?.takeIf { profile.authenticated && it.id == user }
            listOf(CoreAccount(TelegramIds.account(user), me?.displayName ?: "Telegram account", when (connection) {
                ProviderConnectionState.Connected -> AccountStatus.Connected
                ProviderConnectionState.Connecting -> AccountStatus.Connecting
                ProviderConnectionState.Reconnecting -> AccountStatus.Reconnecting
                ProviderConnectionState.Unavailable -> AccountStatus.Unavailable
                ProviderConnectionState.Disconnected -> AccountStatus.Disconnected
            }, connection, AccountAuthentication.Authorized, me?.photo?.let { AvatarReference(it.fileId.toString()) }, capabilities))
        }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    private data class Binding(val account: AccountId, val session: Long)
    private val binding = combine(accountIds, authentication.state, repository.status) { user, auth, status ->
        if (user != null && auth.step == AuthStep.Ready && status.live) Binding(TelegramIds.account(user), status.session) else null
    }.distinctUntilChanged().stateIn(scope, SharingStarted.WhileSubscribed(0, 0), null)
    private fun <S : Any, T> project(source: StateFlow<List<S>>, map: (S, AccountId) -> T): Flow<List<T>> =
        binding.flatMapLatest { binding ->
            if (binding == null) flowOf(emptyList()) else {
                // Only a fully validated snapshot updates this bounded identity cache.
                val cache = java.util.IdentityHashMap<S, T>()
                source.mapLatest { rows ->
                    if (currentAccount() != binding.account || repository.status.value.session != binding.session) return@mapLatest null
                    val started = System.nanoTime()
                    val (next, nextCache) = try { withContext(projectionDispatcher) {
                        val nextCache = java.util.IdentityHashMap<S, T>(rows.size)
                        val next = rows.mapIndexed { index, row ->
                            if (index % 64 == 0) currentCoroutineContext().ensureActive()
                            (cache[row] ?: map(row, binding.account)).also { nextCache[row] = it }
                        }
                        next to nextCache
                    } } catch (canceled: CancellationException) { diagnostics.projectionCanceled(); throw canceled }
                    if (currentAccount() != binding.account || repository.status.value.session != binding.session || source.value !== rows) return@mapLatest null
                    cache.clear(); cache.putAll(nextCache)
                    diagnostics.projected(started)
                    next
                }.filterNotNull()
            }
        }
    private val chats = project(repository.chats) { chat, account -> chat.toCore(account) }
        .stateIn(scope, SharingStarted.WhileSubscribed(0, 0), emptyList())
    private val messages = project(repository.messages) { message, account -> message.toCore(account) }
        .stateIn(scope, SharingStarted.WhileSubscribed(0, 0), emptyList())
    override val errors = merge(repository.reactionError, repository.history.map { it.error }, repository.status.map { it.error })
        .filterNotNull().map { ProviderError.ProviderFailure }
    override fun observeChats(account: AccountId): Flow<List<CoreChat>> = combine(accountIds, chats) { _, rows ->
        if (currentAccount() != account) emptyList() else if (rows.all { it.accountId == account }) rows else rows.filter { it.accountId == account }
    }.distinctUntilChanged()
    override fun observeMessages(chat: CoreChatId): Flow<List<CoreMessage>> = combine(accountIds, messages) { _, rows ->
        if (currentAccount() != chat.accountId || TelegramIds.remoteChat(chat) == null) emptyList()
        else if (rows.all { it.id.chatId == chat }) rows else rows.filter { it.id.chatId == chat }
    }.distinctUntilChanged()
    fun currentAccount(): AccountId? = accountIds.value?.takeIf {
        authentication.state.value.step == AuthStep.Ready && repository.status.value.live
    }?.let(TelegramIds::account)

    override suspend fun discover(account: AccountId, query: String): CoreResult<List<PublicChatMatch>> {
        val lookup = publicDiscovery ?: return CoreResult.Failure(ProviderError.UnsupportedOperation)
        if (currentAccount() != account) return CoreResult.Failure(ProviderError.AccountUnavailable)
        val owner = accountIds.value ?: return CoreResult.Failure(ProviderError.AccountUnavailable)
        val session = repository.status.value.session
        val result = lookup(owner, query)
        if (currentAccount() != account || repository.status.value.session != session)
            return CoreResult.Failure(ProviderError.AccountUnavailable)
        return when (result) {
            is CoreResult.Failure -> result
            is CoreResult.Success -> CoreResult.Success(result.value.map { PublicChatMatch(it.chat.toCore(account), it.username) })
        }
    }

    private suspend fun <T> guarded(chat: CoreChatId, block: suspend (Long) -> CoreResult<T>): CoreResult<T> = withContext(reducerDispatcher) {
        if (currentAccount() != chat.accountId) return@withContext CoreResult.Failure(ProviderError.AccountUnavailable)
        val remote = TelegramIds.remoteChat(chat) ?: return@withContext CoreResult.Failure(ProviderError.InvalidIdentity)
        val session = repository.status.value.session
        val result = try { block(remote) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { CoreResult.Failure((failure as? com.vector.core.messaging.MessagingException)?.let {
            if (it.outcomeUnknown) ProviderError.OutcomeUnknown else it.error } ?: ProviderError.ProviderFailure) }
        if (session != repository.status.value.session || currentAccount() != chat.accountId) {
            if (result is CoreResult.Failure && result.error == ProviderError.OutcomeUnknown) result
            else if (result is CoreResult.Success && (result.value == CommandReceipt.Submitted || (result.value as? CoreMediaSubmission)?.accepted?.let { it > 0 } == true))
                CoreResult.Failure(ProviderError.OutcomeUnknown)
            else CoreResult.Failure(ProviderError.AccountUnavailable)
        } else result
    }
    private fun sendResult(result: SendResult): CoreResult<CommandReceipt> = when (result) {
        is SendResult.Rejected -> CoreResult.Failure(result.error)
        SendResult.Sent -> CoreResult.Success(CommandReceipt.Submitted)
        SendResult.Empty -> CoreResult.Failure(ProviderError.EmptyText)
        SendResult.TooLong -> CoreResult.Failure(ProviderError.TextTooLong)
        SendResult.MissingChat -> CoreResult.Failure(ProviderError.ChatNotFound)
        SendResult.Forbidden -> CoreResult.Failure(ProviderError.PermissionDenied)
        SendResult.Unsupported -> CoreResult.Failure(ProviderError.UnsupportedOperation)
        SendResult.Uncertain -> CoreResult.Failure(ProviderError.OutcomeUnknown)
        SendResult.Failed -> CoreResult.Failure(ProviderError.ProviderFailure)
    }
    override suspend fun sendText(chat: CoreChatId, text: String, replyTo: CoreMessageId?) = guarded(chat) { remote ->
        if (replyTo != null && (replyTo.chatId != chat || TelegramIds.remoteMessage(replyTo) == null)) CoreResult.Failure(ProviderError.InvalidIdentity)
        else sendResult(repository.send(remote, text, replyTo?.let(TelegramIds::remoteMessage)))
    }
    private fun resolve(ref: CoreMessageRef): Message? {
        val id = TelegramIds.remoteMessage(ref.id) ?: return null
        val chatId = TelegramIds.remoteChat(ref.id.chatId) ?: return null
        return repository.messages.value.firstOrNull { it.id == id && it.chatId == chatId }?.takeIf {
            when (ref.origin) {
                CoreMessageOrigin.AntiDelete -> it.localCopy
                CoreMessageOrigin.Provider -> !it.localCopy && it.delivery != Delivery.LocalDemo
                CoreMessageOrigin.LocalOnly -> false
            }
        }
    }
    override suspend fun edit(message: CoreMessageRef, text: String) = guarded(message.id.chatId) { remote ->
        val source = resolve(message)
        if (source == null) CoreResult.Failure(ProviderError.MessageNotFound)
        else if (source.localCopy) CoreResult.Failure(ProviderError.PermissionDenied)
        else sendResult(repository.editText(remote, source.id, text))
    }
    private fun targets(chat: CoreChatId, messages: List<CoreMessageRef>): List<MessageDeleteTarget>? {
        if (messages.size !in 1..100 || messages.any { it.id.chatId != chat } || messages.map { it.id }.distinct().size != messages.size) return null
        return messages.map { ref -> resolve(ref)?.let { MessageDeleteTarget(it.id, it.localCopy) } ?: return null }
    }
    override suspend fun deletionPermissions(chat: CoreChatId, messages: List<CoreMessageRef>) = guarded(chat) { remote ->
        val targets = targets(chat, messages)
        if (targets == null) CoreResult.Failure(ProviderError.InvalidSelection) else {
            val result = repository.deletionPermissions(remote, targets)
            if (result.error != null) CoreResult.Failure(ProviderError.ProviderFailure, result.error)
            else CoreResult.Success(CoreDeletePermissions(result.forMe, result.forEveryone))
        }
    }
    override suspend fun delete(chat: CoreChatId, messages: List<CoreMessageRef>, forEveryone: Boolean) = guarded(chat) { remote ->
        val targets = targets(chat, messages)
        if (targets == null) CoreResult.Failure(ProviderError.InvalidSelection)
        else if (forEveryone && targets.all { it.localCopy }) CoreResult.Failure(ProviderError.PermissionDenied)
        else {
            // Existing repository revalidates permissions and separates server/local deletion.
            val result = repository.deleteMessages(remote, targets, forEveryone)
            CoreResult.Success(CoreDeleteOutcome(result.removed.mapTo(linkedSetOf()) { TelegramIds.message(chat, it) },
                if (result.error == null) null else ProviderError.ProviderFailure, result.error))
        }
    }
    /** Existing asynchronous reaction errors remain on repository.reactionError; receipt is queued only. */
    override suspend fun react(message: CoreMessageRef, reaction: String) = guarded(message.id.chatId) { remote ->
        val source = resolve(message)
        when {
            source == null -> CoreResult.Failure(ProviderError.MessageNotFound)
            source.localCopy || source.restricted || source.isService || source.delivery in listOf(Delivery.Sending, Delivery.Failed) -> CoreResult.Failure(ProviderError.PermissionDenied)
            else -> { repository.toggleReaction(remote, source.id, reaction); CoreResult.Success(CommandReceipt.Accepted) }
        }
    }
    override suspend fun history(chat: CoreChatId, command: HistoryCommand) = guarded(chat) { remote ->
        when (command) {
            HistoryCommand.Open -> repository.openConversation(remote)
            HistoryCommand.Close -> repository.closeConversation(remote)
            HistoryCommand.Older -> repository.loadOlder(remote)
            HistoryCommand.Newer -> repository.loadNewer(remote)
            HistoryCommand.Latest -> repository.latest(remote)
        }
        CoreResult.Success(CommandReceipt.Accepted)
    }
    override fun loadHistory(chat: CoreChatId, command: HistoryCommand): Flow<CoreHistoryEvent> = flow {
        val remote = TelegramIds.remoteChat(chat)
        if (currentAccount() != chat.accountId || remote == null) {
            emit(CoreHistoryEvent(chat, command, CoreHistoryStage.Failed, error = ProviderError.AccountUnavailable)); return@flow
        }
        emit(CoreHistoryEvent(chat, command, CoreHistoryStage.Accepted))
        val result = repository.historyOperation(remote, command) { emit(CoreHistoryEvent(chat, command, CoreHistoryStage.Loading)) }
        if (currentAccount() != chat.accountId) { emit(CoreHistoryEvent(chat, command, CoreHistoryStage.Canceled)); return@flow }
        fun id(value: Long?) = value?.takeIf { it != 0L }?.let { TelegramIds.message(chat, it) }
        emit(CoreHistoryEvent(chat, command, result.stage, id(result.oldest), id(result.newest),
            id(result.state.unreadMessageId.takeIf { result.state.chatId == remote }), result.state.hasMore, result.state.hasNewer, result.error))
    }.flowOn(reducerDispatcher)
    override suspend fun canForward(messages: List<CoreMessageRef>): CoreResult<Boolean> {
        val chat = messages.firstOrNull()?.id?.chatId ?: return CoreResult.Failure(ProviderError.InvalidSelection)
        return guarded(chat) { remote ->
            if (messages.size !in 1..100 || messages.any { it.id.chatId != chat || it.origin != CoreMessageOrigin.Provider || resolve(it) == null })
                CoreResult.Failure(ProviderError.InvalidSelection)
            else repository.canForward(remote, messages.map { TelegramIds.remoteMessage(it.id)!! })
        }
    }
    override suspend fun forward(target: CoreChatId, messages: List<CoreMessageRef>) = guarded(target) { destination ->
        val source = messages.firstOrNull()?.id?.chatId
        if (source == null || source.accountId != target.accountId || messages.size !in 1..100 || messages.map { it.id }.distinct().size != messages.size ||
            messages.any { it.id.chatId != source || it.origin != CoreMessageOrigin.Provider || resolve(it) == null }) CoreResult.Failure(ProviderError.InvalidSelection)
        else sendResult(repository.forwardMessages(TelegramIds.remoteChat(source)!!, messages.map { TelegramIds.remoteMessage(it.id)!! }, destination))
    }
    private fun reply(chat: CoreChatId, reply: CoreMessageId?): Boolean = reply == null || (reply.chatId == chat && TelegramIds.remoteMessage(reply) != null)
    override suspend fun sendPhotos(chat: CoreChatId, photos: List<UploadPhoto>, caption: CoreText, album: Boolean, replyTo: CoreMessageId?) = guarded(chat) { remote ->
        if (!reply(chat, replyTo)) CoreResult.Failure(ProviderError.InvalidIdentity)
        else if (!caption.hasValidEntities()) CoreResult.Failure(ProviderError.InvalidFormatting)
        else {
            val prepared = photos.mapIndexed { index, photo -> photo.copy(customEmoji = emptyList(), captionEntities = if (index == 0) caption.entities else emptyList()) }
            val result = repository.sendPhotos(remote, prepared, caption.text, album, replyTo?.let(TelegramIds::remoteMessage))
            val status = sendResult(result.result)
            CoreResult.Success(CoreMediaSubmission(result.accepted, error = (status as? CoreResult.Failure)?.error))
        }
    }
    override suspend fun sendExpression(chat: CoreChatId, expression: CoreExpression, replyTo: CoreMessageId?) = guarded(chat) { remote ->
        if (!reply(chat, replyTo)) return@guarded CoreResult.Failure(ProviderError.InvalidIdentity)
        fun file(value: String) = value.toIntOrNull()?.takeIf { it > 0 && it.toString() == value }
        val content = when (expression) {
            is CoreExpression.Sticker -> ExpressionMessage.Sticker(file(expression.remoteFileId) ?: return@guarded CoreResult.Failure(ProviderError.FileUnavailable), expression.width, expression.height, expression.emoji)
            is CoreExpression.Animation -> ExpressionMessage.Animation(file(expression.remoteFileId) ?: return@guarded CoreResult.Failure(ProviderError.FileUnavailable), expression.width, expression.height, expression.duration)
            is CoreExpression.Inline -> ExpressionMessage.Inline(expression.queryId.toLongOrNull() ?: return@guarded CoreResult.Failure(ProviderError.InvalidIdentity), expression.resultId)
            is CoreExpression.Text -> {
                if (!expression.content.hasValidEntities()) return@guarded CoreResult.Failure(ProviderError.InvalidFormatting)
                val editId = expression.editId
                if (editId != null && (editId.chatId != chat || resolve(CoreMessageRef(editId)) == null))
                    return@guarded CoreResult.Failure(ProviderError.MessageNotFound)
                ExpressionMessage.Text(expression.content.text, emptyList(), expression.editId?.let(TelegramIds::remoteMessage), expression.content.entities)
            }
        }
        sendResult(repository.sendExpression(remote, content, replyTo?.let(TelegramIds::remoteMessage)))
    }
    override suspend fun sendVoice(chat: CoreChatId, clip: VoiceClip, replyTo: CoreMessageId?) = guarded(chat) { remote ->
        if (!reply(chat, replyTo)) CoreResult.Failure(ProviderError.InvalidIdentity)
        else sendResult(repository.sendVoice(remote, clip, replyTo?.let(TelegramIds::remoteMessage)))
    }
    override suspend fun sendVideoNote(chat: CoreChatId, clip: VideoNoteClip, replyTo: CoreMessageId?) = guarded(chat) { remote ->
        if (!reply(chat, replyTo)) CoreResult.Failure(ProviderError.InvalidIdentity) else {
            val result = repository.sendVideoNote(remote, clip, replyTo?.let(TelegramIds::remoteMessage))
            val error = (sendResult(result.result) as? CoreResult.Failure)?.error
            CoreResult.Success(CoreMediaSubmission(if (result.result == SendResult.Sent) 1 else 0, error = error,
                messageId = result.messageId.takeIf { it != 0L }?.let { TelegramIds.message(chat, it) }, remoteFileId = result.fileId.takeIf { it > 0 }?.toString()))
        }
    }
    override suspend fun cancelUpload(message: CoreMessageRef) = guarded(message.id.chatId) { remote ->
        val source = resolve(message)
        if (message.origin != CoreMessageOrigin.Provider || source == null || source.delivery !in listOf(Delivery.Sending, Delivery.Failed) ||
            source.media?.kind !in listOf(MediaKind.Photo, MediaKind.Document, MediaKind.VideoNote, MediaKind.Sticker, MediaKind.Animation)) CoreResult.Failure(ProviderError.PermissionDenied)
        else { repository.cancelPhotoSend(remote, source.id); CoreResult.Success(CommandReceipt.Accepted) }
    }
    override fun observeTransfers(chat: CoreChatId): Flow<CoreTransferUpdate> = flow {
        val previous = mutableMapOf<com.vector.core.identity.CoreMessageId, CoreTransferUpdate>()
        combine(repository.messages, mediaState?.invoke() ?: flowOf(MediaState())) { messages, media -> messages to media }.collect { (messages, media) ->
            if (currentAccount() != chat.accountId) { previous.clear(); return@collect }
            val visible = messages.filter { it.chatId.toString() == chat.remoteId && it.outgoing && !it.localCopy && it.media != null }
            val retained = mutableSetOf<com.vector.core.identity.CoreMessageId>()
            for (message in visible) {
                val file = media.files[message.media!!.file.id]?.takeIf { media.authenticated } ?: message.media!!.file
                val id = TelegramIds.message(chat, message.id); retained += id
                val stage = when {
                    message.delivery == Delivery.Failed -> CoreTransferStage.Failed
                    message.delivery in listOf(Delivery.Sent, Delivery.Read) -> CoreTransferStage.Sent
                    file.uploading -> CoreTransferStage.Uploading
                    else -> CoreTransferStage.Sending
                }
                val update = CoreTransferUpdate(id, stage, file.uploaded, file.size)
                if (previous[id] != update) { previous[id] = update; emit(update) }
            }
            previous.keys.retainAll(retained)
        }
    }
    override suspend fun markRead(chat: CoreChatId, messages: List<CoreMessageRef>) = guarded(chat) { remote ->
        if (messages.size !in 1..100 || messages.any { it.id.chatId != chat || it.origin != CoreMessageOrigin.Provider || resolve(it) == null })
            CoreResult.Failure(ProviderError.InvalidSelection)
        else { repository.viewMessages(remote, messages.map { TelegramIds.remoteMessage(it.id)!! }); CoreResult.Success(CommandReceipt.Accepted) }
    }
}
