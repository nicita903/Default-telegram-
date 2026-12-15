package com.vector.messenger.signal

import com.vector.core.account.*
import com.vector.core.identity.AccountId
import com.vector.core.identity.CoreChatId
import com.vector.core.identity.ProviderId
import com.vector.core.model.CoreChat
import com.vector.core.model.CoreMessage
import com.vector.core.provider.MessagingProvider
import com.vector.core.provider.ProviderCapabilities
import com.vector.core.provider.ProviderConnectionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf

/** A verified device is authorized but has no live messaging connection in Phase 2. */
internal object SignalProvider : MessagingProvider {
    override val providerId = ProviderId("signal")
    override val capabilities = ProviderCapabilities(emptySet())
    override val connection = MutableStateFlow(ProviderConnectionState.Unavailable).asStateFlow()
    private val devices = MutableStateFlow(emptyList<CoreAccount>())
    override val accounts = devices.asStateFlow()

    fun verified(localId: String?) {
        devices.value = if (localId == null) emptyList() else listOf(CoreAccount(
            AccountId(providerId, localId), "Signal", AccountStatus.Unavailable,
            ProviderConnectionState.Unavailable, AccountAuthentication.Authorized, null, capabilities
        ))
    }

    override fun observeChats(account: AccountId) = flowOf(emptyList<CoreChat>())
    override fun observeMessages(chat: CoreChatId) = flowOf(emptyList<CoreMessage>())
}
