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
import androidx.compose.ui.unit.sp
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

@Composable
internal fun ContactCreationActions(visible: Boolean, enabled: Boolean, search: MenuMotion, floating: Boolean,
    onAction: (ContactFormOrigin) -> Unit) {
    val appearance = LocalAppearance.current
    val motion = rememberMenuMotion(visible)
    val strength = VectorMotionSpec.strength(appearance)
    if (visible || motion.visible) {
        Box(Modifier.fillMaxWidth().clipToBounds().layout { measurable, constraints ->
            val content = measurable.measure(constraints)
            val height = (content.height * motion.progress).toInt()
            layout(content.width, height) { content.place(0, 0) }
        }) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp).testTag("search_create"),
                horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                ContactCreation.entries.forEachIndexed { index, action ->
                    var bounds by remember { mutableStateOf<Rect?>(null) }
                    val interaction = remember { MutableInteractionSource() }
                    val pressed by interaction.collectIsPressedAsState()
                    val scale = animateFloatAsState(if (pressed) VectorMotionSpec.pressScale(.96f, appearance) else 1f,
                        VectorMotionSpec.press(pressed, appearance), label = "Shortcut press")
                    val colors = DefaultDesign.colors
                    val fill = animateColorAsState(if (pressed) colors.text.copy(alpha = .14f) else composerControlSurface(),
                        VectorMotionSpec.feedback(appearance), label = "Shortcut surface")
                    val ready by remember(search, floating) {
                        derivedStateOf { shortcutReveal(search.progress, floating, index) >= .95f }
                    }
                    Box(Modifier.weight(1f).graphicsLayer {
                        // Reverse on the same timeline on dismissal, including interrupted drags.
                        val phase = shortcutReveal(search.progress, floating, index)
                        alpha = phase
                        translationY = (1f - phase) * strength * 6.dp.toPx()
                    }.menuItemReveal(motion, strength, 50 + index * 12, 184 + index * 12,
                        horizontal = 0, vertical = 7, scaleFrom = .96f)
                        .clickable(interactionSource = interaction, indication = null, role = Role.Button,
                            enabled = enabled && visible && ready) { onAction(ContactFormOrigin(action, bounds)) }
                        .padding(vertical = 6.dp)) {
                        Column(Modifier.fillMaxWidth().heightIn(min = 52.dp)
                            .onGloballyPositioned { bounds = it.boundsInWindow() }
                            .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
                            .clip(RoundedCornerShape(20.dp)).background(fill.value)
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)) {
                            DesignIcon(contactCreationIcon(action), null, Modifier.size(17.dp), tint = colors.text)
                            Text(action.title, color = colors.text, style = MaterialTheme.typography.labelMedium,
                                fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ContactCaption(text: String) {
    Text(text, color = DefaultDesign.colors.secondary, style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(vertical = 8.dp))
}
