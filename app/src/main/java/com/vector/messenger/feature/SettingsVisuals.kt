package com.vector.messenger.feature

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextAlign
import com.vector.messenger.calling.CallIcons
import com.vector.messenger.design.*
import com.vector.messenger.navigation.gesture.excludeModuleGestures

/** Retain the app-specific ghost alongside standard Material symbols. */
internal object SettingsIcons {
    private fun line(name: String, draw: PathBuilder.() -> Unit) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = null, stroke = SolidColor(Color.Black), strokeLineWidth = 1.7f, strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round, pathBuilder = draw)
    }.build()
    val Palette get() = MaterialSymbols.Palette
    val Shield get() = MaterialSymbols.Shield
    val Speaker get() = MaterialSymbols.VolumeUp
    val Bell get() = MaterialSymbols.Notifications
    val User get() = MaterialSymbols.Person
    val Group get() = MaterialSymbols.Group
    val Forward get() = MaterialSymbols.Forward
    val Block get() = MaterialSymbols.Block
    val Key get() = MaterialSymbols.Key
    val Lock get() = MaterialSymbols.Lock
    val Devices get() = MaterialSymbols.Devices
    val Phone get() = MaterialSymbols.Call
    val Storage get() = MaterialSymbols.Storage
    val Controls get() = MaterialSymbols.Tune
    val Ghost by lazy { line("Ghost Mode") { moveTo(5f, 21f); lineTo(5f, 9f); curveTo(5f, 0f, 19f, 0f, 19f, 9f); lineTo(19f, 21f); lineTo(15f, 18f); lineTo(12f, 21f); lineTo(9f, 18f); close(); moveTo(9f, 9f); lineTo(9f, 11f); moveTo(15f, 9f); lineTo(15f, 11f) } }

    @Composable fun tint(icon: ImageVector): Color {
        val c = DefaultDesign.colors
        return when (LocalAppearance.current.iconTone) {
            IconTone.Monochrome -> c.secondary
            IconTone.Accent -> c.accent
            IconTone.Subtle -> {
                val semantic = when (icon) {
                    Palette, MaterialSymbols.GraphicEq -> c.lavender
                    Shield, Devices, MaterialSymbols.Security -> c.blue
                    Bell -> c.amber
                    Storage, MaterialSymbols.CleaningServices, VectorIcons.Download -> c.cyan
                    MaterialSymbols.Delete, Block, VectorIcons.Report -> c.coral
                    VectorIcons.Check -> c.mint
                    Ghost -> c.accent
                    else -> return c.secondary
                }
                accentForSurface(semantic, c.panel)
            }
        }
    }

    fun entry(id: String, page: String): ImageVector = when (id) {
        "typography" -> MaterialSymbols.TextFields
        "icons" -> Palette
        "app_background", "chat_background" -> MaterialSymbols.Wallpaper
        "messages" -> MaterialSymbols.FormatSize
        "composer" -> MaterialSymbols.EditNote
        "speed", "fast" -> MaterialSymbols.Speed
        "haptic", "lock_feedback" -> MaterialSymbols.Vibration
        "hold" -> MaterialSymbols.Timer
        "distance", "pull_distance", "modules", "sensitivity", "dismiss" -> MaterialSymbols.Swipe
        "auto_lock", "full_screen" -> Lock
        "lock_visible" -> MaterialSymbols.Visibility
        "pull" -> MaterialSymbols.Search
        "reset_appearance" -> VectorIcons.Refresh
        "volume", "ring_volume" -> Speaker
        "ringtone", "call_effects", "call_proximity" -> Phone
        "notification_groups" -> Group
        "notification_previews" -> VectorIcons.Chat
        "video_autoplay" -> MaterialSymbols.PlayCircle
        "verification" -> MaterialSymbols.Security
        else -> route(if (id.startsWith("tg_")) id else page)
    }

    fun route(route: String): ImageVector = when (route) {
        "appearance" -> Palette; "privacy" -> Shield; "sounds" -> MaterialSymbols.GraphicEq; "notifications" -> Bell
        "devices" -> Devices; "storage" -> Storage; "tg_cache" -> MaterialSymbols.CleaningServices; "music" -> VectorIcons.Music
        "messaging" -> VectorIcons.Chat; "calling", "tg_privacy_calls", "tg_privacy_p2p" -> CallIcons.Phone
        "tg_blocked" -> Block; "tg_privacy_seen" -> MaterialSymbols.VisibilityOff; "tg_privacy_phone" -> Phone
        "tg_privacy_photos" -> MaterialSymbols.PhotoLibrary; "tg_privacy_invites" -> Group; "tg_privacy_forward" -> Forward
        "tg_password" -> MaterialSymbols.Security; "tg_passcode" -> MaterialSymbols.Password; "tg_ghost" -> Ghost; "tg_downloads" -> VectorIcons.Download
        "tg_notifications_private" -> VectorIcons.Chat; "tg_notifications_groups" -> Group; "tg_notifications_channels" -> MaterialSymbols.Campaign
        "about" -> MaterialSymbols.Info; "contacts" -> MaterialSymbols.Contacts; "downloads" -> VectorIcons.Download
        else -> Controls
    }
}

@Composable internal fun SettingsModuleTile(title: String, icon: ImageVector, modifier: Modifier = Modifier, accent: Boolean = false, onClick: () -> Unit) {
    val colors = DefaultDesign.colors
    val appearance = LocalAppearance.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) VectorMotionSpec.pressScale(.98f, appearance) else 1f, VectorMotionSpec.press(pressed, appearance), label = "Settings tile press")
    val material = colors.panel.copy(alpha = if (appearance.interfaceStyle == InterfaceStyle.AuroraGlass && !appearance.amoledBlack) .72f else 1f)
    val fill by animateColorAsState(if (pressed) colors.raised else material, VectorMotionSpec.transition(appearance), label = "Settings tile tone")
    val haptic = LocalHapticFeedback.current
    Column(modifier.heightIn(min = 104.dp).excludeModuleGestures().graphicsLayer { scaleX = scale; scaleY = scale }
        .clip(RoundedCornerShape(18.dp)).background(fill)
        .clickable(interactionSource = interaction, indication = null, role = Role.Button) {
            if (appearance.haptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        }.padding(horizontal = 10.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
        DesignIcon(icon, null, Modifier.size(24.dp), tint = if (accent) colors.accent else SettingsIcons.tint(icon))
        Text(title, color = colors.text, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
    }
}

@Composable internal fun SettingsRadioRow(title: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = DefaultDesign.colors
    val haptic = LocalHapticFeedback.current
    val appearance = LocalAppearance.current
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).excludeModuleGestures().clip(RoundedCornerShape(14.dp))
        .background(if (selected) colors.accent.copy(alpha = .07f) else Color.Transparent)
        .selectable(selected, enabled = enabled, role = Role.RadioButton) {
            if (appearance.haptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        }.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Canvas(Modifier.size(20.dp)) {
            drawCircle(if (selected) colors.accent else colors.secondary, style = androidx.compose.ui.graphics.drawscope.Stroke(1.6.dp.toPx()))
            if (selected) drawCircle(colors.accent, radius = 5.dp.toPx())
        }
        Text(title, style = MaterialTheme.typography.bodyMedium, color = if (enabled) colors.text else colors.secondary)
    }
}

@Composable internal fun SettingsExplanation(title: String = "About this setting", text: String) {
    var open by remember { mutableStateOf(false) }
    CompactSettingsRow(title, icon = MaterialSymbols.Info, chevron = false) { open = !open }
    if (open) SettingsNote(text)
}
