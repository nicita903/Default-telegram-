package com.vector.messenger.feature

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vector.core.ChannelThread
import com.vector.core.Message
import com.vector.core.MessagePoll
import com.vector.messenger.design.*
import com.vector.messenger.telegram.ChannelSearchPage
import com.vector.messenger.telegram.TdlibExpressionClient
import com.vector.messenger.telegram.channelThread
import com.vector.messenger.telegram.sendChannelComment
import java.text.NumberFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal fun channelSubscribers(count: Int?): String? = count?.let {
    "${channelNumber(it)} ${if (it == 1) "subscriber" else "subscribers"}"
}

internal fun channelNumber(value: Int): String = NumberFormat.getIntegerInstance().format(value)

@Composable
private fun ChannelDialog(title: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    DefaultFloatingOverlay(onClose) {
        Column(Modifier.safeDrawingPadding().imePadding().padding(24.dp).widthIn(max = 440.dp).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = DefaultDesign.colors.text)
            content()
        }
    }
}

@Composable
internal fun ChannelSearchDialog(query: String, onQuery: (String) -> Unit, onClose: () -> Unit,
    search: suspend (String, Long) -> ChannelSearchPage, onResult: (Long) -> Unit) {
    var matches by remember(query) { mutableStateOf<List<Message>>(emptyList()) }
    var next by remember(query) { mutableStateOf<Long?>(null) }
    var ready by remember(query) { mutableStateOf(false) }
    var busy by remember(query) { mutableStateOf(query.isNotBlank()) }
    var error by remember(query) { mutableStateOf(false) }
    var from by remember(query) { mutableLongStateOf(0L) }
    var attempt by remember(query) { mutableIntStateOf(0) }
    val currentSearch by rememberUpdatedState(search)
    LaunchedEffect(query, attempt) {
        if (query.isBlank()) return@LaunchedEffect
        val cursor = from
        busy = true
        error = false
        try {
            if (cursor == 0L && attempt == 0) delay(230)
            val page = currentSearch(query.trim(), cursor)
            matches = (matches + page.matches).distinctBy(Message::id)
            next = page.nextFrom
            ready = true
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = true }
        finally { busy = false }
    }
    ChannelDialog("Search channel", onClose) {
        DefaultInput(query, onQuery, "Search posts", Modifier.fillMaxWidth())
        when {
            busy && !ready -> Text("Searching…", color = DefaultDesign.colors.secondary)
            error -> DefaultAction("Retry search", { attempt++ }, compact = true)
            ready && matches.isEmpty() && next == null -> Text("No matching posts", color = DefaultDesign.colors.secondary)
        }
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
            items(matches, key = { it.id }) { post ->
                Column(Modifier.fillMaxWidth().clickable { onResult(post.id) }.padding(vertical = 10.dp)) {
                    Text(post.text.ifBlank { post.media?.name?.takeIf(String::isNotBlank) ?: "Media post" },
                        color = DefaultDesign.colors.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(post.time, color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        next?.let { cursor ->
            DefaultAction(if (busy) "Loading posts…" else "More results", {
                from = cursor
                attempt++
            }, enabled = !busy && !error, compact = true)
        }
        DefaultAction("Done", onClose, compact = true)
    }
}

@Composable
internal fun ChannelCommentsDialog(client: TdlibExpressionClient, owner: Long, chat: Long, post: Long,
    onClose: () -> Unit, onDiscussion: ((Long) -> Unit)?, render: @Composable (Message) -> Unit) {
    val scope = rememberCoroutineScope()
    var thread by remember(owner, chat, post) { mutableStateOf<ChannelThread?>(null) }
    var busy by remember(owner, chat, post) { mutableStateOf(false) }
    var loadError by remember(owner, chat, post) { mutableStateOf(false) }
    var sendError by remember(owner, chat, post) { mutableStateOf(false) }
    var draft by remember(owner, chat, post) { mutableStateOf("") }

    suspend fun load(from: Long = 0) {
        busy = true
        loadError = false
        try {
            val result = client.channelThread(owner, chat, post, from)
            thread = if (from != 0L) result.copy(messages =
                (thread?.messages.orEmpty() + result.messages).distinctBy { it.id }) else result
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { loadError = true }
        finally { busy = false }
    }

    LaunchedEffect(owner, chat, post) { load() }
    ChannelDialog("Comments", onClose) {
        val current = thread
        if (current != null) {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp), reverseLayout = true,
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(current.messages, key = { it.id }) { comment ->
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (comment.outgoing) Alignment.End else Alignment.Start) {
                        comment.senderName?.let { Text(it, color = DefaultDesign.colors.accent, style = MaterialTheme.typography.labelSmall) }
                        render(comment)
                    }
                }
                current.nextFromMessageId?.let { from ->
                    item(key = "older") { DefaultAction("Older comments", { scope.launch { load(from) } }, enabled = !busy, compact = true) }
                }
            }
            if (current.messages.isEmpty()) Text("No comments yet", color = DefaultDesign.colors.secondary)
            if (current.canReply) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    DefaultInput(draft, { draft = it }, "Write a comment", Modifier.weight(1f), enabled = !busy)
                    Box(Modifier.size(52.dp)) {
                        ComposerControl(VectorIcons.Send, "Send comment", {
                            scope.launch {
                                busy = true
                                sendError = false
                                try {
                                    client.sendChannelComment(owner, chat, post, current.discussionChatId, draft.trim())
                                    draft = ""
                                } catch (cancelled: CancellationException) { throw cancelled }
                                catch (_: Exception) { sendError = true }
                                finally { busy = false }
                                if (!sendError) load()
                            }
                        }, enabled = !busy && draft.isNotBlank() && draft.length <= 4096)
                    }
                }
            }
            if (onDiscussion != null) DefaultAction("Open discussion group", {
                onClose()
                onDiscussion(current.discussionChatId)
            }, compact = true)
        }
        if (busy) Text("Loading…", color = DefaultDesign.colors.secondary)
        if (sendError) Text("Telegram could not confirm the comment.", color = DefaultDesign.colors.secondary)
        if (loadError) DefaultAction("Retry comments", { scope.launch { load() } }, compact = true)
        DefaultAction("Done", onClose, compact = true)
    }
}

@Composable
internal fun ChannelPollContent(poll: MessagePoll, onVote: ((List<Int>) -> Unit)?) {
    val chosen = remember(poll) { poll.options.indices.filter { poll.options[it].chosen }.toSet() }
    var selection by remember(poll) { mutableStateOf(chosen) }
    val canVote = onVote != null && poll.canVote
    Column(Modifier.widthIn(min = 142.dp).padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(poll.question, color = DefaultDesign.colors.text, style = MaterialTheme.typography.bodyMedium)
        poll.options.forEachIndexed { index, option ->
            val selected = if (poll.multiple && canVote) index in selection else option.chosen
            val label = option.text + if (poll.voters != null) " · ${option.percentage}%" else ""
            if (canVote) DefaultAction(label, {
                if (poll.multiple) selection = if (selected) selection - index else selection + index
                else onVote?.invoke(if (selected) emptyList() else listOf(index))
            }, icon = if (selected) VectorIcons.Check else null, compact = true)
            else Text(if (selected) "✓  $label" else label,
                color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.bodySmall)
        }
        if (poll.multiple && canVote) DefaultAction("Submit vote", { onVote?.invoke(selection.sorted()) },
            enabled = selection != chosen, compact = true)
        poll.voters?.let { Text("${channelNumber(it)} voted", color = DefaultDesign.colors.secondary,
            style = MaterialTheme.typography.labelSmall) }
    }
}
