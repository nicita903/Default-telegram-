package com.vector.messenger.feature.search

import androidx.compose.foundation.layout.*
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
import com.vector.messenger.feature.ComposerControl
import com.vector.messenger.feature.LocalAppearance

internal data class ContactFormOrigin(val action: ContactCreation, val bounds: Rect?)

internal val SearchContact.statusLabel: String
    get() = username?.takeUnless { name == "@$it" }?.let { "@$it" } ?: if (userId != null) "Telegram contact" else "Contact"

@Composable
internal fun ContactCreationActions(visible: Boolean, enabled: Boolean, onAction: (ContactFormOrigin) -> Unit) {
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
                horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                ContactCreation.entries.forEachIndexed { index, action ->
                    var bounds by remember { mutableStateOf<Rect?>(null) }
                    ComposerControl(contactCreationIcon(action), action.title, { onAction(ContactFormOrigin(action, bounds)) },
                        enabled = enabled && visible, label = action.label, stackedLabel = true, shape = DefaultDesign.controlShape,
                        modifier = Modifier.weight(1f).height(63.dp)
                            .menuItemReveal(motion, strength, 50 + index * 12, 184 + index * 12,
                                horizontal = 0, vertical = 7, scaleFrom = .96f)
                            .onGloballyPositioned { bounds = it.boundsInWindow() })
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
