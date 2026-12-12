package com.vector.messenger.feature.search

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vector.core.ChatRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.vector.messenger.feature.music.*

enum class SearchScope(val queryKey: String) {
    Chats("chatQuery"), Music("musicQuery"), Contacts("contactQuery"),
}
fun searchLocked(query: String, automatic: Boolean) = automatic && query.isNotEmpty()

@HiltViewModel
class SearchViewModel @Inject constructor(
    private val saved: SavedStateHandle, repository: ChatRepository, private val music: MusicLibraryRepository,
    internal val telegramContacts: SearchTelegramContacts? = null,
) : ViewModel() {
    val chatQuery = query(SearchScope.Chats)
    val musicQuery = query(SearchScope.Music)
    val chats = repository.chats
    val messages = repository.messages
    val status = repository.status
    private val recentState = MutableStateFlow<List<String>>(emptyList())
    val recents = recentState.asStateFlow()
    val library = music.library
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun musicMatches(filter: Flow<MusicFilter>) = combine(library, filter) { lib, value -> lib to value }
        .mapLatest { (lib, value) -> withContext(Dispatchers.Default) { musicResults(lib, value) to musicGroups(lib, value) } }
    fun query(scope: SearchScope): StateFlow<String> = saved.getStateFlow(scope.queryKey, "")
    fun query(scope: SearchScope, value: String) { saved[scope.queryKey] = value }
    fun rememberQuery(value: String) { if (value.isNotBlank()) recentState.value = (listOf(value.trim()) + recentState.value).distinct().take(8) }
    fun clearRecent() { recentState.value = emptyList() }
    fun refreshMusic() = music.refresh()
}
