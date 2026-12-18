package com.vector.messenger.signal

import com.vector.core.account.*
import com.vector.core.identity.AccountId
import com.vector.core.identity.CoreChatId
import com.vector.core.identity.ProviderId
import com.vector.core.model.*
import com.vector.core.identity.CoreMessageId
import com.vector.core.ghost.PrivacyCapability
import com.vector.core.provider.*
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf

internal object SignalProvider : MessagingProvider, TextMessaging, MessageEditing, MessageReactions {
    override val providerId = ProviderId("signal")
    @Volatile private var inbox: SignalInbox? = null
    override val capabilities get() = ProviderCapabilities(if (inbox != null) setOf(CoreCapability.Text, CoreCapability.Editing, CoreCapability.Reactions) else emptySet())
    override val privacyCapabilities = setOf(PrivacyCapability.Typing, PrivacyCapability.ReadReporting)
    private val status = MutableStateFlow(ProviderConnectionState.Unavailable)
    override val connection = status.asStateFlow()
    private val devices = MutableStateFlow(emptyList<CoreAccount>())
    override val accounts = devices.asStateFlow()

    fun verified(localId: String?, active: SignalInbox? = null) {
        inbox = active
        status.value = if (active == null) ProviderConnectionState.Unavailable else ProviderConnectionState.Disconnected
        devices.value = if (localId == null) emptyList() else listOf(CoreAccount(
            AccountId(providerId, localId), "Signal", AccountStatus.valueOf(status.value.name),
            status.value, AccountAuthentication.Authorized, null, capabilities
        ))
    }

    fun state(value: ProviderConnectionState) {
        status.value = value
        devices.value = devices.value.map { it.copy(connection = value, status = AccountStatus.valueOf(value.name)) }
    }

    override suspend fun sendText(chat: CoreChatId, text: String, replyTo: CoreMessageId?) =
        inbox?.send(chat, text, replyTo) ?: CoreResult.Failure(ProviderError.AccountUnavailable)

    override suspend fun edit(message: CoreMessageRef, text: String): CoreResult<CommandReceipt> =
        if (message.origin == CoreMessageOrigin.Provider && inbox?.edit(message.id, text) == true)
            CoreResult.Success(CommandReceipt.Accepted) else CoreResult.Failure(ProviderError.PermissionDenied)

    override suspend fun react(message: CoreMessageRef, reaction: String): CoreResult<CommandReceipt> =
        if (message.origin == CoreMessageOrigin.Provider && inbox?.react(message.id, reaction) == true)
            CoreResult.Success(CommandReceipt.Accepted) else CoreResult.Failure(ProviderError.PermissionDenied)

    override fun observeChats(account: AccountId) = inbox?.takeIf { it.account == account }?.peers?.map { peers ->
        peers.filter { it.last > 0 }.map { CoreChat(it.id, it.name, it.preview, "", it.unread, it.pinned, false, it.last,
            CoreChatType.Direct, null, it.last / 1000, CoreChatPermissions(!it.changed && !it.expires, false, false, false)) }
    } ?: flowOf(emptyList())

    override fun observeMessages(chat: CoreChatId) = inbox?.takeIf { it.account == chat.accountId }?.page?.map { page ->
        val no = CorePermission.Denied
        if (page.peer != chat.remoteId) emptyList() else page.rows.map { row ->
            CoreMessage(CoreMessageId(chat, row.id), CoreMessageSender(null, CoreMessageSender.Kind.User),
                CoreMessageContent.Text(CoreText(row.body)), row.outgoing, row.timestamp / 1000,
                when (row.status) {
                    SignalStatus.Sending -> CoreMessageStatus.Pending
                    SignalStatus.Delivered -> CoreMessageStatus.Delivered
                    else -> CoreMessageStatus.valueOf(row.status.name)
                }, CoreMessageOrigin.Provider, row.replyId?.let { CoreMessageId(chat, it) }, null, emptyList(),
                CoreMessagePermissions(no, no, no, no))
        }
    } ?: flowOf(emptyList())
}
