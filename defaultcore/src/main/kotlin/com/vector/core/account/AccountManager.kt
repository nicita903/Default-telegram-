package com.vector.core.account

import com.vector.core.identity.AccountId
import com.vector.core.provider.*
import com.vector.core.messaging.CoreDiagnostics
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.*

/** One lightweight aggregate of real provider accounts. Offline authorization is not logout. */
@OptIn(ExperimentalCoroutinesApi::class)
class AccountManager(private val registry: ProviderRegistry, scope: CoroutineScope, diagnostics: CoreDiagnostics) {
    private val eventsMutable = MutableSharedFlow<AccountEvent>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events = eventsMutable.asSharedFlow()
    private var previous: List<CoreAccount> = emptyList()
    val accounts: StateFlow<List<CoreAccount>> = registry.providers.flatMapLatest { registered ->
        if (registered.isEmpty()) flowOf(emptyList()) else combine(registered.values.map { provider ->
            provider.accounts.map { accounts -> accounts.filter {
                val valid = it.id.providerId == provider.providerId
                if (!valid) diagnostics.error(ProviderError.InvalidIdentity)
                valid
            } }
        }) { snapshots -> snapshots.flatMap { it }.distinctBy { it.id } }
    }.distinctUntilChanged().onEach { next ->
        val before = previous.associateBy { it.id }
        val after = next.associateBy { it.id }
        (before.keys - after.keys).forEach { eventsMutable.tryEmit(AccountEvent.Removed(it)) }
        next.forEach { account -> when {
            account.id !in before -> eventsMutable.tryEmit(AccountEvent.Added(account.id))
            before[account.id] != account -> eventsMutable.tryEmit(AccountEvent.Changed(account.id))
        } }
        previous = next
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())
    fun resolve(id: AccountId): CoreAccount? = accounts.value.firstOrNull { it.id == id }
    fun active(): List<CoreAccount> = accounts.value.filter { it.authentication == AccountAuthentication.Authorized }
}
