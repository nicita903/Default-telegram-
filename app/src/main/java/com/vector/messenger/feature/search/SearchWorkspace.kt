package com.vector.messenger.feature.search

import com.vector.messenger.signal.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.core.Chat
import com.vector.core.ChatKind
import com.vector.core.Delivery
import com.vector.core.Message
import com.vector.core.messaging.*
import com.vector.core.music.filterMusic
import com.vector.core.provider.CoreResult
import com.vector.core.provider.ProviderError
import com.vector.messenger.design.*
import com.vector.messenger.design.DesignIcon as Icon
import com.vector.messenger.feature.media.LocalMediaViewModel
import com.vector.messenger.feature.music.LocalMusicViewModel
import com.vector.messenger.telegram.provider.TelegramChatData
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

@Composable
internal fun SearchWorkspace(
    viewModel: SearchViewModel, term: String, category: GlobalCategory, listState: LazyListState,
    enabled: Boolean, onOpen: (Long) -> Unit, onMusic: () -> Unit, onDiscovered: (Chat) -> Unit,
    onMessage: (Chat, Long) -> Unit,
    provider: AccountFilter, entries: List<SignalListing>, dismiss: () -> Unit, newConversation: Boolean = false, signalAvailable: Boolean = false,
) {
    val signal = remember(entries, provider, category, term) {
        if (provider == AccountFilter.Telegram || !category.accepts(ChatKind.Contact)) emptyList()
        else entries.filter { it.matchesSignal(term) }
    }
    if (newConversation && term.isBlank()) {
        val telegram by viewModel.chats.collectAsStateWithLifecycle()
        val contacts = remember(signal) { signal.signalContacts() }
        LazyColumn(Modifier.fillMaxSize().testTag("search_results"), state = listState,
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 6.dp)) {
            if (signalAvailable) item { SignalSearchAction("", enabled, dismiss) }
            if (contacts.isNotEmpty()) item { SearchCaption("Signal contacts") }
            items(contacts, key = { it.key }) { entry ->
                com.vector.messenger.feature.SignalContactRow(entry, Modifier.animateItem()) {
                    if (enabled) { dismiss(); openSignal(entry) }
                }
            }
            val telegramContacts = telegram.filter { it.isContact }
            if (telegramContacts.isNotEmpty()) item { SearchCaption("Telegram contacts") }
            items(telegramContacts, key = { "contact/${it.id}" }) { contact ->
                Text(contact.title, Modifier.fillMaxWidth().clickable(enabled = enabled) { onOpen(contact.id) }.padding(14.dp), color = DefaultDesign.colors.text)
            }
        }
        return
    }
    val status by viewModel.status.collectAsStateWithLifecycle()
    LaunchedEffect(term, category, status.session) { listState.scrollToItem(0) }
    if (term.isEmpty()) {
        val recent by viewModel.recents.collectAsStateWithLifecycle()
        LazyColumn(Modifier.fillMaxSize().testTag("search_results"), state = listState,
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 6.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Recent searches", Modifier.weight(1f), color = DefaultDesign.colors.text,
                        style = MaterialTheme.typography.titleSmall)
                    if (recent.isNotEmpty()) Text("Clear", Modifier.clickable(role = Role.Button,
                        onClickLabel = "Clear recent searches", onClick = viewModel::clearRecent).padding(12.dp),
                        color = DefaultDesign.colors.accent, style = MaterialTheme.typography.labelLarge)
                }
            }
            if (recent.isEmpty()) item { SearchCaption("No recent searches") }
            items(recent, key = { it }) { value ->
                Row(Modifier.fillMaxWidth().animateItem(), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).heightIn(min = 52.dp).clickable {
                        viewModel.rememberQuery(value)
                        viewModel.query(SearchScope.Chats, value)
                    }, verticalAlignment = Alignment.CenterVertically) {
                        Icon(MaterialSymbols.Schedule, null, Modifier.size(20.dp), tint = DefaultDesign.colors.secondary)
                        Text(value, Modifier.padding(start = 16.dp), color = DefaultDesign.colors.text,
                            style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    DefaultIconControl(MaterialSymbols.Close, "Remove $value", { viewModel.removeRecent(value) }, quiet = true)
                }
            }
        }
        return
    }
    key(status.session, term, category) {
        GlobalResults(viewModel, term, category, listState, enabled, onOpen, onMusic, onDiscovered, onMessage, signal, dismiss, signalAvailable)
    }
}

@Composable
private fun GlobalResults(
    vm: SearchViewModel, term: String, category: GlobalCategory, listState: LazyListState,
    enabled: Boolean, onOpen: (Long) -> Unit, onMusic: () -> Unit, onDiscovered: (Chat) -> Unit,
    onMessage: (Chat, Long) -> Unit,
    signal: List<SignalListing>, dismiss: () -> Unit, signalAvailable: Boolean,
) {
    val chats by vm.chats.collectAsStateWithLifecycle()
    val messages by vm.messages.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val session = status.session
    val owner by vm.discoveryAccount.collectAsStateWithLifecycle(null)
    val source = vm.telegramContacts
    val publicRequest = owner?.takeIf { enabled && status.live && category.searchesChats }
        ?.let { PublicDiscoveryRequest(it, session, term) }
    val discovery by remember(publicRequest) { vm.publicMatches(flowOf(publicRequest)) }
        .collectAsStateWithLifecycle(PublicDiscoveryState())
    val current = discovery.takeIf { publicRequest != null && it.request == publicRequest }
    val remote = (current?.result as? CoreResult.Success)?.value.orEmpty()
    val byId = remember(chats) { chats.associateBy(Chat::id) }
    val public = remember(remote, byId) {
        remote.mapNotNull { item ->
            val chat = (item.chat.providerData as? TelegramChatData)?.value ?: return@mapNotNull null
            (byId[chat.id] ?: chat).takeIf { category.accepts(it.kind) }?.let { it.id to (it to item) }
        }.toMap()
    }
    val matchingChats = remember(chats, public) {
        val name = term.removePrefix("@")
        val local = if (!category.searchesChats || name.isBlank()) emptyList() else
            chats.filter { category.accepts(it.kind) && it.title.contains(name, true) }
        mergePublicDiscoveryRows(local, public.values.map { it.first }, Chat::id)
    }
    val wantMusic = category == GlobalCategory.All || category == GlobalCategory.Music
    val player = LocalMusicViewModel.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.refreshMusic() }
    val library = if (wantMusic) vm.library.collectAsStateWithLifecycle().value else MusicLibrary()
    val media = LocalMediaViewModel.current
    val downloads by remember(media, category) {
        if (!category.searchesMessages) return@remember flowOf(emptyList<com.vector.core.media.MediaItem>())
        media?.state?.map { state ->
            if (state.authenticated) state.downloads.map { it.item } else emptyList()
        }?.distinctUntilChanged() ?: flowOf(emptyList())
    }.collectAsStateWithLifecycle(emptyList())
    val songs by produceState<List<LocalSong>>(emptyList(), library, wantMusic) {
        if (wantMusic) value = withContext(Dispatchers.Default) {
            val matchingLists = library.playlists.filter { it.name.contains(term, true) }.flatMap { it.keys }.toSet()
            (filterMusic(library.songs, term) + library.songs.filter { it.key in matchingLists }).distinctBy { it.key }
        }
    }
    val localRows by produceState<List<Message>>(emptyList(), messages, downloads) {
        if (category.searchesMessages) value = withContext(Dispatchers.Default) {
            val files = downloads.map { item ->
                Message(item.messageId, item.chatId, "", "", Delivery.Received, media = item.media)
            }
            (messages + files).distinctBy { it.chatId to it.id }.filter {
                category.includes(it) && matchesSearchMessage(it, term)
            }
        }
    }
    val online = enabled && status.live && category.searchesMessages && source?.available == true
    var rows by remember { mutableStateOf(emptyList<Message>()) }
    var cursor by remember { mutableStateOf("") }
    var more by remember { mutableStateOf(true) }
    var loading by remember { mutableStateOf(online) }
    var failed by remember { mutableStateOf(false) }
    var batch by remember { mutableIntStateOf(0) }
    var notice by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun valid() = vm.status.value.session == session && vm.chatQuery.value.trim() == term
    LaunchedEffect(online, batch) {
        if (!online || source == null || !more) return@LaunchedEffect
        loading = true
        failed = false
        try {
            if (batch == 0) delay(290)
            if (!valid()) return@LaunchedEffect
            val page = withContext(Dispatchers.IO) { source.globalMessages(term, category, cursor) }
            ensureActive()
            if (valid()) {
                rows = rows + page.rows
                cursor = page.next
                more = cursor.isNotEmpty()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        } finally { loading = false }
    }
    val matches = remember(localRows, rows, songs) {
        val playable = songs.mapNotNull { song -> song.telegram?.let { it.chatId to it.messageId } }.toSet()
        (rows + localRows).distinctBy { it.chatId to it.id }.filterNot { (it.chatId to it.id) in playable }
    }
    fun openHit(hit: Message) {
        if (!valid()) return
        vm.rememberQuery(term)
        scope.launch {
            val chat = byId[hit.chatId] ?: try { source?.searchChat(hit.chatId) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
            if (valid()) {
                if (chat != null) onMessage(chat, hit.id) else notice = "This chat is unavailable."
            }
        }
    }
    val searchPeople = enabled && status.live && source?.available == true &&
        category.accepts(ChatKind.Contact) && term.any { it.isLetter() }
    var people by remember { mutableStateOf(emptyList<SearchContact>()) }
    var findingPeople by remember { mutableStateOf(searchPeople) }
    LaunchedEffect(searchPeople) {
        if (!searchPeople || source == null) return@LaunchedEffect
        findingPeople = true
        try {
            delay(290)
            if (valid()) {
                val found = withContext(Dispatchers.IO) { source.find(term) }
                if (valid()) people = found
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            notice = "Contact search is unavailable."
        } finally { findingPeople = false }
    }
    val extraPeople = remember(people, matchingChats) {
        val known = matchingChats.flatMap { listOfNotNull(it.id, it.userId) }.toSet()
        people.filter { it.userId != null && it.userId !in known }.distinctBy { it.userId }
    }
    val pending = findingPeople || (publicRequest != null && (current == null || current.loading))
    val error = (current?.result as? CoreResult.Failure)?.error?.takeUnless {
        it == ProviderError.InvalidIdentity && !term.startsWith("@") && !term.startsWith("t.me/")
    }
    LazyColumn(Modifier.fillMaxSize().testTag("search_results"), state = listState,
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (signalAvailable && category.accepts(ChatKind.Contact)) item(key = "signal_lookup") {
            key(term) { SignalSearchAction(term, enabled, dismiss) }
        }
        signalRows(signal, dismiss)
        if (matchingChats.isNotEmpty() || extraPeople.isNotEmpty()) item { SearchCaption(if (category == GlobalCategory.All) "People, groups and channels" else category.name) }
        items(matchingChats, key = { "chat:${it.id}" }) { chat ->
            val hit = if (chat.id in byId) null else public[chat.id]?.second
            val label = if (chat.kind == ChatKind.Contact) "Person" else chat.kind.name
            val detail = hit?.username?.let { "@$it" } ?: chat.preview
            SearchResultRow(chat.title, listOf(label, detail).filter(String::isNotBlank).joinToString(" · "),
                avatar = chat.title, avatarPhoto = chat.photo, avatarId = chat.userId ?: chat.id, avatarUser = chat.userId != null) {
                if (valid() && (hit == null || publicRequest != null && vm.isCurrent(publicRequest))) {
                    vm.rememberQuery(term)
                    if (hit == null) onOpen(chat.id) else onDiscovered(chat)
                }
            }
        }
        items(extraPeople, key = { it.key }) { person ->
            val id = person.userId ?: return@items
            SearchResultRow(person.name, person.username?.let { "@$it" } ?: "Contact",
                avatar = person.name, avatarPhoto = person.photo, avatarId = id, avatarUser = true) {
                if (valid() && source != null) scope.launch {
                    try {
                        val created = source.open(id)
                        if (valid()) {
                            vm.rememberQuery(term)
                            onDiscovered(created.chat)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) { notice = "Could not open this contact." }
                }
            }
        }
        if (category == GlobalCategory.Music && !library.permission) item {
            DefaultAction("Allow device audio access", { permission.launch(MusicLibraryRepository.permission) }, Modifier)
        }
        if (songs.isNotEmpty()) item { SearchCaption("Music") }
        items(songs, key = { "song:${it.key}" }) { song ->
            SearchResultRow(song.title, "${song.artist} · ${song.album}", VectorIcons.Music) {
                if (player != null && valid()) {
                    vm.rememberQuery(term)
                    player.play(songs, song.key)
                    onMusic()
                } else notice = "Music playback is unavailable."
            }
        }
        if (matches.isNotEmpty()) item { SearchCaption(if (category == GlobalCategory.All) "Messages and shared content" else category.name) }
        items(matches, key = { "message:${it.chatId}:${it.id}" }) { message ->
            val kind = message.searchCategory()
            val title = message.media?.name?.takeIf { it.isNotBlank() } ?: message.attachment?.name ?:
                message.text.ifBlank { message.linkPreview?.url ?: kind.name }
            val detail = listOfNotNull(byId[message.chatId]?.title, message.time.takeIf { it.isNotBlank() }, kind.name)
            SearchResultRow(title, detail.joinToString(" · "), kind.icon()) { openHit(message) }
        }
        if (loading || pending) item { SearchCaption("Searching…") }
        if (online && more && !loading) item {
            DefaultAction(if (failed) "Retry message search" else "Load more results", { batch++ }, Modifier)
        }
        notice?.let { item { SearchCaption(it) } }
        if (error != null) item { SearchCaption(when (error) {
            ProviderError.InvalidIdentity -> "Enter a valid public username or t.me link."
            ProviderError.NetworkUnavailable -> "Public search is unavailable offline."
            ProviderError.RateLimited -> "Telegram limited public search. Try again shortly."
            ProviderError.AccountUnavailable, ProviderError.AuthenticationRequired -> "Public search requires an active account."
            else -> "Public search could not finish. Try again shortly."
        }) }
        if (signal.isEmpty() && !loading && !pending && !failed && error == null && matchingChats.isEmpty() && extraPeople.isEmpty() && matches.isEmpty() && songs.isEmpty())
            item { SearchCaption("No results") }
    }
}

private fun Message.searchCategory() = when {
    GlobalCategory.Music.includes(this) -> GlobalCategory.Music
    GlobalCategory.Voice.includes(this) -> GlobalCategory.Voice
    GlobalCategory.Files.includes(this) -> GlobalCategory.Files
    GlobalCategory.Media.includes(this) -> GlobalCategory.Media
    GlobalCategory.Links.includes(this) -> GlobalCategory.Links
    else -> GlobalCategory.Messages
}

@Composable
private fun SearchCaption(text: String) {
    Text(text, color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(vertical = 9.dp))
}

@Composable
internal fun SearchResultRow(title: String, subtitle: String, icon: androidx.compose.ui.graphics.vector.ImageVector = MaterialSymbols.Person, avatar: String? = null, avatarPhoto: com.vector.core.profile.ProfilePhoto? = null, avatarId: Long = 0, avatarUser: Boolean = false, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick)
        .heightIn(min = 52.dp).padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (avatar != null) TelegramAvatar(avatar, avatarPhoto, 40.dp, avatarId, avatarUser)
        else Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(DefaultDesign.iconSize), tint = com.vector.messenger.feature.SettingsIcons.tint(icon)) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, color = DefaultDesign.colors.text, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) Text(subtitle, color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun LazyListScope.signalRows(entries: List<SignalListing>, dismiss: () -> Unit) {
    if (entries.isNotEmpty()) item { SearchCaption("Signal") }
    items(entries, key = { "signal/" + it.key }) { entry ->
        val open = { dismiss(); openSignal(entry) }
        if (entry.contact && entry.time == 0L) {
            com.vector.messenger.feature.SignalContactRow(entry, Modifier.animateItem(), open)
        } else {
            com.vector.messenger.feature.SignalChatRow(entry, Modifier.animateItem(), open)
        }
    }
}
