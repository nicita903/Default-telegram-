package com.vector.messenger.feature.search

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import com.vector.messenger.design.DesignIcon
import com.vector.messenger.feature.composerControlSurface
import com.vector.messenger.navigation.MenuMotion
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import com.vector.messenger.navigation.menuItemReveal
import com.vector.messenger.navigation.rememberMenuMotion
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.vector.messenger.design.DefaultDesign
import com.vector.messenger.design.VectorMotionSpec
import com.vector.messenger.feature.LocalAppearance

internal data class ContactFormOrigin(val action: ContactCreation, val bounds: Rect?)

internal val SearchContact.statusLabel: String
    get() = username?.takeUnless { name == "@$it" }?.let { "@$it" } ?: if (userId != null) "Telegram contact" else "Contact"

private data class CreationShortcut(
    val label: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val open: (Rect?) -> Unit,
)

@Composable
internal fun ContactCreationActions(visible: Boolean, enabled: Boolean, search: MenuMotion, floating: Boolean,
    allowTelegram: Boolean, onConversation: () -> Unit, onStory: (() -> Unit)?,
    onAction: (ContactFormOrigin) -> Unit) {
    val appearance = LocalAppearance.current
    val motion = rememberMenuMotion(visible)
    val strength = VectorMotionSpec.strength(appearance)
    if (!visible && !motion.visible) return

    val primary = buildList {
        add(CreationShortcut("New chat", com.vector.messenger.design.VectorIcons.Chat) { onConversation() })
        onStory?.let { open ->
            add(CreationShortcut("New story", com.vector.messenger.design.MaterialSymbols.AutoStories) { open() })
        }
    }
    val contactActions = if (allowTelegram) ContactCreation.entries.map { action ->
        CreationShortcut(action.label, contactCreationIcon(action)) { bounds ->
            onAction(ContactFormOrigin(action, bounds))
        }
    } else emptyList()

    Box(Modifier.fillMaxWidth().clipToBounds().layout { measurable, constraints ->
        val content = measurable.measure(constraints)
        val height = (content.height * motion.progress).toInt()
        layout(content.width, height) { content.place(0, 0) }
    }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp).testTag("search_create"),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(primary, contactActions).forEachIndexed { row, shortcuts ->
                if (shortcuts.isEmpty()) return@forEachIndexed
                val ready by remember(search, floating, row) {
                    derivedStateOf { shortcutReveal(search.progress, floating, row) >= .95f }
                }
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).graphicsLayer {
                    val phase = shortcutReveal(search.progress, floating, row)
                    alpha = phase
                    translationY = (1f - phase) * strength * 6.dp.toPx()
                }.menuItemReveal(motion, strength, 50 + row * 12, 184 + row * 12,
                    horizontal = 0, vertical = 7, scaleFrom = .96f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    shortcuts.forEach { shortcut ->
                        key(shortcut.label) {
                            CreationTile(shortcut, enabled && visible && ready, Modifier.weight(1f).fillMaxHeight())
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CreationTile(shortcut: CreationShortcut, enabled: Boolean, modifier: Modifier) {
    val appearance = LocalAppearance.current
    val colors = DefaultDesign.colors
    var bounds by remember { mutableStateOf<Rect?>(null) }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) VectorMotionSpec.pressScale(.97f, appearance) else 1f,
        VectorMotionSpec.press(pressed, appearance), label = "Shortcut press")
    val fill by animateColorAsState(if (pressed) colors.text.copy(alpha = .14f) else composerControlSurface(),
        VectorMotionSpec.feedback(appearance), label = "Shortcut surface")
    Row(modifier.heightIn(min = 48.dp)
        .onGloballyPositioned { bounds = it.boundsInWindow() }
        .graphicsLayer { scaleX = scale; scaleY = scale }
        .clip(RoundedCornerShape(14.dp)).background(fill)
        .clickable(interactionSource = interaction, indication = null, role = Role.Button,
            enabled = enabled) { shortcut.open(bounds) }.padding(horizontal = 6.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically) {
        DesignIcon(shortcut.icon, null, Modifier.size(17.dp), tint = colors.accent)
        Text(shortcut.label, color = colors.text, style = MaterialTheme.typography.labelMedium,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun ContactCaption(text: String) {
    Text(text, color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(vertical = 8.dp))
}
