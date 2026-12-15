package com.vector.messenger.feature

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vector.messenger.design.*
import com.vector.messenger.navigation.gesture.excludeModuleGestures

@Composable
internal fun SettingsGroup(modifier: Modifier = Modifier, first: Boolean = true, last: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    val shape = when {
        first && last -> DefaultDesign.groupShape
        first -> DefaultDesign.groupShape.copy(bottomStart = androidx.compose.foundation.shape.CornerSize(0.dp),
            bottomEnd = androidx.compose.foundation.shape.CornerSize(0.dp))
        last -> DefaultDesign.groupShape.copy(topStart = androidx.compose.foundation.shape.CornerSize(0.dp),
            topEnd = androidx.compose.foundation.shape.CornerSize(0.dp))
        else -> androidx.compose.ui.graphics.RectangleShape
    }
    Column(
        modifier.fillMaxWidth().background(composerControlSurface(), shape)
            .padding(horizontal = DefaultDesign.rowGap).padding(top = if (first) 4.dp else 0.dp, bottom = if (last) 4.dp else 0.dp)
    ) {
        content()
        if (!last) DefaultRule(Modifier.padding(start = DefaultDesign.iconSize + DefaultDesign.rowGap))
    }
}

internal val LocalSettingsHighlight = staticCompositionLocalOf { "" }

@Composable
internal fun CompactSettingsRow(title: String, value: String = "", icon: ImageVector = SettingsIcons.Controls,
    subtitle: String? = null, checked: Boolean? = null, enabled: Boolean = true, chevron: Boolean = checked == null,
    selected: Boolean = false, highlighted: Boolean = LocalSettingsHighlight.current == title,
    leading: (@Composable () -> Unit)? = null, subtitleLines: Int = 1, onClick: () -> Unit) {
    val colors = DefaultDesign.colors
    val appearance = LocalAppearance.current
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) VectorMotionSpec.pressScale(VectorMotionSpec.RowPress, appearance) else 1f,
        VectorMotionSpec.press(pressed, appearance), label = "Setting press")
    val fill by animateColorAsState(if (pressed || highlighted) colors.accent.copy(alpha = .08f) else Color.Transparent,
        VectorMotionSpec.feedback(appearance), label = "Setting focus")
    val reveal = revealSetting(highlighted)
    val click = { if (appearance.haptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onClick() }
    val action = if (checked != null) Modifier.toggleable(checked, enabled = enabled, role = Role.Switch,
        interactionSource = interaction, indication = null, onValueChange = { click() })
        else Modifier.clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button, onClick = click)
    Row(Modifier.fillMaxWidth().heightIn(min = DefaultDesign.rowHeight).then(reveal).excludeModuleGestures()
        .graphicsLayer { scaleX = scale; scaleY = scale }.clip(DefaultDesign.rowShape).background(fill)
        .then(action).semantics(mergeDescendants = true) { if (value.isNotEmpty()) stateDescription = value else if (selected) stateDescription = "Selected" }
        .padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DefaultDesign.rowGap)) {
        if (leading != null) leading() else DesignIcon(icon, null, Modifier.size(DefaultDesign.iconSize), tint = if (selected) colors.accent else if (!enabled) colors.secondary else SettingsIcons.tint(icon))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = if (enabled) colors.text else colors.secondary, style = MaterialTheme.typography.titleSmall, maxLines = 4, overflow = TextOverflow.Ellipsis)
            if (value.isNotEmpty()) Text(value, color = if (selected) colors.accent else colors.secondary,
                style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, color = colors.secondary, style = MaterialTheme.typography.bodySmall, maxLines = maxOf(2, subtitleLines), overflow = TextOverflow.Ellipsis)
        }

        if (checked != null) {
            androidx.compose.material3.Switch(checked, onCheckedChange = null, enabled = enabled,
                colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = colors.accent, checkedThumbColor = colors.onAccent))
        } else if (selected) DesignIcon(VectorIcons.Check, null, Modifier.size(DefaultDesign.secondaryIcon), tint = colors.accent)
        else if (chevron) DesignIcon(MaterialSymbols.KeyboardArrowRight, null, Modifier.size(DefaultDesign.secondaryIcon), tint = colors.secondary)
    }
}

@Composable
internal fun SettingsHeading(title: String) {
    Text(title, Modifier.padding(top = 16.dp, bottom = 8.dp).semantics { heading() },
        color = DefaultDesign.colors.text, style = MaterialTheme.typography.titleMedium)
}

@Composable
internal fun SettingsSegments(title: String, options: List<String>, selected: Int, enabled: Boolean = true, onSelect: (Int) -> Unit) {
    val colors = DefaultDesign.colors
    val appearance = LocalAppearance.current
    val highlighted = title.isNotEmpty() && LocalSettingsHighlight.current == title
    Column(Modifier.fillMaxWidth().then(revealSetting(highlighted)).excludeModuleGestures().padding(vertical = 8.dp)
        .background(if (highlighted) colors.accent.copy(alpha = .08f) else Color.Transparent)) {
        if (title.isNotEmpty()) Text(title, color = colors.text, style = MaterialTheme.typography.bodyMedium)
        BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        val scale = androidx.compose.ui.platform.LocalDensity.current.fontScale
        if (options.any { it.length * 6.5f * scale + 16 > maxWidth.value / options.size }) {
            Column(Modifier.selectableGroup()) {
                options.forEachIndexed { index, label ->
                    SettingsRadioRow(label, selected == index, enabled) { onSelect(index) }
                }
            }
            return@BoxWithConstraints
        }
        val cell = maxWidth / options.size.coerceAtLeast(1)
        val position by androidx.compose.animation.core.animateDpAsState(cell * selected.coerceAtLeast(0),
            androidx.compose.animation.core.tween(VectorMotionSpec.duration(200, appearance)), label = "Setting selection position")
        Box(Modifier.matchParentSize()) {
            Box(Modifier.offset(x = position).width(cell).fillMaxHeight().clip(DefaultDesign.rowShape).background(colors.accent.copy(alpha = .13f)))
        }
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            options.forEachIndexed { index, label ->
                val haptic = LocalHapticFeedback.current
                val enabledHaptic = LocalAppearance.current.haptics
                Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(DefaultDesign.rowShape)
                    .selectable(index == selected, enabled = enabled, role = Role.RadioButton) {
                        if (enabledHaptic) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelect(index)
                    }.padding(horizontal = 8.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
                    Text(label, color = if (enabled && index == selected) colors.accent else colors.secondary,
                        style = MaterialTheme.typography.labelMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        }
    }
}

@Composable
internal fun SettingsValueSlider(title: String, value: String, selected: Int, options: Int, onSelect: (Int) -> Unit) {
    val appearanceStore = LocalPersonalization.current?.personalization
    val highlighted = LocalSettingsHighlight.current == title
    Column(Modifier.fillMaxWidth().then(revealSetting(highlighted)).excludeModuleGestures().padding(vertical = 8.dp)
        .background(if (highlighted) DefaultDesign.colors.accent.copy(alpha = .08f) else Color.Transparent)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DefaultDesign.rowGap)) {
            Text(title, Modifier.weight(1f), color = DefaultDesign.colors.text, style = MaterialTheme.typography.bodyMedium)
            Text(value, color = DefaultDesign.colors.accent, style = MaterialTheme.typography.labelMedium)
        }
        Slider(value = selected.coerceAtLeast(0).toFloat(), onValueChange = { next ->
            val index = next.roundToInt().coerceIn(0, options - 1)
            if (index != selected) onSelect(index)
        }, onValueChangeFinished = { appearanceStore?.flush() }, valueRange = 0f..(options - 1).coerceAtLeast(1).toFloat(), steps = (options - 2).coerceAtLeast(0),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = title; stateDescription = value },
            colors = SliderDefaults.colors(thumbColor = DefaultDesign.colors.accent, activeTrackColor = DefaultDesign.colors.accent,
                inactiveTrackColor = DefaultDesign.colors.secondary.copy(alpha = .18f)))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun revealSetting(highlighted: Boolean): Modifier {
    if (!highlighted) return Modifier
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(requester) {
        withFrameNanos { }
        requester.bringIntoView()
    }
    return Modifier.bringIntoViewRequester(requester)
}

@Composable
internal fun SettingsColorSelector(selected: Int, onSelect: (Int) -> Unit) {
    val names = listOf("Blue", "Violet", "Mint")
    val colors = listOf(Color(0xFF7C8CFF), Color(0xFFA78BFA), Color(0xFF48E3C0))
    Column(Modifier.fillMaxWidth().excludeModuleGestures().padding(vertical = 8.dp)) {
        Text("Accent color", color = DefaultDesign.colors.text, style = MaterialTheme.typography.bodyMedium)
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            colors.forEachIndexed { index, color ->
                Column(Modifier.weight(1f).heightIn(min = 64.dp).selectable(index == selected, role = Role.RadioButton) { onSelect(index) }
                    .padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(22.dp).background(color, CircleShape), contentAlignment = Alignment.Center) {
                        if (index == selected) DesignIcon(VectorIcons.Check, null, Modifier.size(14.dp), tint = Color.Black)
                    }
                    Text(names[index], color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable
internal fun SettingsStoragePanel(viewModel: PreferencesViewModel) {
    val state by viewModel.storage.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) { viewModel.refreshStorage() }
    fun size(value: Long?) = value?.let { android.text.format.Formatter.formatFileSize(context, it) } ?: if (state.loading) "Measuring…" else "Unavailable"
    Column(Modifier.fillMaxWidth()) {
        SettingsHeading("Storage usage")
        val media = state.telegramBytes
        val database = state.databaseBytes
        if (media != null && database != null) {
            Text(size(media + database), color = DefaultDesign.colors.text, style = MaterialTheme.typography.headlineLarge,
                modifier = Modifier.padding(top = 8.dp, bottom = 16.dp))
            val total = media + database
            Row(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(DefaultDesign.colors.raised)
                .semantics { contentDescription = "Telegram storage usage"; stateDescription = "Media ${size(media)}, database ${size(database)}" }) {
                if (total > 0) {
                    if (media > 0) Box(Modifier.weight((media.toDouble() / total).toFloat().coerceAtLeast(.001f)).fillMaxHeight().background(DefaultDesign.colors.accent))
                    if (database > 0) Box(Modifier.weight((database.toDouble() / total).toFloat().coerceAtLeast(.001f)).fillMaxHeight().background(DefaultDesign.colors.secondary.copy(alpha = .45f)))
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        listOf("App disk cache" to state.cacheBytes, "Telegram media" to state.telegramBytes, "Telegram database" to state.databaseBytes).forEach { (label, bytes) ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).background(if (LocalSettingsHighlight.current == label) DefaultDesign.colors.accent.copy(alpha = .08f) else Color.Transparent),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DefaultDesign.rowGap)) {
                Text(label, Modifier.weight(1f), color = DefaultDesign.colors.text, style = MaterialTheme.typography.bodyMedium)
                Text(size(bytes), color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelMedium)
            }
        }
        state.error?.let { Text(it, color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.bodySmall) }
        CompactSettingsRow("Refresh storage usage", icon = VectorIcons.Refresh, chevron = false, enabled = !state.loading) { viewModel.refreshStorage() }
    }
}
