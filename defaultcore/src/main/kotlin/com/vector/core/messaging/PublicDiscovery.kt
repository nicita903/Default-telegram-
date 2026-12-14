package com.vector.core.messaging

import com.vector.core.ChatKind
import com.vector.core.identity.AccountId
import com.vector.core.provider.CoreResult
import com.vector.core.provider.PublicChatMatch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transformLatest

data class PublicDiscoveryRequest(val account: AccountId, val session: Long, val query: String) {
    override fun toString() = "PublicDiscoveryRequest([redacted])"
}

data class PublicDiscoveryState(
    val request: PublicDiscoveryRequest? = null,
    val loading: Boolean = false,
    val result: CoreResult<List<PublicChatMatch>>? = null,
)

/** Cancellation covers the debounce and the lookup. The UI also checks the request identity. */
@OptIn(ExperimentalCoroutinesApi::class)
fun Flow<PublicDiscoveryRequest?>.publicDiscoveryStates(
    lookup: suspend (AccountId, String) -> CoreResult<List<PublicChatMatch>>,
): Flow<PublicDiscoveryState> = distinctUntilChanged().transformLatest { request ->
    if (request == null) {
        emit(PublicDiscoveryState())
    } else {
        emit(PublicDiscoveryState(request, loading = true))
        delay(300)
        val result = lookup(request.account, request.query)
        currentCoroutineContext().ensureActive()
        emit(PublicDiscoveryState(request, result = result))
    }
}

/** Preserve local row state while displaying provider results only once. */
fun <T, K> mergePublicDiscoveryRows(local: List<T>, public: List<T>, key: (T) -> K): List<T> =
    (local + public).distinctBy(key)

enum class ChatSearchFilter {
    All, People, Groups, Messages;

    fun shows(kind: ChatKind): Boolean = when (this) {
        All -> true
        People -> kind == ChatKind.Contact
        Groups -> kind == ChatKind.Group
        Messages -> false
    }
}
