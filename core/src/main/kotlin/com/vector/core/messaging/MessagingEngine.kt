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
    private suspend fun <T> route(account: AccountId, capability: CoreCapability, block: suspend (MessagingProvider) -> CoreResult<T>): CoreResult<T> {
        val provider = registry[account.providerId] ?: return failure(ProviderError.ProviderUnavailable)
        val active = provider.accounts.value.firstOrNull { it.id == account } ?: return failure(ProviderError.AccountUnavailable)
        if (active.authentication != AccountAuthentication.Authorized) return failure(ProviderError.AuthenticationRequired)
        if (capability !in provider.capabilities || capability !in active.capabilities) return failure(ProviderError.UnsupportedOperation)
        val result = try { block(provider) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { CoreResult.Failure(ProviderError.ProviderFailure) }
        if (result is CoreResult.Failure) diagnostics.error(result.error)
        return result
    }
    fun observeChats(account: AccountId): Flow<List<CoreChat>> = registry.providers.flatMapLatest { providers ->
        providers[account.providerId]?.observeChats(account) ?: flowOf(emptyList())
    }.let(diagnostics::observe)
    fun observeMessages(chat: CoreChatId): Flow<List<CoreMessage>> = registry.providers.flatMapLatest { providers ->
        providers[chat.accountId.providerId]?.observeMessages(chat) ?: flowOf(emptyList())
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
            if (owners.isEmpty()) flowOf(emptyList()) else {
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
        if (messages.isEmpty() || messages.any { it.id.chatId.accountId != target.accountId || it.origin != CoreMessageOrigin.Provider })
            return failure(ProviderError.InvalidSelection)
        return route(target.accountId, CoreCapability.Forwarding) {
            (it as? MessageForwarding)?.forward(target, messages) ?: CoreResult.Failure(ProviderError.UnsupportedOperation)
        }
    }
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
