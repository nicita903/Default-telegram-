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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.core.ChatKind
import com.vector.messenger.design.*
import com.vector.messenger.navigation.gesture.excludeModuleGestures

private val LinkPattern = Regex("https?://\\S+")

@Composable
internal fun SearchWorkspace(viewModel: SearchViewModel, scope: SearchScope, onOpen: (Long) -> Unit,
    listState: LazyListState, onMusic: () -> Unit) {
    val query by viewModel.query(scope).collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        when (scope) {
            SearchScope.Chats -> ChatSearchResults(viewModel, query, listState, onOpen)
            SearchScope.Music -> MusicSearchResults(viewModel, query, listState, onMusic)
            SearchScope.Contacts -> ContactSearchResults(viewModel, query, listState, onOpen)
        }
    }
}

@Composable
private fun ContactSearchResults(viewModel: SearchViewModel, query: String, listState: LazyListState, onOpen: (Long) -> Unit) {
    val chats by viewModel.chats.collectAsStateWithLifecycle()
    val contacts = remember(chats, query) { chats.filter { it.isContact && it.title.contains(query.trim(), ignoreCase = true) } }
    LazyColumn(Modifier.fillMaxSize().testTag("search_contacts"), state = listState,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp)) {
        if (contacts.isEmpty()) item { SearchCaption(if (query.isBlank()) "No contacts available" else "No matching contacts") }
        items(contacts, key = { it.id }, contentType = { "contact" }) { contact ->
            SearchResultRow(contact.title, "", avatar = contact.title, avatarPhoto = contact.photo,
                avatarId = contact.userId ?: contact.id, avatarUser = contact.userId != null) { onOpen(contact.id) }
        }
    }
}

@Composable
private fun ChatSearchResults(viewModel: SearchViewModel, query: String, listState: LazyListState, onOpen: (Long) -> Unit) {
    val chats by viewModel.chats.collectAsStateWithLifecycle()
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val recents by viewModel.recents.collectAsStateWithLifecycle()
    var category by rememberSaveable { mutableStateOf("All") }
    val matchingChats = remember(chats, query, category) { chats.filter { chat ->
        chat.title.contains(query.trim(), true) && when (category) {
            "People" -> chat.kind == ChatKind.Contact
            else -> true
        }
    } }
    val matchingMessages = remember(messages, query, category) { messages.filter {
        (query.isNotBlank() || category in listOf("Media", "Files", "Links")) &&
            (it.text.contains(query.trim(), true) || it.attachment?.name?.contains(query.trim(), true) == true) && when (category) {
                "Media" -> it.attachment?.mimeType?.let { mime -> mime.startsWith("image/") || mime.startsWith("video/") } == true
                "Files" -> it.attachment != null
                "Links" -> LinkPattern.containsMatchIn(it.text)
                else -> true
            }
    } }
    val categories = listOf("All", "People", "Conversations", "Messages", "Media", "Files", "Links")
    if (query.isNotBlank()) SearchChoices(categories, category) { category = it }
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
                    SearchResultRow(recent, "", Icons.Default.Search) { viewModel.query(SearchScope.Chats, recent) }
                }
            }
            item(key = "categories") { SearchChoices(categories, category, inset = false) { category = it } }
        }
        if (category in listOf("All", "People", "Conversations")) {
            items(matchingChats, key = { "chat:${it.id}" }, contentType = { "search_chat" }) { chat ->
                SearchResultRow(chat.title, if (chat.kind == ChatKind.Contact) "Person · ${chat.preview}" else "${chat.kind} · ${chat.preview}", avatar = chat.title, avatarPhoto = chat.photo, avatarId = chat.userId ?: chat.id, avatarUser = chat.userId != null) { viewModel.rememberQuery(query); onOpen(chat.id) }
            }
        }
        if (category in listOf("All", "Messages", "Media", "Files", "Links")) {
            items(matchingMessages, key = { "message:${it.chatId}:${it.id}" }, contentType = { "search_message" }) { message ->
                SearchResultRow(message.text.ifEmpty { message.attachment?.name ?: "Attachment" }, chats.find { it.id == message.chatId }?.title.orEmpty(), VectorIcons.Chat) { viewModel.rememberQuery(query); onOpen(message.chatId) }
            }
        }
        val hasChats = category in listOf("All", "People", "Conversations") && matchingChats.isNotEmpty()
        val hasMessages = category in listOf("All", "Messages", "Media", "Files", "Links") && matchingMessages.isNotEmpty()
        if (query.isNotBlank() && !hasChats && !hasMessages) item { SearchCaption("No results") }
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
    SearchChoices(listOf("Songs", "Albums", "Artists", "Playlists", "Recently played", "Recently added", "Telegram music"), category) { category = it; collection = null }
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
private fun SearchChoices(options: List<String>, selected: String, inset: Boolean = true, onSelect: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).excludeModuleGestures().padding(horizontal = if (inset) 12.dp else 0.dp)) {
        options.forEach { choice -> Text(choice, color = if (selected == choice) DefaultDesign.colors.active else DefaultDesign.colors.secondary,
            style = MaterialTheme.typography.labelLarge, modifier = Modifier.heightIn(min = 48.dp)
                .background(if (selected == choice) DefaultDesign.colors.raised else androidx.compose.ui.graphics.Color.Transparent,
                    DefaultDesign.selectionShape)
                .semantics { this.selected = selected == choice }.clickable(role = Role.Tab) { onSelect(choice) }.padding(12.dp)) }
    }
}

@Composable
private fun SearchResultRow(title: String, subtitle: String, icon: androidx.compose.ui.graphics.vector.ImageVector = Icons.Default.Person, avatar: String? = null, avatarPhoto: com.vector.core.profile.ProfilePhoto? = null, avatarId: Long = 0, avatarUser: Boolean = false, onClick: () -> Unit) {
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
