package com.vector.messenger.feature.search

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vector.messenger.design.*
import com.vector.messenger.feature.ComposerControl
import com.vector.messenger.feature.ContactDirectoryRow
import com.vector.messenger.feature.LocalAppearance
import com.vector.messenger.feature.SettingsIcons
import com.vector.messenger.feature.composerControlSurface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun ContactCreationForm(
    origin: ContactFormOrigin, visible: Boolean, telegram: SearchTelegramContacts, suggestions: List<SearchContact>,
    feedback: () -> Unit, onDismiss: () -> Unit, onCreated: (CreatedConversation) -> Unit,
) {
    val action = origin.action
    // State lives with the floating form so its contents also survive the reverse transition.
    var busy by remember { mutableStateOf(false) }
    DefaultFloatingWorkspace(visible, action.title, onDismiss = { if (!busy) onDismiss() },
        originBounds = origin.bounds, borderlessForm = true) {
        var name by remember { mutableStateOf("") }
        var lastName by remember { mutableStateOf("") }
        var phone by remember { mutableStateOf("") }
        var description by remember { mutableStateOf("") }
        var username by remember { mutableStateOf("") }
        var isPublic by remember { mutableStateOf(false) }
        var photo by remember { mutableStateOf<String?>(null) }
        var memberQuery by remember { mutableStateOf("") }
        var members by remember { mutableStateOf(emptyMap<Long, SearchContact>()) }
        var found by remember { mutableStateOf(emptyList<SearchContact>()) }
        var error by remember { mutableStateOf<String?>(null) }
        val scope = rememberCoroutineScope()
        val appearance = LocalAppearance.current
        val editable = visible && !busy
        val choosePhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null && editable) photo = uri.toString()
        }
        val preview by produceState<android.graphics.Bitmap?>(null, photo, telegram) {
            value = photo?.let { telegram.previewPhoto(it) }
        }

        LaunchedEffect(memberQuery, visible) {
            if (action != ContactCreation.Group || !visible) return@LaunchedEffect
            found = emptyList()
            if (memberQuery.isNotBlank()) delay(260)
            try {
                found = telegram.find(memberQuery.trim())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Already loaded contacts remain available.
            }
        }

        val nameLabel = when (action) {
            ContactCreation.Contact -> "First name"
            ContactCreation.Group -> "Group name"
            ContactCreation.Channel -> "Channel name"
        }
        val submit = when (action) {
            ContactCreation.Contact -> "Add contact"
            ContactCreation.Group -> "Create group"
            ContactCreation.Channel -> "Create channel"
        }
        val validPhone = phone.count { it in '0'..'9' } in 7..15 && phone.all { it in "0123456789+ -()." }
        val validUsername = username.matches(Regex("[A-Za-z][A-Za-z0-9_]{4,31}"))
        val canSubmit = name.isNotBlank() && when (action) {
            ContactCreation.Contact -> validPhone
            ContactCreation.Group -> members.isNotEmpty()
            ContactCreation.Channel -> !isPublic || validUsername
        }
        val candidates = (found + suggestions.filter { it.name.contains(memberQuery.trim(), ignoreCase = true) })
            .filter { it.userId != null && it.userId != telegram.ownUser }.distinctBy { it.userId }
        fun toggleMember(contact: SearchContact) {
            val userId = contact.userId ?: return
            if (editable) {
                feedback()
                members = if (userId in members) members - userId else members + (userId to contact)
            }
        }

        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp).testTag("creation_form"),
            verticalArrangement = Arrangement.spacedBy(9.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
            item {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(action.title, color = DefaultDesign.colors.text, style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.semantics { heading() })
                    val display = listOf(name.trim(), lastName.trim()).filter { it.isNotBlank() }.joinToString(" ")
                    if (preview != null) {
                        Image(preview!!.asImageBitmap(), "Selected chat photo", Modifier.size(64.dp).clip(DefaultDesign.avatarShape),
                            contentScale = ContentScale.Crop)
                    } else ChatAvatar(display.ifBlank { action.label }, 64.dp)
                    if (action != ContactCreation.Contact) Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (photo == null) "Choose photo" else "Change photo",
                            Modifier.clickable(enabled = editable, role = Role.Button) {
                                feedback()
                                choosePhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            }.padding(9.dp), color = DefaultDesign.colors.accent)
                        if (photo != null) DefaultIconControl(Icons.Default.Close, "Remove photo",
                            { feedback(); photo = null }, enabled = editable, quiet = true)
                    }
                }
            }
            item { CreationInput(name, { if (editable) name = it.take(128) }, nameLabel) }
            if (action == ContactCreation.Contact) {
                item { CreationInput(lastName, { if (editable) lastName = it.take(128) }, "Last name (optional)") }
                item { CreationInput(phone, { if (editable) phone = it.take(32) }, "Phone number with country code", KeyboardType.Phone) }
            }
            if (action == ContactCreation.Channel) {
                item { CreationInput(description, { if (editable) description = it.take(255) }, "Description (optional)", multiline = true) }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(false, true).forEach { public ->
                            val label = if (public) "Public channel" else "Private channel"
                            ComposerControl(contactCreationIcon(action), label, {
                                if (public != isPublic) { feedback(); isPublic = public }
                            }, editable, label = label, selectedSurface = public == isPublic, shape = DefaultDesign.controlShape,
                                modifier = Modifier.weight(1f).height(48.dp).semantics { selected = public == isPublic })
                        }
                    }
                }
                if (isPublic) item { CreationInput(username, { if (editable) username = it.trim().removePrefix("@").take(32) }, "Public username") }
            }
            if (action == ContactCreation.Group) {
                item { CreationInput(memberQuery, { if (editable) memberQuery = it }, "Find members") }
                items(candidates, key = { it.key }) { person ->
                    val selected = person.userId?.let { it in members } == true
                    ContactDirectoryRow(person.name, person.photo, person.userId ?: 0L, true,
                        status = person.statusLabel, compact = true, enabled = editable,
                        modifier = Modifier.semantics { this.selected = selected },
                        trailing = { MemberSelectionMark(selected) }) { toggleMember(person) }
                }
            }
        }
        if (action == ContactCreation.Group) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                AnimatedContent(members.size, transitionSpec = {
                    fadeIn(VectorMotionSpec.feedback(appearance)) togetherWith fadeOut(VectorMotionSpec.feedback(appearance))
                }, label = "Member count") { count ->
                    ContactCaption(if (count == 0) "Choose members" else "$count selected")
                }
                if (members.isNotEmpty()) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.testTag("group_member_chips")) {
                        items(members.values.toList(), key = { it.key }) { person ->
                            SelectedContactChip(person.name, person.photo, person.userId ?: 0L, editable) { toggleMember(person) }
                        }
                    }
                }
            }
        }
        error?.let { message -> Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) { ContactCaption(message) } }
        ComposerControl(contactCreationIcon(action), submit, {
            if (!busy && canSubmit) {
                feedback()
                busy = true
                error = null
                scope.launch {
                    try {
                        val draft = ConversationDraft(name.trim(), lastName.trim(), phone.trim(), description.trim(),
                            members.keys, photo, username.takeIf { isPublic })
                        onCreated(telegram.create(action, draft))
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: SearchContactError) {
                        error = failure.message
                    } catch (_: Exception) {
                        error = "Telegram could not complete this request."
                    } finally {
                        busy = false
                    }
                }
            }
        }, enabled = editable && canSubmit, selectedSurface = true, label = if (busy) "Working…" else submit, shape = DefaultDesign.controlShape,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(56.dp).testTag("creation_submit"))
    }
}

@Composable
internal fun MemberSelectionMark(selected: Boolean) {
    val scale = animateFloatAsState(if (selected) 1f else .78f,
        VectorMotionSpec.feedback(LocalAppearance.current), label = "Member selection")
    val colors = DefaultDesign.colors
    Box(Modifier.size(24.dp).graphicsLayer { scaleX = scale.value; scaleY = scale.value }
        .background(if (selected) colors.accent else androidx.compose.ui.graphics.Color.Transparent, DefaultDesign.controlShape)
        .border(1.dp, if (selected) colors.accent else colors.secondary, DefaultDesign.controlShape),
        contentAlignment = Alignment.Center) {
        if (selected) DesignIcon(Icons.Default.Check, null, Modifier.size(15.dp), tint = colors.onAccent)
    }
}

@Composable
internal fun SelectedContactChip(
    name: String, photo: com.vector.core.profile.ProfilePhoto?, id: Long, enabled: Boolean, remove: () -> Unit,
) {
    Row(Modifier.widthIn(max = 172.dp).clip(DefaultDesign.controlShape).background(composerControlSurface())
        .padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        TelegramAvatar(name, photo, 26.dp, id, true, allowGallery = false)
        Text(name, Modifier.weight(1f, fill = false).padding(start = 6.dp),
            color = DefaultDesign.colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        DefaultIconControl(Icons.Default.Close, "Remove $name", remove, enabled = enabled, quiet = true)
    }
}

@Composable
private fun CreationInput(value: String, onChange: (String) -> Unit, label: String,
    keyboard: KeyboardType = KeyboardType.Text, multiline: Boolean = false) {
    DefaultInput(value, onChange, label, singleLine = !multiline, maxLines = if (multiline) 3 else 1,
        surface = composerControlSurface(), shape = DefaultDesign.controlShape, keyboardOptions = KeyboardOptions(keyboardType = keyboard))
}

internal fun contactCreationIcon(action: ContactCreation) = when (action) {
    ContactCreation.Contact -> VectorIcons.PersonPlus
    ContactCreation.Group -> SettingsIcons.Group
    ContactCreation.Channel -> VectorIcons.Megaphone
}
