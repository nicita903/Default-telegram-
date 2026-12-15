package com.vector.messenger.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import com.vector.messenger.design.DesignIcon as Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.drawBehind
import androidx.compose.animation.*
import androidx.compose.animation.core.MutableTransitionState
import com.vector.messenger.feature.LocalAppearance

@Composable
fun DefaultIconControl(
    icon: ImageVector, description: String, onClick: () -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true, emphasized: Boolean = false, quiet: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    iconContent: (@Composable (androidx.compose.ui.graphics.Color) -> Unit)? = null,
) {
    val colors = DefaultDesign.colors
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val settings = LocalAppearance.current
    val ink = colors.accent
    val scale = animateFloatAsState(if (pressed) VectorMotionSpec.pressScale(VectorMotionSpec.ControlPress) else 1f, VectorMotionSpec.press(pressed, settings), label = "Control compression")
    val fill = animateColorAsState(if (pressed) colors.raised else if (emphasized && enabled) colors.accent else if (quiet) Color.Transparent else colors.panel.copy(alpha = .88f), VectorMotionSpec.feedback(settings), label = "Control state")
    Box(modifier.size(DefaultDesign.minimumTarget).graphicsLayer { scaleX = scale.value; scaleY = scale.value }
        .clip(DefaultDesign.controlShape)
        // Keep quiet list-row controls on their original paint path. The measured
        // deferred-color benefit is retained for normal filled controls.
        .then(if (quiet) Modifier.background(fill.value) else Modifier.drawBehind { drawRect(fill.value) })
        .border(1.dp, if (focused) ink else Color.Transparent, DefaultDesign.controlShape)
        .then(if (onLongClick == null) Modifier.clickable(interactionSource = interaction, indication = null,
            enabled = enabled, role = Role.Button, onClick = onClick)
        else Modifier.combinedClickable(interactionSource = interaction, indication = null, enabled = enabled,
            role = Role.Button, onClick = onClick, onLongClick = onLongClick, hapticFeedbackEnabled = settings.haptics)),
        contentAlignment = Alignment.Center) {
        val tint = if (!enabled) colors.secondary.copy(alpha = .5f) else if (emphasized) colors.onAccent else colors.text
        if (iconContent == null) Icon(icon, description, Modifier.size(DefaultDesign.iconSize), tint = tint)
        else Box(Modifier.size(DefaultDesign.iconSize).semantics { contentDescription = description }) { iconContent(tint) }
    }
}

@Composable
fun DefaultAction(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    icon: ImageVector? = null, emphasized: Boolean = false, enabled: Boolean = true, compact: Boolean = false,
    destructive: Boolean = false, animateTone: Boolean = false,
) {
    val colors = DefaultDesign.colors
    val floating = LocalFloatingContent.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val appearance = LocalAppearance.current
    val scale = animateFloatAsState(if (pressed) VectorMotionSpec.pressScale(VectorMotionSpec.ActionPress) else 1f, VectorMotionSpec.press(pressed, appearance), label = "Action compression")
    val background = when {
        floating -> if (pressed) colors.raised.copy(alpha = .6f) else Color.Transparent
        emphasized && pressed -> colors.pressedAccent
        emphasized -> colors.accent
        pressed -> colors.raised
        else -> colors.panel
    }
    val surface = if (animateTone) {
        val tone = animateColorAsState(background, VectorMotionSpec.feedback(appearance), label = "Action tone")
        Modifier.drawBehind { drawRect(tone.value) }
    } else Modifier.background(background)
    Row(modifier.heightIn(min = DefaultDesign.minimumTarget).graphicsLayer { scaleX = scale.value; scaleY = scale.value }
        .clip(DefaultDesign.controlShape)
        .then(surface)
        .then(if (emphasized && !floating) Modifier.glassHighlight() else Modifier)
        .border(1.dp, if (focused) colors.accent else Color.Transparent, DefaultDesign.controlShape)
        .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(horizontal = if (compact) 15.dp else 18.dp,vertical = if (compact) 3.dp else 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (floating) Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally) else Arrangement.spacedBy(8.dp)) {
        val foreground = if (destructive) MaterialTheme.colorScheme.error else if (floating && emphasized) colors.accent else if (emphasized) colors.onAccent else colors.text
        icon?.let { Icon(it, null, Modifier.size(DefaultDesign.secondaryIcon), tint = foreground) }
        Text(text, style = MaterialTheme.typography.labelLarge, color = if (enabled) foreground else colors.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun DefaultInput(
    value: String, onValueChange: (String) -> Unit, placeholder: String,
    modifier: Modifier = Modifier, leadingIcon: ImageVector? = null,
    singleLine: Boolean = true, maxLines: Int = 1, framed: Boolean = true,
    trailing: @Composable (() -> Unit)? = null,
    surface: androidx.compose.ui.graphics.Color? = null,
    shape: androidx.compose.ui.graphics.Shape = DefaultDesign.inputShape,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    leadingContent: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    keyboardActions: androidx.compose.foundation.text.KeyboardActions = androidx.compose.foundation.text.KeyboardActions.Default,
    textOpacity: () -> Float = { 1f },
) {
    val colors = DefaultDesign.colors
    var focused by remember { mutableStateOf(false) }
    val frame by animateColorAsState(if (focused) colors.accent else colors.line, VectorMotionSpec.feedback(LocalAppearance.current), label = "Input focus")
    BasicTextField(
        value, onValueChange, singleLine = singleLine, maxLines = maxLines,
        keyboardOptions = keyboardOptions, keyboardActions = keyboardActions, enabled = enabled,
        textStyle = MaterialTheme.typography.bodyLarge.merge(TextStyle(color = colors.text)),
        cursorBrush = SolidColor(colors.accent),
        modifier = modifier.onFocusChanged { focused = it.isFocused }.semantics { contentDescription = placeholder },
        decorationBox = { editor ->
            Row(Modifier.fillMaxWidth().heightIn(min = DefaultDesign.inputHeight).background(surface ?: colors.panel.copy(alpha = .9f), shape)
                .then(if (framed && focused) Modifier.border(1.dp, frame, shape) else Modifier), verticalAlignment = Alignment.CenterVertically) {
                if (leadingContent != null) {
                    Box(Modifier.padding(start = 14.dp).size(DefaultDesign.secondaryIcon), contentAlignment = Alignment.Center) { leadingContent() }
                } else leadingIcon?.let { Icon(it, null, Modifier.padding(start = 14.dp).size(DefaultDesign.secondaryIcon), tint = colors.secondary) }
                Box(Modifier.weight(1f).padding(horizontal = 14.dp, vertical = 12.dp)
                    .graphicsLayer { alpha = textOpacity() }, contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Text(placeholder, color = colors.secondary, style = MaterialTheme.typography.bodyLarge)
                    editor()
                }
                trailing?.invoke()
            }
        },
    )
}

@Composable
fun DefaultRule(modifier: Modifier = Modifier) {
    val colors = DefaultDesign.colors
    Box(modifier.fillMaxWidth().height(DefaultDesign.separator).drawBehind {
        drawLine(colors.line, androidx.compose.ui.geometry.Offset(0f, size.height / 2),
            androidx.compose.ui.geometry.Offset(size.width, size.height / 2), DefaultDesign.separator.toPx())
    })
}

@Composable
fun DefaultDialog(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    DefaultFloatingDialog(title, onDismiss, content)
}

@Composable
fun DefaultActionMenu(open: Boolean, onDismiss: () -> Unit, offset: androidx.compose.ui.unit.IntOffset = androidx.compose.ui.unit.IntOffset.Zero,
    content: @Composable ColumnScope.() -> Unit) {
    val settings = LocalAppearance.current
    val visible = remember { MutableTransitionState(false) }.apply { targetState = open }
    if (visible.currentState || visible.targetState) Popup(alignment = Alignment.TopEnd, offset = offset, onDismissRequest = onDismiss, properties = PopupProperties(focusable = true)) {
        RegisterFloatingBackdrop()
        AnimatedVisibility(visibleState = visible, enter = VectorMotionSpec.contextEnter(settings), exit = VectorMotionSpec.contextExit(settings)) {
        CompositionLocalProvider(LocalFloatingContent provides true) {
        val surface = if (DefaultDesign.colors.isWhite) Modifier.glassSurface(DefaultDesign.menuShape) else Modifier
        Box(Modifier.widthIn(min = 164.dp, max = 240.dp).then(surface)) {
            Column(Modifier.padding(4.dp)) { content() }
        }
        }
        }
    }
}
