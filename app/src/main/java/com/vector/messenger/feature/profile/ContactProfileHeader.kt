package com.vector.messenger.feature.profile

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import com.vector.core.ConversationSubtitle
import com.vector.messenger.calling.CallIcons
import com.vector.messenger.calling.VoiceCallAction
import com.vector.messenger.design.*
import com.vector.messenger.feature.LocalAppearance
import com.vector.messenger.feature.channelSubscribers
import com.vector.messenger.telegram.ContactDetails
import com.vector.messenger.telegram.SharedCategory
import kotlinx.coroutines.delay

@Composable
internal fun ContactProfileHeader(portrait: Portrait, height: androidx.compose.ui.unit.Dp, rounding: () -> Float, detail: ContactDetails?, presence: State<ConversationSubtitle>,
    loading: Boolean, busy: Boolean, error: String?, onBack: () -> Unit,
    onMute: () -> Unit, onRefresh: () -> Unit, onJoin: (() -> Unit)? = null, directory: Boolean = false,
    onSearch: (() -> Unit)? = null, onShare: (() -> Unit)? = null) {
    val overPhoto = LocalConversationCard.current && portrait.hasPhoto
    val secondary = if (overPhoto) Color.White.copy(alpha = .9f) else DefaultDesign.colors.secondary
    ProfileHero(portrait, height, rounding, subtitle = {
        if (detail?.user != null || (detail == null && !directory)) ContactPresence(presence, secondary)
        if (detail?.kind == com.vector.core.ChatKind.Channel) Text(
            channelSubscribers(detail.channel?.subscriberCount) ?: "Channel",
            style = MaterialTheme.typography.labelSmall, color = secondary)
        if (detail == null && loading && directory) Text("Loading Telegram profile…", color = secondary)
    }, actions = {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            val channel = detail?.kind == com.vector.core.ChatKind.Channel
            if (directory || channel) ProfileTile(VectorIcons.Chat, if (channel) "View channel" else "Message", onBack,
                Modifier.weight(1f), primary = true)
            if (detail?.canCall == true && detail.user != null) {
                VoiceCallAction(detail.user) { click, enabled, _ ->
                    ProfileTile(CallIcons.Phone, "Call", click, Modifier.weight(1f), enabled)
                }
            }
            if (!directory && onShare != null) {
                ProfileTile(VectorIcons.Share, "Share", onShare, Modifier.weight(1f), slot = 1)
            }
            if (detail?.channel?.canJoin == true && onJoin != null) {
                ProfileTile(MaterialSymbols.Add, "Join", onJoin, Modifier.weight(1f), !busy,
                    description = "Join channel")
            }
            if (detail?.canMute == true) {
                ProfileTile(if (detail.muted) VectorIcons.Muted else MaterialSymbols.Notifications,
                    if (detail.muted) "Unmute" else "Mute", onMute, Modifier.weight(1f), !busy,
                    description = if (detail.muted) "Unmute notifications" else "Mute notifications", slot = 2)
            }
            if (!directory && onSearch != null) {
                ProfileTile(MaterialSymbols.Search, "Search", onSearch, Modifier.weight(1f), slot = 3)
            }
        }
    }) {
        detail?.let {
            it.bio?.takeIf(String::isNotBlank)?.let { bio -> ContactInfoRow(MaterialSymbols.Info, bio) }
            it.username?.takeIf(String::isNotBlank)?.let { username -> ContactInfoRow(MaterialSymbols.AccountCircle, "@$username", "username") }
            it.channel?.publicLink?.let { link -> ContactInfoRow(MaterialSymbols.Link, link, "public link") }
            it.phone?.takeIf(String::isNotBlank)?.let { phone -> ContactInfoRow(CallIcons.Phone, "+${phone.trimStart('+')}", "phone number") }
        }
        if (directory && detail?.user != null) {
            detail.birthday?.let { ContactInfoRow(MaterialSymbols.Info, it, label = "Date of birth") }
            ContactInfoRow(MaterialSymbols.AccountCircle, detail.user.toString(), "user ID", "User ID")
            ContactInfoRow(VectorIcons.Clock, detail.registration ?: "Unavailable", label = "Registered")
            DirectoryStories(detail.chat)
        }
        if (error != null) {
            Text(error, style = MaterialTheme.typography.bodySmall, color = DefaultDesign.colors.secondary)
            DefaultAction("Retry profile", onRefresh, compact = true)
        }
    }
}

@Composable
internal fun ContactPresence(presence: State<ConversationSubtitle>, secondary: Color) {
    val current = presence.value
    if (current.text.isBlank()) return
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (current.online) Spacer(Modifier.size(8.dp).background(DefaultDesign.colors.online, DefaultDesign.avatarShape))
        Text(current.text, style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp),
            color = if (current.online) DefaultDesign.colors.online else secondary, maxLines = 1)
    }
}

@Composable
internal fun ContactInfoRow(icon: ImageVector, value: String, copyLabel: String? = null,
    label: String = when (copyLabel) {
        "username" -> "Username"
        "phone number" -> "Mobile"
        "public link" -> "Public link"
        else -> "Bio"
    }) {
    val colors = DefaultDesign.colors
    Row(Modifier.fillMaxWidth().background(colors.panel).heightIn(min = 54.dp).padding(start = 16.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!LocalConversationCard.current) DesignIcon(icon, null, Modifier.size(21.dp), tint = colors.accent)
        Column(Modifier.weight(1f).padding(vertical = 7.dp)) {
            Text(label, color = colors.accent, style = MaterialTheme.typography.labelMedium)
            Text(value, color = colors.text, style = MaterialTheme.typography.bodyMedium)
        }
        if (copyLabel != null) {
            val clipboard = LocalClipboardManager.current
            val haptic = LocalHapticFeedback.current
            val settings = LocalAppearance.current
            var feedback by remember(value) { mutableIntStateOf(0) }
            LaunchedEffect(feedback) {
                if (feedback > 0) { delay(950); feedback = 0 }
            }
            Box(Modifier.size(DefaultDesign.minimumTarget)) {
                DefaultIconControl(if (feedback == 0) VectorIcons.Copy else VectorIcons.Check,
                    if (feedback == 0) "Copy $copyLabel" else "Copied $copyLabel", {
                        clipboard.setText(AnnotatedString(value))
                        if (settings.haptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        feedback++
                    }, quiet = true)
            }
        }
    }
}

@Composable
internal fun ContactCategories(pager: PagerState, canvas: Color, select: (SharedCategory) -> Unit) {
    ProfileCategories(pager, canvas, SharedCategory.entries.map { it.label }) { select(SharedCategory.entries[it]) }
}

@Composable
internal fun ProfileCategories(pager: PagerState, canvas: Color, tabs: List<String>, select: (Int) -> Unit) {
    val settings = LocalAppearance.current
    val colors = DefaultDesign.colors
    val chosen = pager.targetPage
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    val gap = with(density) { 5.dp.roundToPx() }
    val widths = remember { mutableStateMapOf<String, Int>() }
    var viewport by remember { mutableIntStateOf(0) }
    val left = (0 until chosen).sumOf { (widths[tabs[it]] ?: 0) + gap }
    val width = widths[tabs[chosen]] ?: 0
    LaunchedEffect(chosen, left, width, viewport) {
        val target = (left - (viewport - width) / 2).coerceIn(0, scroll.maxValue)
        if (width > 0 && viewport > 0) {
            if (VectorMotionSpec.strength(settings) == 0f) scroll.scrollTo(target)
            else scroll.animateScrollTo(target, VectorMotionSpec.feedback(settings))
        }
    }
    Column(Modifier.fillMaxWidth().background(canvas).padding(horizontal = 13.dp, vertical = 4.dp)
        .testTag("contact_profile_categories")) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Shared content", style = MaterialTheme.typography.titleMedium, color = colors.text)
            Spacer(Modifier.weight(1f).height(1.dp).background(colors.line))

        }
        Box(Modifier.onSizeChanged { viewport = it.width }.horizontalScroll(scroll)) {
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                tabs.forEachIndexed { index, option ->
                    val selected = chosen == index
                    ProfileFilter(option, selected, Modifier.onSizeChanged { widths[option] = it.width }) { select(index) }
                }
            }
        }
    }
}

@Composable
internal fun ProfileFilter(label: String, selected: Boolean, modifier: Modifier = Modifier, onSelect: () -> Unit) {
    val colors = DefaultDesign.colors
    val settings = LocalAppearance.current
    val tint by animateColorAsState(if (selected) colors.accent.copy(alpha = .22f) else colors.text.copy(alpha = .055f),
        VectorMotionSpec.feedback(settings), label = "Profile filter background")
    val ink by animateColorAsState(if (selected) colors.accent else colors.secondary,
        VectorMotionSpec.feedback(settings), label = "Profile filter text")
    Box(modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(50))
        .selectable(selected, role = Role.Tab, onClick = onSelect), contentAlignment = Alignment.Center) {
        Text(label, color = ink, style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.background(tint, RoundedCornerShape(50)).padding(horizontal = 14.dp, vertical = 8.dp))
    }
}
