package com.vector.messenger.feature.search

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import com.vector.messenger.design.DesignIcon as Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.core.ChatKind
import com.vector.core.Message
import com.vector.core.Chat
import com.vector.core.messaging.*
import com.vector.core.provider.CoreResult
import com.vector.core.provider.ProviderError
import com.vector.messenger.telegram.provider.TelegramChatData
import com.vector.messenger.design.*
import com.vector.messenger.feature.LocalAppearance
import com.vector.messenger.navigation.gesture.excludeModuleGestures

private val ChatSearchChoices = ChatSearchFilter.entries.map { it.name }

internal fun matchesSearchMessage(message: Message, query: String): Boolean {
    val term = query.trim()
    return term.isNotEmpty() && (message.text.contains(term, true) ||
        message.media?.name?.contains(term, true) == true || message.attachment?.name?.contains(term, true) == true ||
        message.linkPreview?.url?.contains(term, true) == true)
}

@Composable
internal fun SearchWorkspace(viewModel: SearchViewModel, scope: SearchScope, onOpen: (Long) -> Unit,
    listState: LazyListState, onMusic: () -> Unit, publicEnabled: Boolean = true,
    onDiscovered: (Chat) -> Unit = { onOpen(it.id) }) {
    val query by viewModel.query(scope).collectAsStateWithLifecycle()
    var previousQuery by rememberSaveable { mutableStateOf(query) }
    if (previousQuery != query) {
        SideEffect {
            listState.requestScrollToItem(0)
            previousQuery = query
        }
    }
    Column(Modifier.fillMaxSize()) {
        when (scope) {
            SearchScope.Chats -> ChatSearchResults(viewModel, query, listState, onOpen, publicEnabled, onDiscovered)
            SearchScope.Music -> MusicSearchResults(viewModel, query, listState, onMusic)
        }
    }
}

@Composable
private fun ChatSearchResults(viewModel: SearchViewModel, query: String, listState: LazyListState, onOpen: (Long) -> Unit,
    publicEnabled: Boolean, onDiscovered: (Chat) -> Unit) {
    val chats by viewModel.chats.collectAsStateWithLifecycle()
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val recents by viewModel.recents.collectAsStateWithLifecycle()
    var savedCategory by rememberSaveable { mutableStateOf("All") }
    val category = when (savedCategory) {
        "Conversations" -> "Groups"
        in ChatSearchChoices -> savedCategory
        else -> "All"
    }
    val filter = ChatSearchFilter.valueOf(category)
    val haptic = LocalHapticFeedback.current
    val haptics = LocalAppearance.current.haptics
    val status by viewModel.status.collectAsStateWithLifecycle()
    val owner by viewModel.discoveryAccount.collectAsStateWithLifecycle(null)
    val term = query.trim()
    val request = owner?.takeIf { status.live && publicEnabled && category != "Messages" && term.isNotEmpty() }
        ?.let { PublicDiscoveryRequest(it, status.session, term) }
    val latestRequest by rememberUpdatedState(request)
    val discovery by remember(viewModel) { viewModel.publicMatches(snapshotFlow { latestRequest }) }
        .collectAsStateWithLifecycle(PublicDiscoveryState())
    val current = discovery.takeIf { request != null && it.request == request }
    val remote = (current?.result as? CoreResult.Success)?.value.orEmpty()
    val matches = remember(chats, term, filter, remote) {
        val local = chats.filter { it.title.contains(term.removePrefix("@"), true) && filter.shows(it.kind) }
        val localById = chats.associateBy(Chat::id)
        val public = remote.mapNotNull { item ->
            val chat = (item.chat.providerData as? TelegramChatData)?.value ?: return@mapNotNull null
            (localById[chat.id] ?: chat).takeIf { filter.shows(it.kind) }?.let { it.id to (it to item) }
        }.toMap()
        mergePublicDiscoveryRows(local, public.values.map { it.first }, Chat::id) to public
    }
    val (matchingChats, publicById) = matches
    val matchingMessages = remember(messages, query, category) {
        if (category == "All" || category == "Messages") messages.filter { matchesSearchMessage(it, query) }
        else emptyList()
    }
    SearchChoices(ChatSearchChoices, category, equalWidth = true) {
        if (category != it) {
            if (haptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            listState.requestScrollToItem(0)
            savedCategory = it
        }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("search_results"), state = listState, contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (query.isBlank()) {
            if (recents.isNotEmpty()) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Recent searches", Modifier.weight(1f), color = DefaultDesign.colors.secondary,
                            style = MaterialTheme.typography.labelLarge)
                        Text("Clear", Modifier.clickable(role = Role.Button, onClickLabel = "Clear recent searches",
                            onClick = viewModel::clearRecent).padding(12.dp),
                            color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelLarge)
                    }
                }
                items(recents, key = { "recent:$it" }, contentType = { "recent_search" }) { recent ->
                    SearchResultRow(recent, "", Icons.Default.Search) {
                        listState.requestScrollToItem(0)
                        viewModel.query(SearchScope.Chats, recent)
                    }
                }
            }
        }
        items(matchingChats, key = { "chat:${it.id}" }, contentType = { "search_chat" }) { chat ->
            val hit = publicById[chat.id]?.second
            val label = if (chat.kind == ChatKind.Contact) "Person" else chat.kind.name
            val detail = hit?.username?.let { "@$it" } ?: chat.preview
            SearchResultRow(chat.title, listOf(label, detail).filter(String::isNotBlank).joinToString(" · "),
                avatar = chat.title, avatarPhoto = chat.photo, avatarId = chat.userId ?: chat.id, avatarUser = chat.userId != null) {
                if (hit == null || request != null && viewModel.isCurrent(request)) {
                    viewModel.rememberQuery(query)
                    if (hit == null) onOpen(chat.id) else onDiscovered(chat)
                }
            }
        }
        items(matchingMessages, key = { "message:${it.chatId}:${it.id}" }, contentType = { "search_message" }) { message ->
            val title = message.text.ifBlank {
                message.attachment?.name ?: message.media?.name?.takeIf(String::isNotBlank)
                    ?: message.linkPreview?.url ?: "Attachment"
            }
            SearchResultRow(title, chats.find { it.id == message.chatId }?.title.orEmpty(), VectorIcons.Chat) { viewModel.rememberQuery(query); onOpen(message.chatId) }
        }
        val error = (current?.result as? CoreResult.Failure)?.error
        if (request != null && (current == null || current.loading)) item { SearchCaption("Searching public chats…") }
        else if (error != null) item { SearchCaption(when (error) {
            ProviderError.InvalidIdentity -> "Enter a valid public username or t.me link."
            ProviderError.NetworkUnavailable -> "Public search is unavailable offline."
            ProviderError.RateLimited -> "Telegram limited public search. Try again shortly."
            ProviderError.AccountUnavailable, ProviderError.AuthenticationRequired -> "Public search requires an active account."
            else -> "Public search could not finish. Try again shortly."
        }) }
        else if (matchingChats.isEmpty() && matchingMessages.isEmpty()) item {
            SearchCaption(if (query.isNotBlank()) "No results" else when (category) {
                "Messages" -> "Enter a search term"
                "Groups" -> "No groups"
                "People" -> "No people"
                else -> "No conversations"
            })
        }
    }
}

@Composable
private fun MusicSearchResults(viewModel: SearchViewModel, query: String, listState: LazyListState, onMusic: () -> Unit) {
    val library by viewModel.library.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { viewModel.refreshMusic() }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) viewModel.refreshMusic() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    var category by rememberSaveable { mutableStateOf("Songs") }
    var collection by rememberSaveable { mutableStateOf<String?>(null) }
    var openError by remember { mutableStateOf<String?>(null) }
    SearchChoices(listOf("Songs", "Albums", "Artists", "Playlists", "Recently played", "Recently added", "Telegram music"), category) {
        if (category != it || collection != null) {
            listState.requestScrollToItem(0)
            category = it
            collection = null
        }
    }
    val filter = remember { kotlinx.coroutines.flow.MutableStateFlow(com.vector.messenger.feature.music.MusicFilter(category)) }
    LaunchedEffect(query, category, collection) { filter.value = com.vector.messenger.feature.music.MusicFilter(category, collection, query) }
    val matches by remember(viewModel, filter) { viewModel.musicMatches(filter) }.collectAsStateWithLifecycle(initialValue = emptyList<LocalSong>() to emptyList<Pair<String, String>>())
    val songs = matches.first
    val names = matches.second
    val musicPlayer = com.vector.messenger.feature.music.LocalMusicViewModel.current
    LazyColumn(Modifier.fillMaxSize().testTag("music_results"), state = listState, contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp)) {
        if (!library.permission) item {
            Text("Allow audio access to search your device library.", color = DefaultDesign.colors.secondary, modifier = Modifier.padding(vertical = 12.dp))
            DefaultAction("Allow audio access", { permission.launch(MusicLibraryRepository.permission) }, Modifier)
        }
        library.error?.let { item { SearchCaption(it) } }
        openError?.let { item { SearchCaption(it) } }
        if (collection != null) item { DefaultAction("All ${category.lowercase()}", { collection = null }, Modifier, icon = Icons.AutoMirrored.Filled.ArrowBack) }
        if (collection == null && category in listOf("Albums", "Artists", "Playlists")) {
            items(names, key = { "collection:${it.first}" }, contentType = { "search_collection" }) { (id, name) -> SearchResultRow(name, category.dropLast(1), VectorIcons.Music) { collection = id } }
            if (names.isEmpty()) item { SearchCaption("No ${category.lowercase()} found") }
        } else {
            items(songs, key = { it.key }, contentType = { "search_song" }) { song -> SearchResultRow(song.title, "${song.artist} · ${song.album}", VectorIcons.Music) {
                if (musicPlayer != null) {
                    onMusic()
                    musicPlayer.play(songs, song.key)
                } else openError = "Open the Music module to play this track."
            } }
            if (library.permission && songs.isEmpty()) item { SearchCaption(when (category) {
                "Recently played" -> "No music played in Default yet."
                "Telegram music" -> "No eligible completed Telegram audio downloads."
                else -> "No local songs found"
            }) }
        }
    }
}

@Composable
private fun SearchCaption(text: String) { Text(text, color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(vertical = 12.dp)) }

@Composable
private fun SearchChoices(options: List<String>, selected: String, equalWidth: Boolean = false, onSelect: (String) -> Unit) {
    val scroll = if (equalWidth) Modifier else Modifier.horizontalScroll(rememberScrollState()).excludeModuleGestures()
    Row(Modifier.fillMaxWidth().then(scroll)
        .padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        options.forEach { choice ->
            val width = if (equalWidth) Modifier.weight(1f) else Modifier.width(128.dp)
            Text(choice, color = if (selected == choice) DefaultDesign.colors.active else DefaultDesign.colors.secondary,
                style = MaterialTheme.typography.labelLarge, modifier = width.heightIn(min = 48.dp)
                .background(if (selected == choice) DefaultDesign.colors.raised else androidx.compose.ui.graphics.Color.Transparent,
                    DefaultDesign.controlShape)
                .semantics { this.selected = selected == choice }.clickable(role = Role.Tab) { onSelect(choice) }
                .padding(horizontal = if (equalWidth) 2.dp else 10.dp, vertical = 13.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}

@Composable
internal fun SearchResultRow(title: String, subtitle: String, icon: androidx.compose.ui.graphics.vector.ImageVector = Icons.Default.Person, avatar: String? = null, avatarPhoto: com.vector.core.profile.ProfilePhoto? = null, avatarId: Long = 0, avatarUser: Boolean = false, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null, onClick = onClick)
        .heightIn(min = 52.dp).padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (avatar != null) TelegramAvatar(avatar, avatarPhoto, 40.dp, avatarId, avatarUser)
        else Box(Modifier.size(40.dp).background(DefaultDesign.colors.raised, DefaultDesign.avatarShape), contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(18.dp), tint = DefaultDesign.colors.accent) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, color = DefaultDesign.colors.text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) Text(subtitle, color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
