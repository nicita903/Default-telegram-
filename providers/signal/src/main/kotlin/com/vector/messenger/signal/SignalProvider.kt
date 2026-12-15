package com.vector.messenger.signal

import com.vector.core.account.CoreAccount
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

/** Compile-time boundary only. No account, storage, transport or application registration. */
internal object SignalProvider : MessagingProvider {
    override val providerId = ProviderId("signal")
    override val capabilities = ProviderCapabilities(emptySet())
    override val connection = MutableStateFlow(ProviderConnectionState.Unavailable).asStateFlow()
    override val accounts = MutableStateFlow(emptyList<CoreAccount>()).asStateFlow()

    override fun observeChats(account: AccountId) = flowOf(emptyList<CoreChat>())
    override fun observeMessages(chat: CoreChatId) = flowOf(emptyList<CoreMessage>())
}
