package com.vector.core.account

import com.vector.core.identity.*
import com.vector.core.model.AvatarReference
import com.vector.core.provider.*

enum class AccountStatus { Disconnected, Connecting, Authenticating, Connected, Reconnecting, Unavailable }
enum class AccountAuthentication { Required, Authenticating, Authorized }
data class CoreAccount(
    val id: AccountId, val displayName: String, val status: AccountStatus,
    val connection: ProviderConnectionState, val authentication: AccountAuthentication,
    val avatar: AvatarReference?, val capabilities: ProviderCapabilities,
) {
    val providerId get() = id.providerId
    override fun toString() = "CoreAccount(status=$status, connection=$connection, authentication=$authentication)"
}
sealed interface AccountEvent {
    data class Added(val account: AccountId) : AccountEvent
    data class Changed(val account: AccountId) : AccountEvent
    data class Removed(val account: AccountId) : AccountEvent
}
