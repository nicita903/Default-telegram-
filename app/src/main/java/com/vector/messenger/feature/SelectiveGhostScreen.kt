package com.vector.messenger.feature

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.vector.core.ghost.*
import com.vector.messenger.design.*
import com.vector.messenger.feature.search.MemberSelectionMark
import com.vector.messenger.feature.search.SelectedContactChip
import com.vector.messenger.navigation.MenuMotion
import com.vector.messenger.navigation.gesture.excludeModuleGestures
import com.vector.messenger.navigation.menuItemReveal
import com.vector.messenger.navigation.rememberMenuMotion
import kotlinx.coroutines.delay

private val activityFeatures = listOf(PrivacyCapability.Typing, PrivacyCapability.Recording, PrivacyCapability.UploadActivity)
private val visibilityFeatures = listOf(PrivacyCapability.ReadReporting, PrivacyCapability.LastSeenAndOnline,
    PrivacyCapability.StoryViewReporting, PrivacyCapability.MediaConsumptionReporting, PrivacyCapability.MediaViewingActivity)

private val PrivacyCapability.label get() = when (this) {
    PrivacyCapability.Typing -> "Hide typing"
    PrivacyCapability.Recording -> "Hide recording"
    PrivacyCapability.UploadActivity -> "Hide file uploading"
    PrivacyCapability.ReadReporting -> "Hide read receipts"
    PrivacyCapability.LastSeenAndOnline -> "Hide online status"
    PrivacyCapability.StoryViewReporting -> "Hide story views"
    PrivacyCapability.MediaConsumptionReporting -> "Hide media consumption"
    PrivacyCapability.MediaViewingActivity -> "Media content opens"
}

private val PrivacyCapability.icon get() = when (this) {
    PrivacyCapability.Typing -> VectorIcons.Chat
    PrivacyCapability.Recording -> VectorIcons.Microphone
    PrivacyCapability.UploadActivity -> VectorIcons.Attach
    PrivacyCapability.ReadReporting -> VectorIcons.Check
    PrivacyCapability.LastSeenAndOnline -> VectorIcons.Clock
    PrivacyCapability.StoryViewReporting -> VectorIcons.VideoCamera
    PrivacyCapability.MediaConsumptionReporting -> VectorIcons.Play
    PrivacyCapability.MediaViewingActivity -> SettingsIcons.Palette
}

private fun GhostState.supports(feature: PrivacyCapability) =
    feature in privacyCapabilities && capabilitySupport[feature] != PrivacySupport.Unsupported

private fun GhostState.localStatus(feature: PrivacyCapability, filtered: Boolean) = when {
    error != null -> "Refresh to verify local settings"
    !initialized || operation == GhostOperation.Saving -> "Pending"
    capabilitySupport[feature] == PrivacySupport.Unverified ->
        if (filtered) "Local filter on · remote behavior unverified" else "Remote behavior unverified"
    feature == PrivacyCapability.ReadReporting -> if (filtered) "Automatic reads hidden locally" else "Automatic reads allowed locally"
    filtered -> "Hidden by Default"
    else -> "Allowed by Default"
}

private fun GhostState.serverStatus() = when {
    operation == GhostOperation.Applying -> "Pending · applying provider rules"
    conflict || serverError != null -> "Failed · review provider rules"
    !serverLoaded -> "Unverified · provider rules unavailable"
    confirmed && requestedOnline.managed -> "Confirmed by provider"
    confirmed -> "Provider rules checked"
    else -> "Pending · apply requested changes"
}

@Composable
internal fun SelectiveGhostScreen(
    state: GhostState, enabled: (Boolean) -> Unit, selectContacts: (Set<Long>) -> Unit, remove: (Long) -> Unit,
    contactPolicy: (Long, PrivacyCapability, Boolean?) -> Unit,
    refresh: () -> Unit, applyPrivacy: () -> Unit, keepCurrent: () -> Unit, focus: String = "",
    onlineScope: (GhostPolicyScope, Boolean?) -> Unit, onlineContact: (Long, Boolean?) -> Unit,
    restore: () -> Unit, localPolicy: (GhostPolicyScope, PrivacyCapability, Boolean?) -> Unit,
    readMode: (GhostReadMode) -> Unit = {},
) {
    val appearance = LocalAppearance.current
    val haptic = LocalHapticFeedback.current
    val editable = state.initialized && !state.busy
    val contacts = remember(state.contacts) { state.contacts.associateBy { it.id } }
    val selectedKeys = state.saved.contacts.keys
    val selectedIds = remember(selectedKeys) { selectedKeys.toList() }
    val account = state.accountId
    var exceptionsOpen by rememberSaveable(account) { mutableStateOf(false) }
    var highlightOnline by remember(focus) { mutableStateOf(focus == "online") }
    var pickerOpen by remember(account) { mutableStateOf(false) }
    var contactOpen by remember(account) { mutableStateOf(false) }
    var contactId by remember(account) { mutableStateOf<Long?>(null) }
    val pickerMotion = key(account) { rememberMenuMotion(pickerOpen) }
    val contactMotion = key(account) { rememberMenuMotion(contactOpen) }
    val overlayVisible = pickerOpen || contactOpen || pickerMotion.visible || contactMotion.visible
    val list = key(exceptionsOpen) { rememberLazyListState() }
    var entered by remember { mutableStateOf(false) }
    val motion = rememberMenuMotion(entered)
    val master = state.globalEnabled == true
    val onlineSupported = state.supports(PrivacyCapability.LastSeenAndOnline)
    fun feedback() { if (appearance.haptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }

    androidx.activity.compose.BackHandler(exceptionsOpen && !overlayVisible) { exceptionsOpen = false }
    LaunchedEffect(Unit) { entered = true }
    LaunchedEffect(focus, onlineSupported, exceptionsOpen) {
        if (focus == "online" && onlineSupported && !exceptionsOpen) {
            list.scrollToItem(2 + activityFeatures.count { state.supports(it) })
            delay(com.vector.messenger.design.VectorMotionSpec.highlightMillis(appearance))
            highlightOnline = false
        }
    }

    LazyColumn(Modifier.fillMaxSize().testTag("privacy_scroll"), state = list,
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 28.dp)) {
        if (exceptionsOpen) {
            item("exceptions-header") {
                DefaultAction("Back to Ghost Mode", { feedback(); exceptionsOpen = false }, compact = true)
                SettingsHeading("Contact exceptions")
                SettingsNote("Everyone inherits global policies by default.")
                ComposerControl(VectorIcons.PersonPlus, "Select contacts", { feedback(); pickerOpen = true },
                    enabled = editable && !overlayVisible && selectedIds.size < 1000, label = "Select contacts",
                    shape = DefaultDesign.controlShape, modifier = Modifier.fillMaxWidth().height(52.dp))
                if (selectedIds.isEmpty()) SettingsNote("No contacts selected")
            }
            items(selectedIds, key = { "exception:$it" }) { id ->
                val contact = contacts[id]
                ContactDirectoryRow(contact?.name ?: "Unavailable contact", contact?.photo, id, true,
                    status = contact?.username?.let { "@$it" } ?: "Edit privacy policies", compact = true,
                    enabled = editable && !overlayVisible,
                    trailing = { DesignIcon(SettingsIcons.Controls, null, Modifier.size(20.dp), tint = DefaultDesign.colors.secondary) }) {
                    feedback()
                    contactId = id
                    contactOpen = true
                }
            }
        } else {
            item("master") {
                CompactSettingsRow("Ghost Mode", icon = SettingsIcons.Ghost, checked = master, enabled = editable,
                    subtitle = if (state.globalEnabled == null && state.saved.enabled) "Previous contact settings retained" else "All accounts") {
                    feedback()
                    enabled(!master)
                }
            }
            item("activity") { Box(Modifier.ghostReveal(motion, 1)) { SettingsHeading("Activity") } }
            items((activityFeatures + PrivacyCapability.LastSeenAndOnline).filter(state::supports), key = { it.name }) { feature ->
                val online = feature == PrivacyCapability.LastSeenAndOnline
                val hidden = if (online) state.requestedOnline.restrictAll else feature in state.accountSuppression
                val subtitle = when (feature) {
                    PrivacyCapability.LastSeenAndOnline -> state.serverStatus()
                    PrivacyCapability.UploadActivity -> "Local upload indicators"
                    else -> ""
                }
                Box(Modifier.ghostReveal(motion, 2)) {
                    CompactSettingsRow(feature.label, icon = feature.icon, checked = hidden, enabled = editable && master,
                        subtitle = subtitle, highlighted = online && highlightOnline, subtitleLines = 2) {
                        if (online) onlineScope(GhostPolicyScope.Global, !hidden) else localPolicy(GhostPolicyScope.Global, feature, !hidden)
                    }
                }
            }
            item("messages") { SettingsHeading("Messages") }
            if (state.supports(PrivacyCapability.ReadReporting)) item("read") {
                val hidden = PrivacyCapability.ReadReporting in state.accountSuppression
                CompactSettingsRow("Hide read receipts", icon = PrivacyCapability.ReadReporting.icon,
                    checked = hidden, enabled = editable && master) {
                    feedback()
                    localPolicy(GhostPolicyScope.Global, PrivacyCapability.ReadReporting, !hidden)
                }
                if (hidden) SettingsSegments("Mark as read", listOf("After sending", "After typing", "Manually"),
                    state.readMode.ordinal, enabled = editable && master) { if (it != state.readMode.ordinal) { feedback(); readMode(GhostReadMode.entries[it]) } }
            }
            item("media") { SettingsHeading("Media") }
            items(listOf(PrivacyCapability.StoryViewReporting, PrivacyCapability.MediaConsumptionReporting).filter(state::supports),
                key = { it.name }) { feature ->
                val hidden = feature in state.accountSuppression
                CompactSettingsRow(feature.label, icon = feature.icon, checked = hidden, enabled = editable && master,
                    subtitle = if (state.capabilitySupport[feature] == PrivacySupport.Unverified) "Local filter · live visibility unverified" else "") {
                    feedback()
                    localPolicy(GhostPolicyScope.Global, feature, !hidden)
                }
            }
            item("contact-exceptions") {
                CompactSettingsRow("Contact exceptions", icon = SettingsIcons.Controls, value = selectedIds.size.toString()) {
                    feedback()
                    exceptionsOpen = true
                }
            }
            if (onlineSupported) item("provider-rules") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DefaultAction("Refresh privacy", refresh, Modifier.weight(1f), enabled = !state.busy, compact = true)
                    if (!state.confirmed && !state.conflict) DefaultAction("Retry online privacy", applyPrivacy, Modifier.weight(1f),
                        enabled = editable, compact = true)
                }
                if (!master && (state.saved.journal.applied != null || state.saved.journal.pending != null))
                    DefaultAction("Restore previous rules", restore, enabled = editable && !state.conflict, compact = true)
                if (state.conflict) {
                    SettingsNote("Telegram privacy rules changed elsewhere.")
                    DefaultAction("Keep current server rules", keepCurrent, enabled = editable, compact = true)
                }
            }
            state.error?.let { message -> item("privacy-error") { SettingsNote(message) } }
            state.serverError?.takeIf { it != state.error }?.let { message -> item("server-error") { SettingsNote(message) } }
            item("privacy-limits") {
                SettingsNote("Telegram and other clients may still reveal activity. Protected media can require reporting; explicit Mark as read stays available.")
            }
        }
    }

    key(account) {
        GhostContactPicker(pickerOpen, pickerMotion, state.contacts, selectedKeys, editable, { pickerOpen = false }) { ids ->
            selectContacts(ids)
            pickerOpen = false
        }
    }

    val id = contactId
    if (id != null && (contactOpen || contactMotion.visible)) GhostOverlay(contactMotion, "Contact exception", contactOpen, { contactOpen = false }) {
        val contact = contacts[id]
        val name = contact?.name ?: "Unavailable contact"
        val saved = state.saved.contacts[id]
        val features = (activityFeatures + visibilityFeatures).filter(state::supports)
        Column(Modifier.fillMaxWidth().fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.ghostReveal(contactMotion, 0), horizontalAlignment = Alignment.CenterHorizontally) {
                TelegramAvatar(name, contact?.photo, 48.dp, id, true, allowGallery = false)
                Text(name, Modifier.padding(vertical = 8.dp), color = DefaultDesign.colors.text, style = MaterialTheme.typography.titleLarge)
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("ghost_contact_policies")) {
                items(features, key = { it.name }) { feature ->
                    val online = feature == PrivacyCapability.LastSeenAndOnline
                    val scoped = state.contactPolicies[id]?.value(feature)
                    val value = scoped ?: saved?.overrideFor(feature)
                    val status = when {
                        online && state.serverFilter(id) == CapabilityStatus.Enabled && state.confirmed -> "Current provider rule · Hidden"
                        online && state.serverFilter(id) == CapabilityStatus.Disabled && state.confirmed -> "Current provider rule · Allowed"
                        online -> state.serverStatus()
                        (state.globalEnabled == false || state.globalEnabled == null && !state.saved.enabled) && scoped == null && value != null -> "Selected-contact policy paused"
                        feature == PrivacyCapability.UploadActivity && scoped == null && saved != null && saved.uploading == null &&
                            feature !in saved.inheritedActivity && (saved.legacyRecordingUploads ?: saved.recording) ->
                            "Earlier setting hides recording uploads only"
                        else -> state.localStatus(feature, state.localFilter(id, feature) == CapabilityStatus.Enabled)
                    }
                    Box(Modifier.ghostReveal(contactMotion, 2 + features.indexOf(feature)).testTag("ghost_policy_${feature.name}")) {
                        GhostOverrideRow(feature.label, value, editable && contactOpen && saved != null, status) {
                            if (online) onlineContact(id, it) else contactPolicy(id, feature, it)
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().ghostReveal(contactMotion, 8), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DefaultAction("Remove exception", {
                    remove(id)
                    contactOpen = false
                }, Modifier.weight(1f), enabled = editable && contactOpen, destructive = true)
                ComposerControl(VectorIcons.Check, "Done", { feedback(); contactOpen = false }, enabled = contactOpen, label = "Done",
                    shape = DefaultDesign.controlShape, modifier = Modifier.weight(1f).height(52.dp))
            }
        }
    }
}

@Composable
private fun GhostOverrideRow(title: String, value: Boolean?, enabled: Boolean, subtitle: String, change: (Boolean?) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        SettingsSegments(title, listOf("Inherit", "Hide", "Allow"), when (value) { null -> 0; true -> 1; false -> 2 },
            enabled = enabled) { index ->
            val next = when (index) { 1 -> true; 2 -> false; else -> null }
            if (next != value) change(next)
        }
        Text(subtitle, color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(bottom = 6.dp))
    }
}

@Composable
private fun GhostContactPicker(open: Boolean, motion: MenuMotion, contacts: List<GhostContact>, excluded: Set<Long>,
    canEdit: Boolean, close: () -> Unit, confirm: (Set<Long>) -> Unit) {
    if (!open && !motion.visible) return
    var query by remember { mutableStateOf("") }
    var chosen by remember { mutableStateOf<Set<Long>>(emptySet()) }
    val haptic = LocalHapticFeedback.current
    val haptics = LocalAppearance.current.haptics
    val eligible = remember(contacts, excluded) { contacts.filter { it.id !in excluded } }
    val term = query.trim().removePrefix("@")
    val shown = remember(eligible, term) {
        if (term.isEmpty()) eligible else eligible.filter { it.name.contains(term, true) || it.username?.contains(term, true) == true }
    }
    val selected = remember(eligible, chosen) { if (chosen.isEmpty()) emptyList() else eligible.filter { it.id in chosen } }
    val availableSlots = (1000 - excluded.size).coerceAtLeast(0)
    val editable = open && canEdit
    fun feedback() { if (haptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
    fun toggle(id: Long) {
        feedback()
        chosen = if (id in chosen) chosen - id else chosen + id
    }

    GhostOverlay(motion, "Select contacts", open, close) {
        LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("ghost_contact_picker")) {
            item("search") {
                DefaultInput(query, { query = it }, "Search contacts", Modifier.ghostReveal(motion, 0).excludeModuleGestures(),
                    leadingIcon = Icons.Default.Search, surface = composerControlSurface(), shape = DefaultDesign.controlShape)
            }
            if (shown.isEmpty()) item("empty") { SettingsNote("No matching contacts") }
            items(shown, key = { it.id }) { contact ->
                val checked = contact.id in chosen
                ContactDirectoryRow(contact.name, contact.photo, contact.id, true, status = contact.username?.let { "@$it" } ?: "Contact",
                    modifier = Modifier.ghostReveal(motion, 2).semantics { this.selected = checked }, compact = true,
                    enabled = editable && (checked || selected.size < availableSlots), trailing = { MemberSelectionMark(checked) }) { toggle(contact.id) }
            }
        }
        if (selected.isNotEmpty()) LazyRow(Modifier.fillMaxWidth().ghostReveal(motion, 5).testTag("ghost_contact_chips"),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(selected, key = { it.id }) { contact ->
                SelectedContactChip(contact.name, contact.photo, contact.id, editable) { toggle(contact.id) }
            }
        }
        ComposerControl(VectorIcons.Check, "Confirm selection", {
            feedback()
            confirm(selected.map { it.id }.toSet())
        }, enabled = editable && selected.isNotEmpty() && selected.size <= availableSlots, label = "Confirm selection",
            shape = DefaultDesign.controlShape, modifier = Modifier.fillMaxWidth().height(52.dp).ghostReveal(motion, 7))
    }
}

@Composable
private fun GhostOverlay(
    motion: MenuMotion, title: String, open: Boolean, close: () -> Unit, content: @Composable ColumnScope.() -> Unit,
) {
    DefaultFloatingOverlay(onDismiss = { if (open) close() }, transitionProgress = motion.progress) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), contentAlignment = Alignment.Center) {
            val height = maxHeight * .92f
            Box(Modifier.matchParentSize().clickable(remember { MutableInteractionSource() }, indication = null) { if (open) close() })
            Column(Modifier.widthIn(max = 440.dp).fillMaxWidth().height(height).padding(horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(title, Modifier.ghostReveal(motion, 0).padding(vertical = 8.dp),
                    color = DefaultDesign.colors.text, style = MaterialTheme.typography.titleLarge)
                content()
            }
        }
    }
}

@Composable
private fun Modifier.ghostReveal(motion: MenuMotion, index: Int): Modifier = menuItemReveal(
    motion, VectorMotionSpec.strength(LocalAppearance.current), 50 + index * 12, 184 + index * 12,
    horizontal = 0, vertical = 7, scaleFrom = .96f,
)
