package com.vector.core.provider

import com.vector.core.identity.ProviderId
import kotlinx.coroutines.flow.*

/** Registration changes routing only. Removing a borrowed session never logs it out or stops TDLib. */
class ProviderRegistry(initial: List<MessagingProvider> = emptyList()) {
    private val mutable = MutableStateFlow<Map<ProviderId, MessagingProvider>>(emptyMap())
    val providers = mutable.asStateFlow()
    init { initial.forEach(::register) }
    @Synchronized fun register(provider: MessagingProvider) {
        require(provider.providerId !in mutable.value) { "Duplicate messaging provider" }
        mutable.value = mutable.value + (provider.providerId to provider)
    }
    @Synchronized fun unregister(id: ProviderId) { mutable.value = mutable.value - id }
    operator fun get(id: ProviderId): MessagingProvider? = mutable.value[id]
}
