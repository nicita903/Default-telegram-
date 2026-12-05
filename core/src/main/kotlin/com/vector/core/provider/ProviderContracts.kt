package com.vector.core.provider

import com.vector.core.identity.*
import com.vector.core.model.*
import com.vector.core.account.CoreAccount
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.Flow

enum class CoreCapability { Text, Media, Stickers, CustomEmoji, Animations, Reactions, Editing, Forwarding,
    Deletion, DeleteForEveryone, VoiceMessages, VoiceCalls, VideoCalls, Stories, MessagePinning, History, ReadReceipts }
data class ProviderCapabilities(val supported: Set<CoreCapability>) {
    operator fun contains(capability: CoreCapability) = capability in supported
}
enum class ProviderConnectionState { Disconnected, Connecting, Connected, Reconnecting, Unavailable }
enum class ProviderLifecycle { BorrowedApplicationSession }
enum class ProviderError { NetworkUnavailable, AuthenticationRequired, PermissionDenied, UnsupportedOperation,
    MessageNotFound, ChatNotFound, AccountUnavailable, ProviderUnavailable, RateLimited, ProviderFailure,
    InvalidIdentity, InvalidSelection, EmptyText, TextTooLong, OutcomeUnknown }
sealed interface CoreResult<out T> {
    data class Success<T>(val value: T) : CoreResult<T>
    data class Failure(val error: ProviderError, val publicMessage: String? = null) : CoreResult<Nothing>
}
/** Accepted means scheduled in the authoritative repository, never a delivery/read confirmation. */
enum class CommandReceipt { Submitted, Accepted }
data class CoreDeletePermissions(val forMe: Boolean, val forEveryone: Boolean)
data class CoreDeleteOutcome(val removed: Set<CoreMessageId>, val error: ProviderError? = null, val publicMessage: String? = null)
enum class HistoryCommand { Open, Close, Older, Newer, Latest }

interface MessagingProvider {
    val providerId: ProviderId
    val lifecycle: ProviderLifecycle get() = ProviderLifecycle.BorrowedApplicationSession
    val capabilities: ProviderCapabilities
    val connection: StateFlow<ProviderConnectionState>
    val accounts: StateFlow<List<CoreAccount>>
    /** Deferred operation failures. Only fixed/sanitized categories, never raw provider payloads. */
    val errors: Flow<ProviderError> get() = kotlinx.coroutines.flow.emptyFlow()
    fun observeChats(account: AccountId): Flow<List<CoreChat>>
    fun observeMessages(chat: CoreChatId): Flow<List<CoreMessage>>
}
interface TextMessaging {
    suspend fun sendText(chat: CoreChatId, text: String, replyTo: CoreMessageId?): CoreResult<CommandReceipt>
}
interface MessageEditing {
    suspend fun edit(message: CoreMessageRef, text: String): CoreResult<CommandReceipt>
}
interface MessageDeletion {
    suspend fun deletionPermissions(chat: CoreChatId, messages: List<CoreMessageRef>): CoreResult<CoreDeletePermissions>
    suspend fun delete(chat: CoreChatId, messages: List<CoreMessageRef>, forEveryone: Boolean): CoreResult<CoreDeleteOutcome>
}
interface MessageReactions {
    suspend fun react(message: CoreMessageRef, reaction: String): CoreResult<CommandReceipt>
}
interface MessageForwarding {
    suspend fun forward(target: CoreChatId, messages: List<CoreMessageRef>): CoreResult<CommandReceipt>
}
interface ConversationCommands {
    suspend fun history(chat: CoreChatId, command: HistoryCommand): CoreResult<CommandReceipt>
    suspend fun markRead(chat: CoreChatId, messages: List<CoreMessageRef>): CoreResult<CommandReceipt>
}
