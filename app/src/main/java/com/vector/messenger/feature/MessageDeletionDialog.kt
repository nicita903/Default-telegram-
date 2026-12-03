package com.vector.messenger.feature

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import com.vector.core.*
import com.vector.messenger.design.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Uses the existing floating window, backdrop, themes and window transitions. */
@Composable
internal fun MessageDeletionDialog(chatId: Long, targets: List<MessageDeleteTarget>, viewModel: ChatsViewModel,
    onRemoved: (Set<Long>) -> Unit, onDismiss: () -> Unit) {
    var pending by remember(targets) { mutableStateOf(targets) }
    var permissions by remember(targets) { mutableStateOf<MessageDeletePermissions?>(null) }
    var everyone by remember(targets) { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val localOnly = pending.all { it.localCopy }
    LaunchedEffect(pending, refresh) {
        permissions = null
        permissions = viewModel.deletionPermissions(chatId, pending)
    }
    val allowed = permissions?.let { if (everyone) it.forEveryone else it.forMe } == true
    DefaultDialog(if (localOnly) "Delete local ${if (pending.size == 1) "copy" else "copies"}?" else "Delete ${pending.size} ${if (pending.size == 1) "message" else "messages"}?",
        { if (!working) onDismiss() }) {
        Column(Modifier.fillMaxWidth().heightIn(max=400.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (localOnly) Text("Remove the archived content only from Default. No Telegram deletion request will be sent.",
                color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.bodySmall)
            else {
                DefaultAction(if (!everyone) "● Delete for Me" else "○ Delete for Me", { everyone = false }, Modifier.fillMaxWidth().semantics { selected = !everyone },
                    enabled = !working && permissions?.forMe == true, compact = true)
                if (permissions?.forEveryone == true) DefaultAction(if (everyone) "● Delete for Everyone" else "○ Delete for Everyone",
                    { everyone = true }, Modifier.fillMaxWidth().semantics { selected = everyone }, enabled = !working, compact = true)
                if (permissions?.forMe == false && permissions?.forEveryone == true) Text("Telegram permits deletion for everyone only. Select that option explicitly to continue.",
                    color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.bodySmall)
                if (pending.any { it.localCopy }) Text("Archived copies in this selection will be removed only from Default.",
                    color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.bodySmall)
            }
            if (permissions == null) Text("Checking deletion permissions…", color = DefaultDesign.colors.secondary)
            permissions?.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            if (permissions?.let { !it.forMe && !it.forEveryone && it.error == null } == true) Text("Telegram does not permit deletion of the entire selection.",
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            if (permissions?.error != null) DefaultAction("Check permissions again", { refresh++ }, Modifier.fillMaxWidth(), enabled = !working, compact = true)
            DefaultAction(if (working) "Deleting…" else if (localOnly) { if (pending.size == 1) "Delete local copy" else "Delete local copies" } else "Delete",
                {
                    if (!working && allowed) {
                        working = true; error = null
                        scope.launch {
                            try {
                                val result = viewModel.deleteMessages(chatId, pending, everyone)
                                onRemoved(result.removed)
                                if (result.error == null) onDismiss()
                                else {
                                    val count = pending.size
                                    pending = pending.filterNot { it.id in result.removed }
                                    error = if (result.removed.isEmpty()) result.error else "${result.removed.size} of $count deleted. ${pending.size} not confirmed. ${result.error}"
                                }
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { error = "Deletion was not confirmed. Check the conversation before retrying." }
                            finally { working = false }
                        }
                    }
                }, Modifier.fillMaxWidth(), icon = Icons.Default.Delete, destructive = true, enabled = !working && allowed)
            DefaultAction("Cancel", onDismiss, Modifier.fillMaxWidth(), enabled = !working, compact = true)
        }
    }
}
