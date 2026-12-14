package com.vector.messenger.feature.profile

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.vector.core.ConversationSubtitle
import com.vector.messenger.calling.CallIcons
import com.vector.messenger.calling.VoiceCallAction
import com.vector.messenger.design.*
import com.vector.messenger.feature.ComposerControl
import com.vector.messenger.feature.LocalAppearance
import com.vector.messenger.feature.channelSubscribers
import com.vector.messenger.telegram.ContactDetails
import com.vector.messenger.telegram.SharedCategory
import kotlinx.coroutines.delay

@Composable
internal fun ContactProfileHeader(chat: Long, detail: ContactDetails?, presence: State<ConversationSubtitle>,
    loading: Boolean, busy: Boolean, error: String?, onBack: () -> Unit, onMenu: () -> Unit,
    onMute: () -> Unit, onRefresh: () -> Unit, onJoin: (() -> Unit)? = null) {
    val colors = DefaultDesign.colors
    val composer = LocalAppearance.current.composer
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 12.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            DefaultIconControl(Icons.AutoMirrored.Filled.ArrowBack, "Back to conversation", onBack, quiet = true)
            DefaultIconControl(Icons.Default.MoreVert, "Contact actions", onMenu, quiet = true)
        }
        if (detail != null) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp)) {
                TelegramAvatar(detail.name, detail.photo, 108.dp, detail.user ?: chat, detail.user != null)
                Text(detail.name, style = MaterialTheme.typography.titleLarge, color = colors.text, textAlign = TextAlign.Center)
                if (detail.user != null) ContactPresence(presence)
                if (detail.kind == com.vector.core.ChatKind.Channel) Text(
                    channelSubscribers(detail.channel?.subscriberCount) ?: "Channel",
                    style = MaterialTheme.typography.labelSmall, color = colors.secondary)
            }
        } else if (loading) {
            Text("Loading Telegram profile…", color = colors.secondary, modifier = Modifier.align(Alignment.CenterHorizontally))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Box(Modifier.weight(1f).height(48.dp)) {
                ComposerControl(VectorIcons.Chat, if (detail?.kind == com.vector.core.ChatKind.Channel) "View channel" else "Message",
                    onBack, enabled = true, inset = { 0.dp }, customColor = composer.buttons)
            }
            if (detail?.canCall == true && detail.user != null) {
                VoiceCallAction(detail.user) { click, enabled, _ ->
                    Box(Modifier.weight(1f).height(48.dp)) {
                        ComposerControl(CallIcons.Phone, "Call", click, enabled, inset = { 0.dp }, customColor = composer.buttons)
                    }
                }
            }
            if (detail?.channel?.canJoin == true && onJoin != null) {
                Box(Modifier.weight(1f).height(48.dp)) {
                    ComposerControl(Icons.Default.Add, "Join channel", onJoin, enabled = !busy, inset = { 0.dp },
                        label = "Join channel", customColor = composer.buttons)
                }
            }
            if (detail?.canMute == true) {
                Box(Modifier.weight(1f).height(48.dp)) {
                    ComposerControl(if (detail.muted) VectorIcons.Muted else Icons.Default.Notifications,
                        if (detail.muted) "Unmute notifications" else "Mute notifications", onMute, enabled = !busy,
                        inset = { 0.dp }, customColor = composer.buttons, animateIcon = true)
                }
            }
        }
        detail?.let {
            it.username?.takeIf(String::isNotBlank)?.let { username -> ContactInfoRow(Icons.Default.AccountCircle, "@$username", "username") }
            it.channel?.publicLink?.let { link -> ContactInfoRow(Icons.Default.Info, link, "public link") }
            it.phone?.takeIf(String::isNotBlank)?.let { phone -> ContactInfoRow(CallIcons.Phone, "+${phone.trimStart('+')}", "phone number") }
            it.bio?.takeIf(String::isNotBlank)?.let { bio -> ContactInfoRow(Icons.Default.Info, bio) }
        }
        if (error != null) {
            Text(error, style = MaterialTheme.typography.bodySmall, color = colors.secondary)
            DefaultAction("Retry profile", onRefresh, compact = true)
        }
    }
}

@Composable
private fun ContactPresence(presence: State<ConversationSubtitle>) {
    val current = presence.value
    if (current.text.isNotBlank()) Text(current.text, style = MaterialTheme.typography.labelSmall,
        color = if (current.online) DefaultDesign.colors.accent else DefaultDesign.colors.secondary)
}

@Composable
internal fun ContactInfoRow(icon: ImageVector, value: String, copyLabel: String? = null) {
    val colors = DefaultDesign.colors
    Row(Modifier.fillMaxWidth().heightIn(min = 34.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        DesignIcon(icon, null, Modifier.size(19.dp), tint = colors.secondary)
        Text(value, Modifier.weight(1f), color = colors.text, style = MaterialTheme.typography.bodyMedium)
        if (copyLabel != null) {
            val clipboard = LocalClipboardManager.current
            val haptic = LocalHapticFeedback.current
            val settings = LocalAppearance.current
            var feedback by remember(value) { mutableIntStateOf(0) }
            LaunchedEffect(feedback) {
                if (feedback > 0) { delay(950); feedback = 0 }
            }
            Box(Modifier.size(42.dp, 38.dp)) {
                ComposerControl(if (feedback == 0) VectorIcons.Copy else VectorIcons.Check,
                    if (feedback == 0) "Copy $copyLabel" else "Copied $copyLabel", {
                        clipboard.setText(AnnotatedString(value))
                        if (settings.haptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        feedback++
                    }, enabled = true, inset = { 4.dp }, animateIcon = true)
            }
        }
    }
}

@Composable
internal fun ContactCategories(pager: PagerState, canvas: Color, select: (SharedCategory) -> Unit) {
    val settings = LocalAppearance.current
    val colors = DefaultDesign.colors
    val tabs = SharedCategory.entries
    val chosen = pager.targetPage
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    val gap = with(density) { 20.dp.roundToPx() }
    val underline = with(density) { 24.dp.roundToPx() }
    val widths = remember { mutableStateMapOf<SharedCategory, Int>() }
    var viewport by remember { mutableIntStateOf(0) }
    val left = (0 until chosen).sumOf { (widths[tabs[it]] ?: 0) + gap }
    val width = widths[tabs[chosen]] ?: 0
    val center = left + width / 2
    val offset = animateIntAsState(center - underline / 2, VectorMotionSpec.feedback(settings), label = "Shared category underline")
    LaunchedEffect(chosen, left, width, viewport) {
        val target = when {
            left < scroll.value -> left
            left + width > scroll.value + viewport -> left + width - viewport
            else -> scroll.value
        }.coerceIn(0, scroll.maxValue)
        if (width > 0 && viewport > 0) {
            if (VectorMotionSpec.strength(settings) == 0f) scroll.scrollTo(target)
            else scroll.animateScrollTo(target, VectorMotionSpec.feedback(settings))
        }
    }
    Column(Modifier.fillMaxWidth().background(canvas).padding(horizontal = 20.dp, vertical = 8.dp)
        .testTag("contact_profile_categories")) {
        Text("SHARED CONTENT", style = MaterialTheme.typography.labelSmall, color = colors.secondary)
        Box(Modifier.onSizeChanged { viewport = it.width }.horizontalScroll(scroll)) {
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                tabs.forEachIndexed { index, option ->
                    val selected = chosen == index
                    val color by animateColorAsState(if (selected) colors.accent else colors.secondary,
                        VectorMotionSpec.feedback(settings), label = "Shared category")
                    Column(Modifier.onSizeChanged { widths[option] = it.width }
                        .selectable(selected, role = Role.Tab) { select(option) }.padding(top = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(option.label, color = color, style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(9.dp))
                    }
                }
            }
            if (width > 0) Box(Modifier.align(Alignment.BottomStart).offset { IntOffset(offset.value, 0) }
                .width(24.dp).height(1.dp).background(colors.accent))
        }
    }
}
