package com.vector.messenger.signal

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vector.messenger.design.DefaultAction
import com.vector.messenger.feature.profile.StoryEntry
import com.vector.messenger.feature.profile.StoryViewerWindow
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import com.vector.messenger.feature.readDocumentDraft
import com.vector.messenger.design.DefaultDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Checkbox
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.lazy.LazyColumn
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts

@Composable
internal fun signalStoryEntries(): List<StoryEntry> {
    val inbox = Session.instance?.inbox?.collectAsStateWithLifecycle()?.value ?: return emptyList()
    val stories by inbox.stories.collectAsStateWithLifecycle()
    val peers by inbox.peers.collectAsStateWithLifecycle()
    return remember(inbox, stories, peers) {
        val byId = peers.associateBy { it.id }
        stories.mapNotNull { story ->
            val peer = byId[story.id.chatId]?.takeUnless { it.changed || it.request } ?: return@mapNotNull null
            StoryEntry(peer.stableKey + "/" + story.id.remoteId, peer.name, "Signal") { close ->
                SignalStoryViewer(inbox, story, close)
            }
        }
    }
}

@Composable
private fun SignalStoryViewer(inbox: SignalInbox, story: SignalStory, close: () -> Unit) {
    var viewed by remember(story.id) { mutableStateOf(story.file == null) }
    var replying by remember(story.id) { mutableStateOf(false) }
    var draft by remember(story.id) { mutableStateOf("") }
    var error by remember(story.id) { mutableStateOf(false) }
    var sentView by remember(story.id) { mutableStateOf(false) }
    var sending by remember(story.id) { mutableStateOf(false) }
    var reacted by remember(story.id) { mutableStateOf(false) }
    val tick = com.vector.messenger.design.rememberLightTick()
    val receipts by inbox.readReceipts.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) { close() }
    StoryViewerWindow(close, SecureFlagPolicy.SecureOn, controls = true) {
        val file = story.file
        if (file == null) Text(story.text, color = Color.White, modifier = Modifier.padding(28.dp))
        else {
            val revision by inbox.transfers.updates.collectAsStateWithLifecycle()
            val progress by inbox.transfers.progress.collectAsStateWithLifecycle()
            val failed by inbox.transfers.failed.collectAsStateWithLifecycle()
            var ready by remember { mutableStateOf(false) }
            var content by remember { mutableStateOf<SignalContent?>(null) }
            LaunchedEffect(story.id, revision) { ready = inbox.transfers.available(story.id, file.id) }
            LaunchedEffect(story.id, ready) {
                if (!ready) return@LaunchedEffect
                val opened = inbox.transfers.open(story.id, file.id)
                content = opened
                try { awaitCancellation() } finally { opened?.close(); content = null }
            }
            val loaded = content
            when {
                loaded != null -> {
                    SideEffect { viewed = true }
                    if (file.video) SignalVideo(loaded, close, false, {})
                    else SignalPhoto(loaded, close, {})
                }
                file.id in progress -> CircularProgressIndicator()
                !inbox.cached -> DefaultAction(if (file.id in failed) "Retry story download" else "Open story", {
                    inbox.transfers.download(story.id, file.id)
                })
                else -> Text("Story unavailable offline", color = Color.White)
            }
        }
        if (viewed && !inbox.cached) {
            Column(Modifier.align(androidx.compose.ui.Alignment.BottomCenter).imePadding().padding(12.dp)) {
                if (error && !replying) Text("Reaction could not be confirmed", color = Color.White)
                if (story.allowsReplies && replying) {
                    OutlinedTextField(draft, { draft = it }, label = { Text("Private reply") },
                        enabled = !sending, modifier = Modifier.fillMaxWidth())
                    if (error) Text("Reply unavailable", color = Color.White)
                    DefaultAction("Send reply", {
                        scope.launch {
                            sending = true
                            try {
                                if (inbox.replyToPrivateStory(story.id, draft.trim())) {
                                    draft = ""
                                    replying = false
                                    error = false
                                } else error = true
                            } finally { sending = false }
                        }
                    }, enabled = !sending && draft.isNotBlank() && draft.encodeToByteArray().size <= 2000)
                } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (story.allowsReplies && !reacted) DefaultAction("❤️", {
                        scope.launch {
                            sending = true
                            tick()
                            try {
                                reacted = inbox.reactToPrivateStory(story.id, "❤️")
                                error = !reacted
                            } finally { sending = false }
                        }
                    }, enabled = !sending, compact = true)
                    if (story.allowsReplies) DefaultAction("Reply", { replying = true }, compact = true)
                    if (receipts && inbox.storyViewReceiptsAllowed() && !sentView) DefaultAction("Send view receipt", {
                        inbox.reportPrivateStoryView(story.id)
                        sentView = true
                    }, compact = true)
                }
            }
        }
    }
}

@Composable
internal fun signalStoryComposerAvailable(): Boolean =
    Session.instance?.inbox?.collectAsStateWithLifecycle()?.value != null

private fun SignalPeer.storyAudience() = contact && !self && !changed && !request && !id.remoteId.startsWith("PNI:")

@Composable
internal fun SignalStoryComposer(close: () -> Unit) {
    val link = Session.instance
    val inbox = link?.inbox?.collectAsStateWithLifecycle()?.value
    if (link == null || inbox == null) {
        LaunchedEffect(Unit) { close() }
        return
    }
    val connection by link.provider.connection.collectAsStateWithLifecycle()
    key(inbox) {
        SignalStoryComposer(inbox, connection == com.vector.core.provider.ProviderConnectionState.Connected && !inbox.cached, close)
    }
}

@Composable
private fun SignalStoryComposer(inbox: SignalInbox, connected: Boolean, close: () -> Unit) {
    val context = LocalContext.current
    val peers by inbox.peers.collectAsStateWithLifecycle()
    val available = remember(peers) { peers.filter { it.storyAudience() }.sortedBy { it.name.lowercase() } }
    val scope = rememberCoroutineScope()
    var contactQuery by remember { mutableStateOf("") }
    var audience by remember { mutableStateOf(emptySet<com.vector.core.identity.CoreChatId>()) }
    var text by remember { mutableStateOf("") }
    var media by remember { mutableStateOf<com.vector.messenger.feature.DocumentDraft?>(null) }
    var replies by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var attempted by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            try {
                val selected = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    context.contentResolver.readDocumentDraft(uri, false)
                }
                require(selected.size in 1..104857600L && (selected.mime.startsWith("image/") || selected.mime.startsWith("video/")))
                media = selected
                notice = null
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { notice = "Select a readable photo or video up to 100 MiB." }
        }
    }
    val selected = audience.intersect(available.map { it.id }.toSet())
    DefaultDialog("New Signal story", { if (!busy) close() }) {
        if (!connected) Text("Reconnect to Signal to publish the story.")
        val attachment = media
        if (attachment == null) OutlinedTextField(text, { text = it }, enabled = !busy && !attempted,
            label = { Text("Story text") }, modifier = Modifier.fillMaxWidth())
        else Text(attachment.name)
        DefaultAction(if (attachment == null) "Choose photo or video" else "Remove media",
            { if (attachment == null) picker.launch(arrayOf("image/*", "video/*")) else media = null },
            enabled = !busy && !attempted)
        Text("Visible for 24 hours to the contacts you select.")
        Row {
            Checkbox(replies, { replies = it }, enabled = !busy && !attempted)
            Text("Allow replies and reactions")
        }
        OutlinedTextField(contactQuery, { contactQuery = it }, enabled = !busy && !attempted,
            singleLine = true, label = { Text("Find audience contacts") }, modifier = Modifier.fillMaxWidth())
        val matches = remember(available, contactQuery) {
            val query = contactQuery.trim().removePrefix("@")
            available.filter { it.name.contains(query, true) || it.username.contains(query, true) || it.phone.contains(query) }
        }
        if (available.isEmpty()) Text("No eligible Signal contacts for this story.")
        LazyColumn(Modifier.weight(1f, fill = false)) {
            items(matches.size, key = { matches[it].stableKey }) { index ->
                val peer = matches[index]
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(peer.id in selected, { checked ->
                        if (checked && audience.size < 32) audience += peer.id
                        else if (!checked) audience -= peer.id
                    }, enabled = !busy && !attempted)
                    Column {
                        Text(peer.name)
                        if (peer.username.isNotBlank()) Text("@${peer.username}", style = androidx.compose.material3.MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
        notice?.let { Text(it) }
        if (attempted) DefaultAction("Done", close, enabled = !busy)
        else DefaultAction(if (busy) "Publishing…" else "Publish to ${selected.size} contacts", {
            if (!busy && !attempted && connected) {
                busy = true
                attempted = true
                scope.launch {
                try {
                    val source = attachment?.let { doc ->
                        SignalSource(doc.name, doc.mime, doc.size) {
                            checkNotNull(context.contentResolver.openInputStream(android.net.Uri.parse(doc.uri)))
                        }
                    }
                    val accepted = inbox.publishPrivateStory(selected, if (source == null) text.trim() else "", source, replies)
                    notice = "Signal accepted the story for $accepted of ${selected.size} selected contacts."
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { notice = "Could not confirm publication. Check before posting again." }
                finally { busy = false }
                }
            }
        }, enabled = connected && !busy && selected.isNotEmpty() && (attachment != null ||
            text.isNotBlank() && text.encodeToByteArray().size <= 2000))
    }
}
