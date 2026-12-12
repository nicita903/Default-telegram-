package com.vector.messenger.feature.search

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.core.Chat
import com.vector.messenger.design.DefaultDesign
import com.vector.messenger.design.VectorMotionSpec
import com.vector.messenger.feature.ComposerControl
import com.vector.messenger.feature.ContactDirectoryRow
import com.vector.messenger.feature.LocalAppearance
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal data class ContactFormOrigin(val action: ContactCreation, val bounds: Rect?)

@Composable
internal fun ContactSearchResults(
    viewModel: SearchViewModel, query: String, listState: LazyListState, onOpen: (Long) -> Unit,
    onCreated: (Chat, String?) -> Unit, feedback: () -> Unit,
    form: ContactFormOrigin?, formVisible: Boolean, onDismissForm: () -> Unit,
) {
    val chats by viewModel.chats.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val telegram = viewModel.telegramContacts?.takeIf { status.live && it.available }
    val session = status.session
    val unresolved = remember(chats) {
        chats.asSequence().filter { it.isContact && contactDisplayName(it.title) == null }
            .mapNotNull { it.userId }.distinct().take(64).toList()
    }
    val local = remember(chats) {
        chats.filter { it.isContact }.mapNotNull { chat ->
            val displayName = contactDisplayName(chat.title) ?: return@mapNotNull null
            SearchContact(chat.userId, chat.id, displayName, chat.photo)
        }
    }
    var remote by remember(session, query) { mutableStateOf(emptyList<SearchContact>()) }
    var loading by remember(telegram, session, query) { mutableStateOf(telegram != null) }
    var lookupFailed by remember(session, query) { mutableStateOf(false) }
    var error by remember(session) { mutableStateOf<String?>(null) }
    var opening by remember(session) { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()
    LaunchedEffect(telegram, query, session, unresolved) {
        telegram ?: return@LaunchedEffect
        if (query.isNotBlank()) delay(260)
        try {
            remote = telegram.find(query.trim(), if (query.isBlank()) unresolved else emptyList())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            lookupFailed = true
        } finally {
            loading = false
        }
    }
    val results = remember(chats, local, remote, query) {
        val knownChats = chats.filter { it.isContact }.mapNotNull { chat ->
            chat.userId?.let { it to chat }
        }.toMap()
        val knownContacts = remote.map { person ->
            val known = knownChats[person.userId]
            val name = known?.title?.let { contactDisplayName(it) }?.takeIf { person.name.startsWith("@") } ?: person.name
            person.copy(chatId = known?.id, name = name, photo = person.photo ?: known?.photo)
        }
        (local.filter { it.name.contains(query.trim(), ignoreCase = true) } + knownContacts)
            .associateBy { it.key }.values.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    LazyColumn(Modifier.fillMaxSize().testTag("search_contacts"), state = listState,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp)) {
        error?.let { message -> item(key = "contact_error") { ContactCaption(message) } }
        if (results.isEmpty()) item {
            ContactCaption(when {
                loading -> "Finding contacts…"
                lookupFailed -> "Telegram contact lookup is unavailable."
                query.isBlank() -> "No contacts available"
                else -> "No matching contacts"
            })
        }
        items(results, key = { it.key }, contentType = { "contact" }) { contact ->
            ContactDirectoryRow(contact.name, contact.photo, contact.userId ?: contact.chatId ?: 0L,
                contact.userId != null, status = contact.statusLabel, compact = true, enabled = !opening) {
                val chatId = contact.chatId
                if (chatId != null) onOpen(chatId)
                else if (telegram != null && contact.userId != null && !opening) {
                    opening = true
                    error = null
                    coroutineScope.launch {
                        try {
                            val conversation = telegram.open(contact.userId)
                            onCreated(conversation.chat, conversation.notice)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            error = "Telegram could not open this conversation."
                        } finally {
                            opening = false
                        }
                    }
                }
            }
        }
    }
    if (form != null && telegram != null) {
        key(session, form.action) {
            ContactCreationForm(form, formVisible, telegram, (results + local).distinctBy { it.key }, feedback,
                onDismiss = onDismissForm,
                onCreated = { created -> onDismissForm(); onCreated(created.chat, created.notice) })
        }
    }
}

internal val SearchContact.statusLabel: String
    get() = username?.takeUnless { name == "@$it" }?.let { "@$it" } ?: if (userId != null) "Telegram contact" else "Contact"

@Composable
internal fun ContactCreationActions(visible: Boolean, enabled: Boolean, onAction: (ContactFormOrigin) -> Unit) {
    val appearance = LocalAppearance.current
    val duration = VectorMotionSpec.duration(240, appearance)
    AnimatedVisibility(visible, enter = expandVertically(tween(duration), expandFrom = Alignment.Top) + fadeIn(tween(duration)),
        exit = shrinkVertically(tween(duration), shrinkTowards = Alignment.Top) + fadeOut(tween(duration))) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp).testTag("search_create"),
            horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            ContactCreation.entries.forEach { action ->
                var bounds by remember { mutableStateOf<Rect?>(null) }
                ComposerControl(contactCreationIcon(action), action.title, { onAction(ContactFormOrigin(action, bounds)) }, enabled = enabled,
                    label = action.label, stackedLabel = true,
                    modifier = Modifier.weight(1f).height(63.dp).onGloballyPositioned { bounds = it.boundsInWindow() })
            }
        }
    }
}

@Composable
internal fun ContactCaption(text: String) {
    Text(text, color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(vertical = 8.dp))
}
