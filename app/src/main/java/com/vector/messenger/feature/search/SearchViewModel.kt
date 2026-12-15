package com.vector.messenger.feature.search

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vector.core.ChatRepository
import com.vector.core.account.AccountAuthentication
import com.vector.core.messaging.*
import com.vector.core.provider.CoreCapability
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.vector.messenger.feature.music.*

enum class SearchScope(val queryKey: String) {
    Chats("chatQuery"), Music("musicQuery"),
}
fun searchLocked(query: String, automatic: Boolean) = automatic && query.isNotEmpty()

@HiltViewModel
class SearchViewModel @Inject constructor(
    private val saved: SavedStateHandle, repository: ChatRepository, private val music: MusicLibraryRepository,
    internal val telegramContacts: SearchTelegramContacts? = null,
    private val engine: MessagingEngine? = null,
) : ViewModel() {
    val chatQuery = query(SearchScope.Chats)
    val musicQuery = query(SearchScope.Music)
    val chats = repository.chats
    val messages = repository.messages
    val status = repository.status
    internal val discoveryAccount = engine?.accounts?.accounts?.map { accounts ->
        accounts.singleOrNull { it.authentication == AccountAuthentication.Authorized && CoreCapability.PublicDiscovery in it.capabilities }?.id
    }?.distinctUntilChanged() ?: flowOf(null)

    internal fun publicMatches(requests: Flow<PublicDiscoveryRequest?>) = requests.publicDiscoveryStates { owner, query ->
        engine?.discoverPublicChats(owner, query)
            ?: com.vector.core.provider.CoreResult.Failure(com.vector.core.provider.ProviderError.UnsupportedOperation)
    }

    internal fun isCurrent(request: PublicDiscoveryRequest): Boolean = status.value.live && status.value.session == request.session &&
        chatQuery.value.trim() == request.query && engine?.accounts?.accounts?.value?.any {
            it.id == request.account && it.authentication == AccountAuthentication.Authorized && CoreCapability.PublicDiscovery in it.capabilities
        } == true
    private val recentState = MutableStateFlow<List<String>>(emptyList())
    val recents = recentState.asStateFlow()
    val library = music.library
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun musicMatches(filter: Flow<MusicFilter>) = combine(library, filter) { lib, value -> lib to value }
        .mapLatest { (lib, value) -> withContext(Dispatchers.Default) { musicResults(lib, value) to musicGroups(lib, value) } }
    fun query(scope: SearchScope): StateFlow<String> = saved.getStateFlow(scope.queryKey, "")
    fun query(scope: SearchScope, value: String) { saved[scope.queryKey] = value }
    init {
        viewModelScope.launch {
            var previous = status.value.session
            status.map { it.session }.distinctUntilChanged().collect { session ->
                if (previous != session) {
                    previous = session
                    clearRecent()
                    SearchScope.entries.forEach { query(it, "") }
                }
            }
        }
    }
    fun rememberQuery(value: String) { recentState.update { recentQueries(it, value) } }
    fun removeRecent(value: String) { recentState.update { history -> history - value } }
    fun clearRecent() { recentState.value = emptyList() }
    fun refreshMusic() = music.refresh()
}
