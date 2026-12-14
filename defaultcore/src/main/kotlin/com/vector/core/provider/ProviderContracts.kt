package com.vector.core.provider

import com.vector.core.identity.*
import com.vector.core.model.*
import com.vector.core.account.CoreAccount
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.Flow

enum class CoreCapability { Text, Media, Stickers, CustomEmoji, Animations, Reactions, Editing, Forwarding,
    Deletion, DeleteForEveryone, VoiceMessages, VoiceCalls, VideoCalls, Stories, MessagePinning, History, ReadReceipts,
    Photos, Videos, VideoNotes, FormattedText, InlineResults, UploadCancellation, PublicDiscovery }
data class ProviderCapabilities(val supported: Set<CoreCapability>) {
    operator fun contains(capability: CoreCapability) = capability in supported
}
enum class ProviderConnectionState { Disconnected, Connecting, Connected, Reconnecting, Unavailable }
enum class ProviderLifecycle { BorrowedApplicationSession }
enum class ProviderError { NetworkUnavailable, AuthenticationRequired, PermissionDenied, UnsupportedOperation,
    MessageNotFound, ChatNotFound, AccountUnavailable, ProviderUnavailable, RateLimited, ProviderFailure,
    InvalidIdentity, InvalidSelection, EmptyText, TextTooLong, OutcomeUnknown, InvalidFormatting, UnsupportedMedia,
    FileUnavailable, UploadFailed, Busy }
/** Fixed UI descriptions; never native error text or message/file contents. */
fun ProviderError.description(): String = when (this) {
    ProviderError.NetworkUnavailable -> "The network is unavailable. Check your connection."
    ProviderError.AuthenticationRequired, ProviderError.AccountUnavailable -> "This account is unavailable. Reopen the conversation after signing in."
    ProviderError.PermissionDenied -> "Telegram does not permit this operation. Check message and chat permissions."
    ProviderError.RateLimited -> "Telegram has limited this operation. Wait before trying again."
    ProviderError.FileUnavailable -> "The prepared file is unavailable. Select or record it again."
    ProviderError.UploadFailed -> "The upload failed. Check its current state before retrying."
    ProviderError.UnsupportedMedia -> "This media type is not supported by this sender."
    ProviderError.UnsupportedOperation -> "This operation is not supported by this provider."
    ProviderError.OutcomeUnknown -> "The outcome is unknown. Check the destination before retrying; messages may already have been accepted."
    ProviderError.InvalidFormatting -> "The text formatting is invalid. Edit the text and try again."
    ProviderError.MessageNotFound -> "The message is no longer available."
    ProviderError.ChatNotFound -> "This conversation is unavailable."
    ProviderError.Busy -> "Another operation is in progress."
    else -> "The operation was not confirmed. Check the conversation and permissions before retrying."
}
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
    val privacyCapabilities: Set<com.vector.core.ghost.PrivacyCapability> get() = emptySet()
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
data class PublicChatMatch(val chat: CoreChat, val username: String? = null) {
    override fun toString() = "PublicChatMatch([redacted])"
}
interface PublicChatDiscovery {
    suspend fun discover(account: AccountId, query: String): CoreResult<List<PublicChatMatch>>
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
    suspend fun canForward(messages: List<CoreMessageRef>): CoreResult<Boolean>
    suspend fun forward(target: CoreChatId, messages: List<CoreMessageRef>): CoreResult<CommandReceipt>
}
interface ConversationCommands {
    suspend fun history(chat: CoreChatId, command: HistoryCommand): CoreResult<CommandReceipt>
    suspend fun markRead(chat: CoreChatId, messages: List<CoreMessageRef>): CoreResult<CommandReceipt>
}
