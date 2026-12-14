package com.vector.messenger.feature

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.vector.core.ghost.*
import com.vector.messenger.design.*
import com.vector.messenger.navigation.gesture.excludeModuleGestures

@Composable
internal fun SelectiveGhostScreen(state: GhostState, enabled: (Boolean) -> Unit, select: (Long) -> Unit, remove: (Long) -> Unit,
    policy: (Long, ContactPrivacy) -> Unit, refresh: () -> Unit, applyPrivacy: () -> Unit, keepCurrent: () -> Unit, focus: String = "",
    showMaster: Boolean = true, onlineScope:((GhostPolicyScope,Boolean?)->Unit)?=null,
    onlineContact:((Long,Boolean?)->Unit)?=null, restore:(()->Unit)?=null) {
    var query by remember { mutableStateOf("") }
    val editable = state.initialized && !state.busy
    val contacts = remember(state.contacts) { state.contacts.associateBy { it.id } }
    val available = remember(state.contacts, state.saved.contacts, query) {
        state.contacts.filter { it.id !in state.saved.contacts && (it.name.contains(query.trim(), true) || it.username?.contains(query.trim(), true) == true) }
    }
    val selected = remember(state.saved.contacts, contacts, query) {
        state.saved.contacts.keys.sorted().filter { id ->
            val contact = contacts[id]
            query.isBlank() || contact?.name?.contains(query.trim(), true) == true ||
                contact?.username?.contains(query.trim(), true) == true || id.toString().contains(query.trim())
        }
    }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    var highlighted by remember(focus) { mutableStateOf(focus) }
    LaunchedEffect(focus) {
        if (focus.isNotEmpty()) { listState.scrollToItem(if (focus == "online") 1 else 0); kotlinx.coroutines.delay(1200); highlighted = "" }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("privacy_scroll"), state = listState, contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            SettingsHeading("Activity filters")
            if (showMaster) PreferenceToggle("Ghost Mode", state.saved.enabled, editable, enabled)
            Text(if (!state.initialized && state.error != null) "Selected-contact switch · Failed" else if (!state.initialized || state.operation == GhostOperation.Saving) "Selected-contact switch · Applying" else if (state.saved.enabled) "Selected-contact switch · Enabled" else "Selected-contact switch · Disabled",
                style = MaterialTheme.typography.labelSmall, color = DefaultDesign.colors.accent)
        }
        item {
            Text("Last Seen & Online", color = if (highlighted == "online") DefaultDesign.colors.accent else DefaultDesign.colors.text, style = MaterialTheme.typography.titleMedium)
            val onlineSupported=PrivacyCapability.LastSeenAndOnline in state.privacyCapabilities
            if(onlineSupported)state.accountId?.let {identity ->
                if(onlineScope!=null)listOf("Global" to GhostPolicyScope.Global,"Provider" to GhostPolicyScope.Provider(identity.providerId),"Account" to GhostPolicyScope.Account(identity)).forEach {(label,scope) ->
                    val override=state.onlineOverrides[scope]
                    DefaultAction("$label online policy · ${when(override){true->"Hide by default";false->"Keep baseline";null->"Inherit"}}",{
                        onlineScope(scope,when(override){null->true;true->false;false->null})
                    },enabled=editable,compact=true)
                }
            }
            Text("Provider confirmation · ${state.onlineStatus.name}",color=DefaultDesign.colors.secondary,style=MaterialTheme.typography.labelSmall)
            Text(when {
                state.operation == GhostOperation.Applying -> "Server exclusions · Applying"
                state.serverError != null || state.conflict -> "Server exclusions · Failed · refresh or review required"
                !state.serverLoaded -> "Server verification · Unsupported until rules are loaded"
                state.confirmed && !state.requestedOnline.managed -> "Current rules checked · existing exclusions may apply"
                state.confirmed -> "Requested privacy confirmed by provider"
                else -> "Server changes · Disabled · press Apply to commit"
            }, style = MaterialTheme.typography.bodySmall, color = DefaultDesign.colors.secondary)
            SettingsExplanation("How exceptions work", "Local filters and Telegram privacy are independent. Apply commits requested exceptions. Clear a requested exclusion or remove a contact, then Apply to restore managed server rules.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DefaultAction("Refresh privacy", refresh, enabled = !state.busy)
                if(onlineSupported)DefaultAction("Apply privacy changes", applyPrivacy, enabled = editable && !state.conflict && !state.confirmed)
            }
            if(onlineSupported && restore!=null && (state.saved.journal.applied!=null || state.saved.journal.pending!=null))
                DefaultAction("Restore previous managed rules",restore,enabled=editable && !state.conflict,compact=true)
            SettingsExplanation("Online privacy limits", "Requested policies require Apply and server verification. Hide by default preserves existing explicit exceptions. Keep baseline removes DEFAULT-managed restrictions; it does not make your account public. Telegram may briefly show activity after sending, reading or typing. This client avoids extra online announcements, but other clients and server exceptions remain outside its control.")
            if (state.conflict) {
                Text("Detected rule changes need review. Keeping current rules retains existing exclusions, including earlier Ghost Mode exclusions.", style = MaterialTheme.typography.bodySmall, color = DefaultDesign.colors.secondary)
                DefaultAction("Keep current server rules", keepCurrent, enabled = editable)
            }
            state.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = DefaultDesign.colors.accent) }
            state.serverError?.takeIf { it != state.error }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = DefaultDesign.colors.accent) }
        }
        item {
            Spacer(Modifier.height(12.dp))
            DefaultInput(query, { query = it }, "Search Telegram contacts", Modifier.fillMaxWidth().excludeModuleGestures(), leadingIcon = Icons.Default.Search)
            Text("Selected · ${state.saved.contacts.size}", style = MaterialTheme.typography.titleMedium)
            if (state.saved.contacts.isEmpty()) Text("No contacts selected", style = MaterialTheme.typography.bodySmall, color = DefaultDesign.colors.secondary)
        }
        items(selected, key = { "selected:$it" }, contentType = { "selected_contact" }) { id ->
            val contact = contacts[id]
            val name = contact?.name ?: "Unavailable contact"
            val value = state.saved.contacts.getValue(id)
            Column(Modifier.excludeModuleGestures()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TelegramAvatar(name, contact?.photo, 40.dp)
                    Column(Modifier.weight(1f)) {
                        Text(name, style = MaterialTheme.typography.bodyMedium)
                        Text(contact?.username?.let { "@$it" } ?: if (contact == null) "Stored Telegram ID · $id" else "Telegram contact", style = MaterialTheme.typography.labelSmall, color = DefaultDesign.colors.secondary)
                    }
                    DefaultIconControl(Icons.Default.Close, "Remove $name from Ghost Mode", { remove(id) }, enabled = editable, quiet = true)
                }
                if (PrivacyCapability.Typing in state.privacyCapabilities) {
                    PreferenceToggle("Suppress typing · $name", value.typing, editable) { policy(id, value.copy(typing = it)) }
                    Text("Typing filter · ${state.localFilter(id).name}", style = MaterialTheme.typography.labelSmall, color = DefaultDesign.colors.secondary)
                }
                if (PrivacyCapability.Recording in state.privacyCapabilities) {
                    PreferenceToggle("Suppress recording · $name", value.recording, editable) {
                        policy(id, value.copy(recording = it,
                            legacyRecordingUploads = value.legacyRecordingUploads ?: value.recording))
                    }
                    Text("Recording filter · ${state.localFilter(id, recording = true).name}", style = MaterialTheme.typography.labelSmall, color = DefaultDesign.colors.secondary)
                }
                if (PrivacyCapability.UploadActivity in state.privacyCapabilities) {
                    PreferenceToggle("Suppress upload activity · $name", value.uploading == true, editable) {
                        policy(id, value.copy(uploading = it))
                    }
                    if (value.uploading == null && (value.legacyRecordingUploads ?: value.recording)) Text("Existing setting hides recording upload indicators only",
                        style = MaterialTheme.typography.labelSmall, color = DefaultDesign.colors.secondary)
                }
                if (PrivacyCapability.ReadReporting in state.privacyCapabilities) {
                    PreferenceToggle("Suppress automatic reads · $name",
                        value.readReporting ?: (state.localFilter(id, PrivacyCapability.ReadReporting) == CapabilityStatus.Enabled),
                        editable) { policy(id, value.copy(readReporting = it)) }
                }
                if(PrivacyCapability.LastSeenAndOnline in state.privacyCapabilities) {
                    PreferenceToggle("Request Last Seen & Online exclusion · $name", value.status, editable) { policy(id, value.copy(status = it)) }
                    if(state.requestedOnline.restrictAll && onlineContact!=null)
                        PreferenceToggle("Allow online exception · $name",id in state.requestedOnline.allowedUsers,editable){onlineContact(id,if(it)false else null)}
                }
                listOf(PrivacyCapability.StoryViewReporting, PrivacyCapability.MediaConsumptionReporting, PrivacyCapability.MediaViewingActivity).forEach { feature ->
                    if (feature in state.privacyCapabilities && state.capabilitySupport[feature] != PrivacySupport.Unsupported) {
                        val label = when (feature) {
                            PrivacyCapability.StoryViewReporting -> "Suppress Story open reports"
                            PrivacyCapability.MediaConsumptionReporting -> "Suppress voice/video consumption reports"
                            else -> "Suppress media content-open reports"
                        }
                        val requested = when (feature) {
                            PrivacyCapability.StoryViewReporting -> value.storyViews
                            PrivacyCapability.MediaConsumptionReporting -> value.mediaConsumption
                            else -> value.mediaViewing
                        }
                        PreferenceToggle(label, requested ?: (state.localFilter(id, feature) == CapabilityStatus.Enabled), editable) { on ->
                            policy(id, when (feature) {
                                PrivacyCapability.StoryViewReporting -> value.copy(storyViews = on)
                                PrivacyCapability.MediaConsumptionReporting -> value.copy(mediaConsumption = on)
                                else -> value.copy(mediaViewing = on)
                            })
                        }
                        Text("Local filter · ${state.localFilter(id, feature).name} · ${state.capabilitySupport[feature]?.name ?: "Unverified"}",
                            style = MaterialTheme.typography.labelSmall, color = DefaultDesign.colors.secondary)
                    }
                }
                Text("Telegram exclusion · ${state.serverFilter(id).name}", style = MaterialTheme.typography.labelSmall, color = DefaultDesign.colors.secondary)
            }
        }
        item {
            Spacer(Modifier.height(12.dp))
            Text("Telegram contacts", style = MaterialTheme.typography.titleMedium)
        }
        items(available, key = { "contact:${it.id}" }, contentType = { "available_contact" }) { contact ->
            Row(Modifier.fillMaxWidth().excludeModuleGestures(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TelegramAvatar(contact.name, contact.photo, 40.dp)
                Column(Modifier.weight(1f)) {
                    Text(contact.name, style = MaterialTheme.typography.bodyMedium)
                    contact.username?.let { Text("@$it", style = MaterialTheme.typography.labelSmall, color = DefaultDesign.colors.secondary) }
                }
                DefaultIconControl(Icons.Default.Add, "Select ${contact.name} for Ghost Mode", { select(contact.id) }, enabled = editable, quiet = true)
            }
        }
        if (available.isEmpty()) item { Text("No matching unselected contacts", style = MaterialTheme.typography.bodySmall, color = DefaultDesign.colors.secondary) }
        item {
            SettingsExplanation("What Ghost Mode can hide", "The selected-contact switch controls local contact defaults; scoped policies remain independent. Local filters control activity indicators and automatic read reporting. Messages, recordings, uploads and explicit Mark as read actions still go through. Last Seen & Online exclusions are applied separately to your Telegram account. Story and media filters block supported open reports only; remote visibility is unverified. Previously suppressed reports stay suppressed after disabling a filter. Protected or disappearing content is blocked if suppression conflicts with required reporting. Normal reads and channel view counters are not hidden by media filters.")
        }
    }
}
