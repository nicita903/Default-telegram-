package com.vector.messenger.feature

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
private val quickSections = listOf(
    "Activity" to activityFeatures,
    "Messages" to listOf(PrivacyCapability.LastSeenAndOnline, PrivacyCapability.ReadReporting),
)
private val sections = quickSections + listOf(
    "Media" to listOf(
    PrivacyCapability.StoryViewReporting, PrivacyCapability.MediaConsumptionReporting, PrivacyCapability.MediaViewingActivity))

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
internal fun GhostConversationControls(
    state: GhostState, preferences: PreferencesViewModel, working: Boolean, userId: Long,
) {
    val account = state.accountId ?: return
    val contact = com.vector.core.identity.CoreUserId(account, userId.toString())
    val active = state.contactPolicies[userId]?.contactEnabled ?: state.globalEnabled
        ?: (state.saved.enabled && userId in state.saved.contacts)
    val editable = state.initialized && !state.busy && !working
    key(contact) {
        GhostMenuRow(active, editable, toggle = {
            preferences.editConversationGhost(contact, ConversationGhostEdit.Enabled(it))
        }) {
            GhostQuickSettings(state, userId, editable && active, change = { feature, hide ->
                preferences.editConversationGhost(contact, ConversationGhostEdit.Hide(feature, hide))
            }, readMode = { mode ->
                preferences.editConversationGhost(contact, ConversationGhostEdit.ReadMode(mode))
            })
            state.error?.let { SettingsNote(it) }
        }
    }
}

@Composable
internal fun GhostQuickSettings(
    state: GhostState, userId: Long, enabled: Boolean, change: (PrivacyCapability, Boolean) -> Unit,
    readMode: (GhostReadMode) -> Unit,
) {
    val policy = state.contactPolicies[userId]
    val mode = policy?.contactReadMode ?: state.readMode
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        for ((_, capabilities) in quickSections) {
            for (feature in capabilities.filter(state::supports)) {
                val online = feature == PrivacyCapability.LastSeenAndOnline
                val hidden = policy?.value(feature) ?: state.saved.contacts[userId]?.overrideFor(feature)
                    ?: (feature in state.configuredSuppression)
                val subtitle = when {
                    online -> state.serverStatus()
                    state.capabilitySupport[feature] == PrivacySupport.Unverified -> "Local filter · remote behavior unverified"
                    else -> null
                }
                CompactSettingsRow(feature.label, icon = feature.icon, checked = hidden,
                    enabled = enabled, materialSwitch = true, subtitle = subtitle, subtitleLines = 2) {
                    change(feature, !hidden)
                }
                if (feature == PrivacyCapability.ReadReporting && hidden) {
                    SettingsSegments("Mark as read", listOf("After sending", "After typing", "Manually"),
                        mode.ordinal, enabled = enabled) {
                        if (it != mode.ordinal) readMode(GhostReadMode.entries[it])
                    }
                }
            }
        }
    }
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
            list.scrollToItem(if (activityFeatures.any(state::supports)) 2 else 1)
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
                GhostSurface {
                    CompactSettingsRow("Ghost Mode", leading = { GhostGlyph(master) }, checked = master,
                        materialSwitch = true, enabled = editable,
                        subtitle = if (state.globalEnabled == null && state.saved.enabled) "Previous contact settings retained" else "All accounts") {
                        enabled(!master)
                    }
                }
            }
            ghostSections(state, motion, editable && master, highlightOnline = highlightOnline, readMode = readMode) { feature, hide ->
                if (feature == PrivacyCapability.LastSeenAndOnline) onlineScope(GhostPolicyScope.Global, hide)
                else localPolicy(GhostPolicyScope.Global, feature, hide)
            }
            item("contact-exceptions") {
                CompactSettingsRow("Contact exceptions", icon = SettingsIcons.Controls, value = selectedIds.size.toString()) {
                    exceptionsOpen = true
                }
            }
            if (onlineSupported) item("provider-rules") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DefaultAction("Refresh privacy", refresh, Modifier.weight(1f), enabled = !state.busy, compact = true)
                    if (!state.confirmed) DefaultAction("Apply privacy changes", applyPrivacy, Modifier.weight(1f),
                        enabled = editable && !state.conflict, compact = true)
                }
                if (!master && (state.saved.journal.applied != null || state.saved.journal.pending != null))
                    DefaultAction("Restore previous managed rules", restore, enabled = editable && !state.conflict, compact = true)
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
        Column(Modifier.fillMaxWidth().fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.ghostReveal(contactMotion, 0), horizontalAlignment = Alignment.CenterHorizontally) {
                TelegramAvatar(name, contact?.photo, 48.dp, id, true, allowGallery = false)
                Text(name, Modifier.padding(vertical = 8.dp), color = DefaultDesign.colors.text, style = MaterialTheme.typography.titleLarge)
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("ghost_contact_policies")) {
                ghostSections(state, contactMotion, editable && contactOpen && saved != null, id) { feature, hide ->
                    if (feature == PrivacyCapability.LastSeenAndOnline) onlineContact(id, hide) else contactPolicy(id, feature, hide)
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
private fun GhostSurface(content: @Composable ColumnScope.() -> Unit) {
    // Draw the rounded background without masking the first and last rows of tall sections.
    Column(
        Modifier.fillMaxWidth().background(composerControlSurface(), DefaultDesign.panelShape)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        content = content,
    )
}

private fun androidx.compose.foundation.lazy.LazyListScope.ghostSections(
    state: GhostState, motion: MenuMotion, editable: Boolean, id: Long? = null,
    highlightOnline: Boolean = false, readMode: ((GhostReadMode) -> Unit)? = null,
    change: (PrivacyCapability, Boolean) -> Unit,
) {
    val saved = id?.let { state.saved.contacts[it] }
    val paused = id?.let { state.contactPolicies[it]?.contactEnabled }?.not()
        ?: (state.globalEnabled == false || state.globalEnabled == null && !state.saved.enabled)
    sections.forEachIndexed { index, (title, capabilities) ->
        val features = capabilities.filter(state::supports)
        if (features.isNotEmpty()) item(title) {
            Column(Modifier.ghostReveal(motion, index + 1)) {
                SettingsHeading(title)
                GhostSurface {
                    for (feature in features) {
                        val online = feature == PrivacyCapability.LastSeenAndOnline
                        val scoped = id?.let { state.contactPolicies[it]?.value(feature) }
                        val hidden = scoped ?: saved?.overrideFor(feature) ?: (feature in state.configuredSuppression)
                        val subtitle = when {
                            online && id != null && state.confirmed && state.serverFilter(id) == CapabilityStatus.Enabled -> "Provider rule · Hidden"
                            online && id != null && state.confirmed && state.serverFilter(id) == CapabilityStatus.Disabled -> "Provider rule · Allowed"
                            online -> state.serverStatus()
                            feature == PrivacyCapability.UploadActivity && scoped == null && saved != null && saved.uploading == null &&
                                feature !in saved.inheritedActivity && (saved.legacyRecordingUploads ?: saved.recording) ->
                                "Earlier setting hides recording uploads only"
                            paused -> null
                            id != null -> state.localStatus(feature, state.localFilter(id, feature) == CapabilityStatus.Enabled)
                            state.capabilitySupport[feature] == PrivacySupport.Unverified -> "Local filter · remote behavior unverified"
                            else -> null
                        }
                        Box(Modifier.testTag("ghost_policy_${feature.name}")) {
                            CompactSettingsRow(feature.label, icon = feature.icon, checked = hidden, enabled = editable,
                                materialSwitch = true, subtitle = subtitle, highlighted = online && highlightOnline, subtitleLines = 2) {
                                change(feature, !hidden)
                            }
                        }
                        if (feature == PrivacyCapability.ReadReporting && hidden && readMode != null)
                            SettingsSegments("Mark as read", listOf("After sending", "After typing", "Manually"),
                                state.readMode.ordinal, enabled = editable) { if (it != state.readMode.ordinal) readMode(GhostReadMode.entries[it]) }
                    }
                }
            }
        }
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
                    leadingIcon = MaterialSymbols.Search, surface = composerControlSurface(), shape = DefaultDesign.controlShape)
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
internal fun GhostOverlay(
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
