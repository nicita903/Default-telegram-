package com.vector.messenger.signal

import android.graphics.BitmapFactory
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.core.provider.ProviderConnectionState
import com.vector.messenger.design.*
import com.vector.messenger.feature.profile.*
import kotlinx.coroutines.*

@Composable
internal fun PublishSignalIdentity(inbox: SignalInbox) {
    val owner by inbox.owner.collectAsStateWithLifecycle()
    val editable by inbox.editableProfile.collectAsStateWithLifecycle()
    val avatar by produceState<ProfileAvatar.Memory?>(null, inbox, owner.avatar) {
        val bytes = owner.avatar
        value = if (bytes == null) null else withContext(Dispatchers.Default) {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            if (options.outWidth !in 1..8192 || options.outHeight !in 1..8192) return@withContext null
            options.inJustDecodeBounds = false
            options.inSampleSize = 1
            while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 1024) options.inSampleSize *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.let { ProfileAvatar.Memory(it.asImageBitmap()) }
        }
    }
    DisposableEffect(inbox) { onDispose { signalProfiles.value = emptyList() } }
    LaunchedEffect(inbox, owner, avatar, editable) {
        val fields = if (editable) setOf(ProfileFieldCapability.Name, ProfileFieldCapability.Biography) else emptySet()
        signalProfiles.value = listOf(ProfileIdentity(ProfileIdentityKey("signal", inbox.account.accountKey),
            owner.name.ifBlank { "Signal account" }, null, owner.about, avatar, ProfileCapabilities(fields, emptySet())))
    }
}

@Composable
internal fun SignalProfileEdit(identity: ProfileIdentity) {
    val inbox = Session.instance?.inbox?.value ?: return
    if (identity.key.accountId != inbox.account.accountKey || !identity.capabilities.canEdit) return
    val owner by inbox.owner.collectAsStateWithLifecycle()
    var edit by remember { mutableStateOf(false) }
    ProfileTile(MaterialSymbols.Edit, "Edit", { edit = true }, Modifier.fillMaxWidth(), primary = true, description = "Edit Signal profile")
    if (edit) {
        val scope = rememberCoroutineScope()
        var first by remember { mutableStateOf(owner.first) }
        var last by remember { mutableStateOf(owner.last) }
        var about by remember { mutableStateOf(owner.about) }
        var busy by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        DefaultDialog("Edit Signal profile", { if (!busy) edit = false }) {
            OutlinedTextField(first, { first = it }, label = { Text("First name") }, singleLine = true, enabled = !busy)
            OutlinedTextField(last, { last = it }, label = { Text("Last name") }, singleLine = true, enabled = !busy)
            OutlinedTextField(about, { about = it }, label = { Text("About") }, maxLines = 4, enabled = !busy)
            if (failed) Text("Could not save your Signal profile. Check your connection and character limits.", color = MaterialTheme.colorScheme.error)
            DefaultAction("Save", {
                busy = true
                scope.launch {
                    failed = !inbox.editProfile(first, last, about)
                    busy = false
                    edit = failed
                }
            }, enabled = !busy && first.isNotBlank(), emphasized = true)
            DefaultAction("Cancel", { edit = false }, enabled = !busy)
        }
    }
}

@Composable
internal fun SignalAccountControls(onConversation: () -> Unit) {
    val link = Session.instance ?: return
    val active by link.inbox.collectAsStateWithLifecycle()
    val inbox = active ?: return
    val state by link.provider.connection.collectAsStateWithLifecycle()
    val error by inbox.error.collectAsStateWithLifecycle()
    val progress by inbox.syncState.collectAsStateWithLifecycle()
    val history by inbox.history.collectAsStateWithLifecycle()
    val reads by inbox.readReceipts.collectAsStateWithLifecycle()
    val indicators by inbox.typingIndicators.collectAsStateWithLifecycle()
    val page by inbox.page.collectAsStateWithLifecycle()
    var username by remember(inbox) { mutableStateOf("") }
    var opening by remember(inbox) { mutableStateOf(false) }
    LaunchedEffect(page.peer, opening) {
        if (opening && page.peer.isNotEmpty()) {
            Session.target = com.vector.core.identity.CoreChatId(inbox.account, page.peer)
            opening = false
            onConversation()
        }
    }
    Text("Signal · " + if (inbox.cached) "Offline" else state.name, style = MaterialTheme.typography.titleMedium)
    if (inbox.cached) DefaultAction("Reconnect", link::restore)
    else if (state == ProviderConnectionState.Disconnected) DefaultAction("Reconnect", inbox::reconnect)
    Text(progress, style = MaterialTheme.typography.bodyMedium)
    Text(history, style = MaterialTheme.typography.bodySmall)
    if (!inbox.primary || inbox.discoverContacts) DefaultAction("Refresh contacts", inbox::requestSync,
        enabled = state == ProviderConnectionState.Connected && progress != "Requesting contacts" && progress != "Downloading contacts")
    if (!inbox.cached) {
        OutlinedTextField(username, { username = it }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("Exact Signal username") })
        DefaultAction("Open conversation", { opening = true; inbox.lookup(username) }, emphasized = true,
            enabled = username.isNotBlank() && state == ProviderConnectionState.Connected)
        if (!inbox.primary) DefaultAction("Note to Self", { opening = true; inbox.openNotes() })
        HorizontalDivider()
        Text("Ghosty suppresses outgoing typing indicators and read receipts.", style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Typing indicators", Modifier.weight(1f))
            Switch(indicators, { inbox.privacy(reads, it) })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Read receipts", Modifier.weight(1f))
            Switch(reads, { inbox.privacy(it, indicators) })
        }
    }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    RemoveAction(link, inbox.primary || inbox.cached || state == ProviderConnectionState.Unavailable)
}
