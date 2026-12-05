package com.vector.messenger.telegram.provider

import com.vector.core.*
import com.vector.core.account.*
import com.vector.core.auth.*
import com.vector.core.identity.*
import com.vector.core.model.*
import com.vector.core.messaging.CoreDiagnostics
import com.vector.core.profile.*
import com.vector.core.provider.*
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
) : MessagingProvider, TextMessaging, MessageEditing, MessageDeletion, MessageReactions, ConversationCommands {
    override val providerId = TelegramIds.provider
    override val capabilities = ProviderCapabilities(setOf(CoreCapability.Text, CoreCapability.Editing,
        CoreCapability.Deletion, CoreCapability.DeleteForEveryone, CoreCapability.Reactions, CoreCapability.History, CoreCapability.ReadReceipts))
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
            if (binding == null) flowOf(emptyList()) else flow {
                // Cache by source identity; holds only the current bounded window/list.
                val cache = java.util.IdentityHashMap<S, T>()
                source.collect { rows ->
                    // Capture on the existing reducer scope, map off Main, then revalidate.
                    // A logout/window change during mapping must not republish stale or demo rows.
                    if (currentAccount() != binding.account || repository.status.value.session != binding.session) return@collect
                    val started = System.nanoTime()
                    val (next, nextCache) = withContext(projectionDispatcher) {
                        val nextCache = java.util.IdentityHashMap<S, T>(rows.size)
                        val next = rows.map { row -> (cache[row] ?: map(row, binding.account)).also { nextCache[row] = it } }
                        next to nextCache
                    }
                    if (currentAccount() != binding.account || repository.status.value.session != binding.session || source.value !== rows) return@collect
                    cache.clear(); cache.putAll(nextCache)
                    diagnostics.projected(started)
                    emit(next)
                }
            }
        }
    private val chats = project(repository.chats) { chat, account -> chat.toCore(account) }
        .stateIn(scope, SharingStarted.WhileSubscribed(0, 0), emptyList())
    private val messages = project(repository.messages) { message, account -> message.toCore(account) }
        .stateIn(scope, SharingStarted.WhileSubscribed(0, 0), emptyList())
    override val errors = merge(repository.reactionError, repository.history.map { it.error }, repository.status.map { it.error })
        .filterNotNull().map { ProviderError.ProviderFailure }
    override fun observeChats(account: AccountId): Flow<List<CoreChat>> = combine(accountIds, chats) { _, rows ->
        if (currentAccount() == account) rows.filter { it.accountId == account } else emptyList()
    }.distinctUntilChanged()
    override fun observeMessages(chat: CoreChatId): Flow<List<CoreMessage>> = combine(accountIds, messages) { _, rows ->
        if (currentAccount() == chat.accountId && TelegramIds.remoteChat(chat) != null) rows.filter { it.id.chatId == chat } else emptyList()
    }.distinctUntilChanged()
    fun currentAccount(): AccountId? = accountIds.value?.takeIf {
        authentication.state.value.step == AuthStep.Ready && repository.status.value.live
    }?.let(TelegramIds::account)

    private suspend fun <T> guarded(chat: CoreChatId, block: suspend (Long) -> CoreResult<T>): CoreResult<T> = withContext(reducerDispatcher) {
        if (currentAccount() != chat.accountId) return@withContext CoreResult.Failure(ProviderError.AccountUnavailable)
        val remote = TelegramIds.remoteChat(chat) ?: return@withContext CoreResult.Failure(ProviderError.InvalidIdentity)
        val session = repository.status.value.session
        val result = try { block(remote) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { CoreResult.Failure(ProviderError.ProviderFailure) }
        if (session != repository.status.value.session || currentAccount() != chat.accountId)
            CoreResult.Failure(ProviderError.AccountUnavailable) else result
    }
    private fun sendResult(result: SendResult): CoreResult<CommandReceipt> = when (result) {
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
        return repository.messages.value.firstOrNull { it.id == id && it.chatId.toString() == ref.id.chatId.remoteId }?.takeIf {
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
    override suspend fun markRead(chat: CoreChatId, messages: List<CoreMessageRef>) = guarded(chat) { remote ->
        if (messages.size !in 1..100 || messages.any { it.id.chatId != chat || it.origin != CoreMessageOrigin.Provider || resolve(it) == null })
            CoreResult.Failure(ProviderError.InvalidSelection)
        else { repository.viewMessages(remote, messages.map { TelegramIds.remoteMessage(it.id)!! }); CoreResult.Success(CommandReceipt.Accepted) }
    }
}
