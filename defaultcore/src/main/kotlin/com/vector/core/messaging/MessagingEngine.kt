package com.vector.core.messaging

import com.vector.core.account.*
import com.vector.core.identity.*
import com.vector.core.model.*
import com.vector.core.provider.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.*

/** Local routing/aggregation only. Never owns a transport, history cache or synchronization job. */
@OptIn(ExperimentalCoroutinesApi::class)
class MessagingEngine(
    private val registry: ProviderRegistry, val accounts: AccountManager, val diagnostics: CoreDiagnostics, scope: CoroutineScope,
) {
    private fun <T> failure(error: ProviderError): CoreResult<T> {
        diagnostics.error(error)
        return CoreResult.Failure(error)
    }
    /** Snapshot for action visibility. Chat/message permissions still apply and dispatch rechecks access. */
    fun supports(account: AccountId, capability: CoreCapability): Boolean =
        registry[account.providerId]?.let { it.accessError(account, capability) == null } ?: false

    private fun MessagingProvider.accessError(account: AccountId, capability: CoreCapability): ProviderError? {
        val active = accounts.value.firstOrNull { it.id == account } ?: return ProviderError.AccountUnavailable
        if (active.authentication != AccountAuthentication.Authorized) return ProviderError.AuthenticationRequired
        if (capability !in capabilities || capability !in active.capabilities) return ProviderError.UnsupportedOperation
        val implemented = when (capability) {
            CoreCapability.Text -> this is TextMessaging
            CoreCapability.Editing -> this is MessageEditing
            CoreCapability.Deletion, CoreCapability.DeleteForEveryone -> this is MessageDeletion
            CoreCapability.Reactions -> this is MessageReactions
            CoreCapability.Forwarding -> this is MessageForwarding
            CoreCapability.Photos -> this is PhotoMessaging
            CoreCapability.Stickers, CoreCapability.Animations, CoreCapability.InlineResults,
            CoreCapability.FormattedText, CoreCapability.CustomEmoji -> this is ExpressionMessaging
            CoreCapability.VoiceMessages -> this is VoiceMessaging
            CoreCapability.VideoNotes -> this is VideoNoteMessaging
            CoreCapability.UploadCancellation -> this is UploadOperations
            CoreCapability.PublicDiscovery -> this is PublicChatDiscovery
            CoreCapability.History -> this is ConversationCommands || this is HistoryOperations
            CoreCapability.ReadReceipts -> this is ConversationCommands
            CoreCapability.Media, CoreCapability.Videos, CoreCapability.VoiceCalls,
            CoreCapability.VideoCalls, CoreCapability.Stories, CoreCapability.MessagePinning -> false
        }
        return if (implemented) null else ProviderError.UnsupportedOperation
    }

    private suspend fun <T> route(account: AccountId, capability: CoreCapability, block: suspend (MessagingProvider) -> CoreResult<T>): CoreResult<T> {
        val provider = registry[account.providerId] ?: return failure(ProviderError.ProviderUnavailable)
        provider.accessError(account, capability)?.let { return failure(it) }
        val result = try { block(provider) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { CoreResult.Failure(ProviderError.ProviderFailure) }
        if (result is CoreResult.Failure) diagnostics.error(result.error)
        return result
    }
    fun observeChats(account: AccountId): Flow<List<CoreChat>> = registry.providers.flatMapLatest { providers ->
        providers[account.providerId]?.observeChats(account)?.map { rows ->
            if (rows.all { it.accountId == account }) rows else rows.filter { it.accountId == account }
        } ?: flowOf(emptyList())
    }.let(diagnostics::observe)
    suspend fun discoverPublicChats(account: AccountId, query: String): CoreResult<List<PublicChatMatch>> =
        route(account, CoreCapability.PublicDiscovery) { provider ->
            val discovery = provider as? PublicChatDiscovery ?: return@route failure(ProviderError.UnsupportedOperation)
            when (val result = discovery.discover(account, query)) {
                is CoreResult.Failure -> result
                is CoreResult.Success -> CoreResult.Success(result.value.filter { it.chat.accountId == account }.distinctBy { it.chat.id })
            }
        }
    fun observeMessages(chat: CoreChatId): Flow<List<CoreMessage>> = registry.providers.flatMapLatest { providers ->
        providers[chat.accountId.providerId]?.observeMessages(chat)?.map { rows ->
            if (rows.all { it.id.chatId == chat }) rows else rows.filter { it.id.chatId == chat }
        } ?: flowOf(emptyList())
    }.let(diagnostics::observe)
    fun observeErrors(account: AccountId): Flow<ProviderError> = registry.providers.flatMapLatest { providers ->
        providers[account.providerId]?.let { provider -> provider.errors.filter { provider.accounts.value.any { it.id == account } } }
            ?: emptyFlow()
    }.onEach(diagnostics::error)

    private data class OrderKey(val id: CoreChatId, val pinned: Boolean, val archived: Boolean, val date: Long?, val index: Int)
    /** One subscription per authorized account; connection/profile changes do not resubscribe. */
    val chats: StateFlow<List<CoreChat>> = combine(
        accounts.accounts.map { rows -> rows.filter { it.authentication == AccountAuthentication.Authorized }.map { it.id } }.distinctUntilChanged(),
        registry.providers,
    ) { ids, providers -> ids.mapNotNull { id -> providers[id.providerId]?.let { id to it } } }
        .flatMapLatest { owners ->
            if (owners.isEmpty()) flowOf(emptyList()) else if (owners.size == 1) {
                val (account, provider) = owners.single()
                provider.observeChats(account).map { rows ->
                    val seen = HashSet<CoreChatId>(rows.size)
                    if (rows.all { it.accountId == account && seen.add(it.id) }) rows
                    else rows.filter { it.accountId == account }.distinctBy { it.id }
                }
            } else {
                var previousKeys = emptyList<OrderKey>()
                var previousOrder = emptyList<CoreChatId>()
                combine(owners.map { (id, provider) -> provider.observeChats(id).map { rows -> rows.filter { it.id.accountId == id } } }) { lists ->
                    val rows = lists.flatMap { it }.distinctBy { it.id }
                    if (owners.size == 1) rows // Retain provider ordering exactly for today's Telegram account.
                    else {
                        val keys = rows.mapIndexed { index, chat -> OrderKey(chat.id, chat.pinned, chat.archived, chat.lastActivityEpochSeconds, index) }
                        if (keys != previousKeys) {
                            previousOrder = keys.sortedWith(compareBy<OrderKey> { it.archived }.thenByDescending { it.pinned }
                                .thenByDescending { it.date ?: 0L }.thenBy { it.index }).map { it.id }
                            previousKeys = keys
                        }
                        val byId = rows.associateBy { it.id }
                        previousOrder.mapNotNull(byId::get)
                    }
                }
            }
        }.distinctUntilChanged().let(diagnostics::observe).stateIn(scope, SharingStarted.WhileSubscribed(0, 0), emptyList())

    suspend fun sendText(chat: CoreChatId, text: String, replyTo: CoreMessageId? = null): CoreResult<CommandReceipt> {
        if (replyTo != null && replyTo.chatId != chat) return failure(ProviderError.InvalidIdentity)
        return route(chat.accountId, CoreCapability.Text) { provider ->
            (provider as? TextMessaging)?.sendText(chat, text, replyTo) ?: CoreResult.Failure(ProviderError.UnsupportedOperation)
        }
    }
    suspend fun edit(message: CoreMessageRef, text: String): CoreResult<CommandReceipt> {
        if (message.origin != CoreMessageOrigin.Provider) return failure(ProviderError.PermissionDenied)
        return route(message.id.chatId.accountId, CoreCapability.Editing) {
            (it as? MessageEditing)?.edit(message, text) ?: CoreResult.Failure(ProviderError.UnsupportedOperation)
        }
    }
    private fun validSelection(chat: CoreChatId, messages: List<CoreMessageRef>) =
        messages.size in 1..100 && messages.all { it.id.chatId == chat } && messages.map { it.id }.distinct().size == messages.size
    suspend fun deletionPermissions(chat: CoreChatId, messages: List<CoreMessageRef>): CoreResult<CoreDeletePermissions> {
        if (!validSelection(chat, messages)) return failure(ProviderError.InvalidSelection)
        return route(chat.accountId, CoreCapability.Deletion) {
            (it as? MessageDeletion)?.deletionPermissions(chat, messages) ?: CoreResult.Failure(ProviderError.UnsupportedOperation)
        }
    }
    suspend fun delete(chat: CoreChatId, messages: List<CoreMessageRef>, forEveryone: Boolean): CoreResult<CoreDeleteOutcome> {
        if (!validSelection(chat, messages)) return failure(ProviderError.InvalidSelection)
        if (forEveryone && messages.none { it.origin == CoreMessageOrigin.Provider }) return failure(ProviderError.PermissionDenied)
        return route(chat.accountId, if (forEveryone) CoreCapability.DeleteForEveryone else CoreCapability.Deletion) {
            (it as? MessageDeletion)?.delete(chat, messages, forEveryone) ?: CoreResult.Failure(ProviderError.UnsupportedOperation)
        }
    }
    suspend fun react(message: CoreMessageRef, reaction: String): CoreResult<CommandReceipt> {
        if (message.origin != CoreMessageOrigin.Provider) return failure(ProviderError.PermissionDenied)
        return route(message.id.chatId.accountId, CoreCapability.Reactions) {
            (it as? MessageReactions)?.react(message, reaction) ?: CoreResult.Failure(ProviderError.UnsupportedOperation)
        }
    }
    suspend fun forward(target: CoreChatId, messages: List<CoreMessageRef>): CoreResult<CommandReceipt> {
        if (messages.isEmpty() || !validSelection(messages.first().id.chatId, messages) || messages.any { it.id.chatId.accountId != target.accountId || it.origin != CoreMessageOrigin.Provider })
            return failure(ProviderError.InvalidSelection)
        return route(target.accountId, CoreCapability.Forwarding) {
            (it as? MessageForwarding)?.forward(target, messages) ?: CoreResult.Failure(ProviderError.UnsupportedOperation)
        }
    }
    suspend fun canForward(messages: List<CoreMessageRef>): CoreResult<Boolean> {
        if (messages.isEmpty() || !validSelection(messages.first().id.chatId, messages) || messages.any { it.origin != CoreMessageOrigin.Provider }) return failure(ProviderError.InvalidSelection)
        return route(messages.first().id.chatId.accountId, CoreCapability.Forwarding) {
            (it as? MessageForwarding)?.canForward(messages) ?: CoreResult.Failure(ProviderError.UnsupportedOperation)
        }
    }
    private fun validReply(chat: CoreChatId, reply: CoreMessageId?) = reply == null || reply.chatId == chat
    suspend fun sendPhotos(chat: CoreChatId, photos: List<com.vector.core.media.UploadPhoto>, caption: CoreText,
        album: Boolean, replyTo: CoreMessageId? = null): CoreResult<CoreMediaSubmission> {
        if (!validReply(chat, replyTo)) return failure(ProviderError.InvalidIdentity)
        if (!caption.hasValidEntities()) return failure(ProviderError.InvalidFormatting)
        return route(chat.accountId, CoreCapability.Photos) {
            (it as? PhotoMessaging)?.sendPhotos(chat, photos, caption, album, replyTo) ?: CoreResult.Failure(ProviderError.UnsupportedOperation)
        }
    }
    suspend fun sendExpression(chat: CoreChatId, expression: CoreExpression, replyTo: CoreMessageId? = null): CoreResult<CommandReceipt> {
        if (!validReply(chat, replyTo)) return failure(ProviderError.InvalidIdentity)
        val capability = when (expression) {
            is CoreExpression.Sticker -> CoreCapability.Stickers
            is CoreExpression.Animation -> CoreCapability.Animations
            is CoreExpression.Inline -> CoreCapability.InlineResults
            is CoreExpression.Text -> {
                if (!expression.content.hasValidEntities()) return failure(ProviderError.InvalidFormatting)
                if (expression.editId != null && expression.editId.chatId != chat) return failure(ProviderError.InvalidIdentity)
                if (expression.content.entities.any { it.type == "customEmoji" }) CoreCapability.CustomEmoji else CoreCapability.FormattedText
            }
        }
        return route(chat.accountId, capability) {
            (it as? ExpressionMessaging)?.sendExpression(chat, expression, replyTo) ?: CoreResult.Failure(ProviderError.UnsupportedOperation)
        }
    }
    suspend fun sendVoice(chat: CoreChatId, clip: com.vector.core.audio.VoiceClip, replyTo: CoreMessageId? = null): CoreResult<CommandReceipt> {
        if (!validReply(chat, replyTo)) return failure(ProviderError.InvalidIdentity)
        return route(chat.accountId, CoreCapability.VoiceMessages) {
            (it as? VoiceMessaging)?.sendVoice(chat, clip, replyTo) ?: CoreResult.Failure(ProviderError.UnsupportedOperation)
        }
    }
    suspend fun sendVideoNote(chat: CoreChatId, clip: com.vector.core.media.VideoNoteClip, replyTo: CoreMessageId? = null): CoreResult<CoreMediaSubmission> {
        if (!validReply(chat, replyTo)) return failure(ProviderError.InvalidIdentity)
        return route(chat.accountId, CoreCapability.VideoNotes) {
            (it as? VideoNoteMessaging)?.sendVideoNote(chat, clip, replyTo) ?: CoreResult.Failure(ProviderError.UnsupportedOperation)
        }
    }
    suspend fun cancelUpload(message: CoreMessageRef): CoreResult<CommandReceipt> {
        if (message.origin != CoreMessageOrigin.Provider) return failure(ProviderError.PermissionDenied)
        return route(message.id.chatId.accountId, CoreCapability.UploadCancellation) {
            (it as? UploadOperations)?.cancelUpload(message) ?: CoreResult.Failure(ProviderError.UnsupportedOperation)
        }
    }
    fun observeTransfers(chat: CoreChatId): Flow<CoreTransferUpdate> = registry.providers.flatMapLatest { providers ->
        (providers[chat.accountId.providerId] as? UploadOperations)?.observeTransfers(chat) ?: emptyFlow()
    }.let(diagnostics::observe)
    fun loadHistory(chat: CoreChatId, command: HistoryCommand): Flow<CoreHistoryEvent> = flow {
        when (val provider = route(chat.accountId, CoreCapability.History) {
            if (it is HistoryOperations) CoreResult.Success(it) else CoreResult.Failure(ProviderError.UnsupportedOperation)
        }) {
            is CoreResult.Failure -> emit(CoreHistoryEvent(chat, command, CoreHistoryStage.Failed, error = provider.error))
            is CoreResult.Success -> emitAll(provider.value.loadHistory(chat, command).catch { failure ->
                if (failure is CancellationException) throw failure
                diagnostics.error(ProviderError.ProviderFailure)
                emit(CoreHistoryEvent(chat, command, CoreHistoryStage.Failed, error = ProviderError.ProviderFailure))
            })
        }
    }.let(diagnostics::observe)
    suspend fun history(chat: CoreChatId, command: HistoryCommand): CoreResult<CommandReceipt> = route(chat.accountId, CoreCapability.History) {
        (it as? ConversationCommands)?.history(chat, command) ?: CoreResult.Failure(ProviderError.UnsupportedOperation)
    }
    suspend fun markRead(chat: CoreChatId, messages: List<CoreMessageRef>): CoreResult<CommandReceipt> {
        if (!validSelection(chat, messages)) return failure(ProviderError.InvalidSelection)
        if (messages.any { it.origin != CoreMessageOrigin.Provider }) return failure(ProviderError.PermissionDenied)
        return route(chat.accountId, CoreCapability.ReadReceipts) {
            (it as? ConversationCommands)?.markRead(chat, messages) ?: CoreResult.Failure(ProviderError.UnsupportedOperation)
        }
    }
    data class DiagnosticSnapshot(val registeredProviders: Int, val activeAccounts: Int,
        val connections: Map<ProviderId, ProviderConnectionState>, val counters: CoreDiagnostics.Snapshot)
    fun diagnosticSnapshot() = DiagnosticSnapshot(registry.providers.value.size, accounts.active().size,
        registry.providers.value.mapValues { it.value.connection.value }, diagnostics.snapshot())
}
