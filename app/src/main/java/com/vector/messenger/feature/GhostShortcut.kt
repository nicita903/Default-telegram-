package com.vector.messenger.feature

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import com.vector.messenger.design.DefaultDesign
import com.vector.messenger.design.DefaultIconControl
import com.vector.messenger.design.VectorMotionSpec
import com.vector.messenger.navigation.gesture.excludeModuleGestures

@Composable
internal fun GhostShortcut(active: Boolean, editable: Boolean, toggle: () -> Unit, settings: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val appearance = LocalAppearance.current
    DefaultIconControl(SettingsIcons.Ghost, "Global Ghost Mode", {
        if (editable) {
            if (appearance.haptics) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            toggle()
        }
    }, Modifier.excludeModuleGestures().testTag("ghost_shortcut").semantics {
        role = Role.Switch
        toggleableState = ToggleableState(active)
    }, quiet = true, onLongClick = settings, iconContent = { GhostGlyph(active) })
}

@Composable
internal fun GhostGlyph(active: Boolean) {
    val colors = DefaultDesign.colors
    val progress = animateFloatAsState(if (active) 1f else 0f,
        VectorMotionSpec.menuTravel(active, 1f, LocalAppearance.current), label = "Ghost expression")
    val body = remember {
        Path().apply {
            moveTo(3f, 20.5f)
            lineTo(3f, 11f)
            cubicTo(3f, -1f, 21f, -1f, 21f, 11f)
            lineTo(21f, 20.5f)
            quadraticTo(21f, 22f, 19.7f, 21.3f)
            lineTo(16.5f, 19f)
            lineTo(12f, 22f)
            lineTo(7.5f, 19f)
            lineTo(4.3f, 21.3f)
            quadraticTo(3f, 22f, 3f, 20.5f)
            close()
        }
    }
    Canvas(Modifier.size(21.dp)) {
        val t = progress.value
        val ink = lerp(colors.text, colors.accent, t)
        scale(size.minDimension / 24f, pivot = Offset.Zero) {
            drawPath(body, ink, alpha = t)
            drawPath(body, ink, style = Stroke(1.9f, join = StrokeJoin.Round))
            val eyes = lerp(colors.text, colors.onAccent, t)
            for (side in listOf(-1f, 1f)) {
                val x = 12f + side * 3.6f
                val eye = Path().apply {
                    moveTo(x + side * 1.8f, 11f - 2f * t)
                    quadraticTo(x, 7.6f + 2.9f * t, x - side * 1.7f, 11f + .6f * t)
                    quadraticTo(x, 9.5f + 4.4f * t, x + side * 1.8f, 11f - 2f * t)
                    close()
                }
                drawPath(eye, eyes)
                drawPath(eye, eyes, style = Stroke(1.1f, join = StrokeJoin.Round))
            }
        }
    }
}
